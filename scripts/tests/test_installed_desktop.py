"""Release creation and rollback use synthetic archives and temporary homes."""
from argparse import Namespace
import hashlib
import json
import os
import shutil
import subprocess
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import install_desktop as installer
import launch_installed as launcher


class DesktopReleaseTest(unittest.TestCase):
    def test_build_label_checks_staged_files_not_the_runtime_or_live_checkout(self):
        repo = self.base / "repository"
        repo.mkdir()
        def git(*args):
            return subprocess.check_output(["git", *args], cwd=repo, text=True).strip()
        git("init", "-q")
        (repo / "pom.xml").write_text("tracked")
        git("add", "pom.xml")
        git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
            "-c", "commit.gpgsign=false", "commit", "-qm", "synthetic input")
        with patch.object(installer, "SOURCE", repo):
            for name in ("clean", "edited"):
                checkout = self.base / name
                checkout.mkdir()
                shutil.copyfile(repo / "pom.xml", checkout / "pom.xml")
                if name == "edited":
                    (checkout / "pom.xml").write_text("changed")
                installer.stamp_build(checkout)
                revision = (checkout / "src/main/resources/closure-revision.txt").read_text().strip()
                self.assertEqual(git("rev-parse", "HEAD") if name == "clean" else "modified", revision)
            self.assertEqual("", git("status", "--porcelain"))

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name).resolve()
        self.root = self.base / "local app"
        self.runtime = self.base / "private runtime"
        self.root.mkdir()
        self.runtime.mkdir()
        self.fixture = self.runtime / "untouched"
        self.fixture.write_bytes(b"test")
        self.modules = {"Closure.jar": self.base / "app.jar", "deps.jar": self.base / "deps.jar"}
        self.modules["deps.jar"].write_bytes(b"test dependency")
        self.archive()
        smoke = patch.object(installer, "verify_window")
        self.smoke = smoke.start()
        self.addCleanup(smoke.stop)
        self.java = Path(sys.executable).resolve()

    def archive(self, damaged=None):
        with zipfile.ZipFile(self.modules["Closure.jar"], "w") as jar:
            art = ["file.count=3"]
            voice = ["clip.count=6"]
            for i, name in enumerate(("pet/model.properties", "mascot/idle.properties", "theme/icon.png")):
                data = name.encode()
                prefix = f"file.{i}."
                art += [prefix + "path=" + name, prefix + "size=" + str(len(data)),
                        prefix + "sha256=" + hashlib.sha256(data).hexdigest()]
                if not (damaged == "missing-art" and i == 0):
                    jar.writestr("bundled/art/" + name, data)
            for i in range(6):
                data = bytes([i])
                prefix = f"clip.{i}."
                voice += [prefix + "key=" + str(i), prefix + "bytes=1",
                          prefix + "sha256=" + hashlib.sha256(data).hexdigest()]
                jar.writestr(f"bundled/voice/{i}.wav", b"?" if damaged == "voice" else data)
            if damaged == "extra":
                jar.writestr("bundled/art/retired.png", b"?")
            jar.writestr("bundled/art/index.properties", "\n".join(art))
            jar.writestr("bundled/voice/manifest.properties", "\n".join(voice))

    def install(self):
        return installer.install(self.root, self.modules, self.java, self.runtime)

    def versions(self):
        return {p.name for p in (self.root / "releases").iterdir()}

    def test_prunes_after_success_and_follows_rollback_not_directory_age(self):
        first, second = self.install(), self.install()
        # A pre-upgrade installation has no receipts. Its slots still establish ownership.
        for name in (first, second):
            (self.root / "releases" / name / installer.RECEIPT).unlink()
        with patch.object(installer, "select", side_effect=OSError("failed commit")):
            with self.assertRaises(OSError):
                self.install()
        self.assertEqual(self.versions(), {first, second})
        third = self.install()
        self.assertEqual(self.versions(), {second, third})
        self.assertEqual(installer.rollback(self.root), second)
        fourth = self.install()
        self.assertEqual(self.versions(), {second, fourth})
        self.assertEqual(installer.rollback(self.root), second)
        self.assertEqual(installer.rollback(self.root), fourth)

    def test_running_release_is_retried_on_next_successful_install(self):
        first = self.install()
        def while_running(*args, **kwargs):
            second, third = self.install(), self.install()
            self.assertEqual(self.versions(), {first, second, third})
            return third
        with patch.object(launcher.subprocess, "call", side_effect=while_running):
            third = self.launch(self.runtime)
        fourth = self.install()
        self.assertEqual(self.versions(), {third, fourth})

    def test_preserves_unowned_files_symlinks_modified_bundles_and_runtime(self):
        first = self.install()
        releases = self.root / "releases"
        unknown = releases / ("a" * 32)
        unknown.mkdir()
        (unknown / "Closure.jar").write_bytes(b"private")
        (releases / ("b" * 32)).symlink_to(self.runtime, target_is_directory=True)
        extra = releases / first / "notes"
        extra.write_text("keep")
        second = self.install()
        third = self.install()
        (releases / second / "deps.jar").write_bytes(b"tampered")
        self.runtime = releases / third
        fourth = self.install()
        fifth = self.install()
        self.assertEqual((unknown / "Closure.jar").read_bytes(), b"private")
        self.assertEqual(self.fixture.read_bytes(), b"test")
        self.assertEqual(extra.read_text(), "keep")
        self.assertEqual((releases / second / "deps.jar").read_bytes(), b"tampered")
        self.assertTrue((self.runtime / "Closure.jar").is_file())
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], fifth)
        self.assertEqual(installer.rollback(self.root), fourth)

    def test_cleanup_error_does_not_unwind_activation(self):
        first, second = self.install(), self.install()
        with patch.object(installer, "prune_releases", side_effect=PermissionError("busy")):
            third = self.install()
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], third)
        self.assertEqual(self.versions(), {first, second, third})
        fourth = self.install()
        self.assertEqual(self.versions(), {third, fourth})

    def launch(self, override=None):
        args = Namespace(runtime_directory=override, smoke=True)
        return launcher.launch(self.root, args, launcher.time.monotonic())

    def test_no_source_build_or_maven_at_launch_and_runtime_priority(self):
        self.install()
        for path in self.modules.values():
            path.unlink()
        other = self.base / "runtime with spaces"
        other.mkdir()
        with patch.object(launcher.subprocess, "call", return_value=0) as call, \
                patch.dict(os.environ, {"CLOSURE_RUNTIME_DIRECTORY": str(other)}):
            self.assertEqual(self.launch(), 0)
            self.assertEqual(call.call_args.kwargs["cwd"], other)
            self.assertEqual(self.launch(self.runtime), 0)
            self.assertEqual(call.call_args.kwargs["cwd"], self.runtime)
            argv = call.call_args.args[0]
            self.assertEqual(argv[0], str(self.java))
            self.assertIn("-Dclosure.smokeTest=true", argv)
            paths = argv[argv.index("--module-path") + 1].split(os.pathsep)
            self.assertEqual(len(paths), 2)
            self.assertTrue(all(Path(p).is_relative_to(self.root / "releases") for p in paths))
            with self.assertRaises(OSError):
                self.launch(self.base / "missing runtime")
            self.assertEqual(call.call_count, 2)
        self.assertEqual(self.fixture.read_bytes(), b"test")

    def test_missing_or_damaged_modules_fail_before_process_creation(self):
        version = self.install()
        jar = self.root / "releases" / version / "deps.jar"
        with patch.object(launcher.subprocess, "call") as call:
            jar.write_bytes(b"changed")
            with self.assertRaises(launcher.ReleaseError):
                self.launch(self.runtime)
            jar.unlink()
            with self.assertRaises(launcher.ReleaseError):
                self.launch(self.runtime)
            jar.symlink_to(self.modules["deps.jar"])
            with self.assertRaises(launcher.ReleaseError):
                self.launch(self.runtime)
            call.assert_not_called()

    def test_invalid_media_and_failed_window_do_not_change_selected_version(self):
        version = self.install()
        original = (self.root / "current.json").read_bytes()
        for issue in ("missing-art", "voice", "extra"):
            self.archive(issue)
            with self.assertRaises((KeyError, launcher.ReleaseError)):
                self.install()
        self.archive()
        self.smoke.side_effect = installer.StartupError("failed smoke")
        with self.assertRaises(installer.StartupError):
            self.install()
        self.assertEqual(original, (self.root / "current.json").read_bytes())
        self.assertEqual([p.name for p in (self.root / "releases").iterdir()], [version])

    def test_failed_selection_restores_previous_launcher_and_record(self):
        version = self.install()
        launcher_file = self.root / "launch_installed.py"
        launcher_file.write_bytes(b"previous launcher")
        with patch.object(installer, "select", side_effect=OSError("activation failed")):
            with self.assertRaises(OSError):
                self.install()
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], version)
        self.assertEqual(launcher_file.read_bytes(), b"previous launcher")
        self.assertEqual([p.name for p in (self.root / "releases").iterdir()], [version])

    def test_explicit_runtime_can_recover_a_damaged_record_without_removing_old_files(self):
        version = self.install()
        (self.root / "current.json").write_bytes(b"{")
        replacement = self.install()
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], replacement)
        self.assertEqual(launcher.read_state(self.root)["runtime"], str(self.runtime))
        self.assertTrue((self.root / "releases" / version / "Closure.jar").is_file())

    def test_restore_previous_verified_version_after_damage(self):
        first = self.install()
        self.modules["deps.jar"].write_bytes(b"update")
        second = self.install()
        (self.root / "releases" / second / "Closure.jar").unlink()
        self.assertEqual(installer.rollback(self.root), first)
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], first)
        with self.assertRaises(launcher.ReleaseError):
            installer.rollback(self.root)
        self.assertEqual(launcher.read_state(self.root)["current"]["id"], first)
        self.assertEqual(self.fixture.read_bytes(), b"test")

    def test_paths_outside_selected_version_are_rejected(self):
        self.install()
        state = launcher.read_state(self.root)
        state["current"]["modules"]["../../deps.jar"] = launcher.digest(self.modules["deps.jar"])
        (self.root / "current.json").write_text(json.dumps(state))
        with self.assertRaises(launcher.ReleaseError):
            self.launch(self.runtime)
