"""Release creation and rollback use synthetic archives and temporary homes."""
from argparse import Namespace
import hashlib
import json
import os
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
