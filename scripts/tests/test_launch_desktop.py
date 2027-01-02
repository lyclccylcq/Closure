from pathlib import Path
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch, Mock

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import launch_desktop as launch


class DesktopLauncherTest(unittest.TestCase):
    def test_only_a_source_fingerprint_can_be_forwarded_from_the_cache(self):
        self.cache()
        def args():
            return launch.desktop_command(self.root, Path("/runtime"), self.jdk, [self.jar])
        self.assertIn("-Dclosure.sourceFingerprint=" + launch.build_identity(self.root), args())
        (self.root / "target/desktop-launch.json").write_text('{"source":"-Dinvalid=true"}')
        self.assertFalse(any("sourceFingerprint" in arg or "invalid" in arg for arg in args()))

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(); self.addCleanup(self.directory.cleanup)
        self.root = (Path(self.directory.name) / "checkout with spaces").resolve()
        for folder in ["src/main/java", "scripts", "target/classes/app"]:
            (self.root / folder).mkdir(parents=True)
        for name in ["pom.xml", "scripts/launch_desktop.py", "src/main/java/Main.java", "target/classes/app/Main.class"]:
            (self.root / name).write_text("synthetic")
        self.jar = self.root / "runtime with spaces.jar"
        with zipfile.ZipFile(self.jar, "w") as archive: archive.writestr("example/Runtime.class", b"synthetic")
        self.jdk = Path("/jdk21")

    def cache(self):
        data = {"version": launch.CACHE_VERSION, "jdk": str(self.jdk), "source": launch.build_identity(self.root),
                "output": launch.output_identity(self.root), "dependencies": launch.dependency_signature([self.jar])}
        (self.root / "target/desktop-launch.json").write_text(json.dumps(data))

    def test_direct_java_argv_preserves_spaces_and_module_path(self):
        command = launch.desktop_command(self.root, Path("/runtime with spaces"), self.jdk, [self.jar])
        self.assertEqual(command, ["/jdk21/bin/java", "--module-path", os.pathsep.join(map(str, [self.root / "target/classes", self.jar])), "--module", "com.example.closure/app.Main"])

    def test_smoke_requires_actual_runtime_without_changing_normal_voice_flags(self):
        command = launch.desktop_command(self.root, Path("/runtime"), self.jdk, [self.jar], smoke=True)
        self.assertIn("-Dclosure.smokeTest=true", command)
        self.assertIn("-Dclosure.expectedRuntimeDirectory=/runtime", command)
        self.assertFalse(any("closure.openWorkbench" in item for item in command))

    def test_valid_cache_invokes_no_maven_or_build(self):
        self.cache()
        with patch.object(launch.subprocess, "run") as build:
            self.assertEqual(launch.prepare_desktop(self.root, self.jdk, {}, True), ([self.jar], "cached-jvm"))
        build.assert_not_called()

    def test_sources_resources_output_jdk_dependency_and_launcher_changes_invalidate(self):
        for name in ["src/main/java/Main.java", "src/main/new-resource.txt", "target/classes/app/Main.class", "scripts/launch_desktop.py", "pom.xml"]:
            self.cache(); path = self.root / name; path.write_text("changed"); self.assertIsNone(launch.cached_dependencies(self.root, self.jdk), name)
        self.cache(); self.assertIsNone(launch.cached_dependencies(self.root, Path("/other-jdk")))
        self.cache(); self.jar.write_bytes(b"changed"); self.assertIsNone(launch.cached_dependencies(self.root, self.jdk))

    def test_missing_dependencies_or_classes_invalidate(self):
        self.cache(); self.jar.unlink(); self.assertIsNone(launch.cached_dependencies(self.root, self.jdk))
        (self.root / "target/classes/app/Main.class").unlink()
        self.assertIsNone(launch.cached_dependencies(self.root, self.jdk))

    def test_bad_cache_is_rebuilt_instead_of_executed(self):
        for raw in ["{", "[]", '{"version":1}', '{"dependencies":null}']:
            (self.root / "target/desktop-launch.json").write_text(raw)
            self.assertIsNone(launch.cached_dependencies(self.root, self.jdk))

    def test_first_build_resolves_only_runtime_classpath_and_ignores_empty_javafx_jars(self):
        empty = self.root / "javafx-empty.jar"
        with zipfile.ZipFile(empty, "w") as archive: archive.writestr("META-INF/MANIFEST.MF", "synthetic")
        def built(command, **kwargs):
            (self.root / "target/desktop-classpath.txt").write_text(os.pathsep.join(map(str, [empty, self.jar])))
            return Mock(returncode=0)
        with patch.object(launch.subprocess, "run", side_effect=built) as build:
            self.assertEqual(launch.prepare_desktop(self.root, self.jdk, {"JAVA_HOME":"/jdk21"}, True), ([self.jar], "built-jvm"))
        command = build.call_args.args[0]
        self.assertIn("-o", command); self.assertIn("clean", command); self.assertIn("-DskipTests", command); self.assertIn("-DincludeScope=runtime", command)
        self.assertNotIn("test", command); self.assertNotIn("javafx:run", command)
        self.assertEqual(launch.cached_dependencies(self.root, self.jdk), [self.jar])

    def test_large_bundled_media_use_metadata_while_the_index_stays_content_hashed(self):
        directory=self.root/"src/main/resources/bundled/art";directory.mkdir(parents=True)
        media=directory/"page.png";media.write_bytes(b"media bytes")
        index=directory/"index.properties";index.write_text("hash=first")
        before=launch.build_identity(self.root)
        original=Path.read_bytes
        def checked(path):
            if path==media:raise AssertionError("A cache fingerprint must not reread large payloads")
            return original(path)
        with patch.object(Path,"read_bytes",checked):self.assertEqual(before,launch.build_identity(self.root))
        index.write_text("hash=other");self.assertNotEqual(before,launch.build_identity(self.root))
        before=launch.build_identity(self.root);media.write_bytes(b"different media");self.assertNotEqual(before,launch.build_identity(self.root))

    def test_build_failure_does_not_publish_cache_or_launch(self):
        with patch.object(launch.subprocess, "run", return_value=Mock(returncode=1)), self.assertRaises(launch.StartupError):
            launch.prepare_desktop(self.root, self.jdk, {}, True)
        self.assertFalse((self.root / "target/desktop-launch.json").exists())

    def test_main_uses_runtime_cwd_and_selected_jdk_without_model_flags(self):
        with patch.object(launch, "java_home", return_value=self.jdk), patch.object(launch, "prepare_desktop", return_value=([self.jar], "cached-jvm")), patch.object(launch.subprocess, "call", return_value=0) as call:
            self.assertEqual(launch.main(["--runtime-directory", str(self.root), "--pet-only"]), 0)
        self.assertEqual(call.call_args.kwargs["cwd"], self.root)
        self.assertEqual(call.call_args.kwargs["env"]["JAVA_HOME"], "/jdk21")
        self.assertEqual(call.call_args.args[0][0], "/jdk21/bin/java")
        self.assertFalse(any("closure.openWorkbench" in item for item in call.call_args.args[0]))

    def test_unknown_workbench_option_is_still_rejected(self):
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
            launch.main(["--workbench"])
        self.assertEqual(error.exception.code, 2)
