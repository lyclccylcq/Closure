"""No actual assistant, accounts, OS launch, signing identity or private release is needed."""
from pathlib import Path
import plistlib
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import package_macos as mac


class MacPackageTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.source = self.root / "原生 来源"
        self.work = self.root / "staging"
        self.work.mkdir()
        self.contents = self.root / "本机 应用.app/Contents"
        self.contents.mkdir(parents=True)
        (self.source / "Sources").mkdir(parents=True)
        (self.source / "Resources").mkdir()
        for name in mac.SWIFT_FILES:
            (self.source / "Sources" / name).write_text("// fixture")
        (self.source / "Resources/Attachment.js").write_text("// fixture")

    def test_only_application_resources_go_into_the_signed_nested_bundle(self):
        for name in ["private.pdf", "Sources/App.swift", "Sources/Other.swift", "Resources/credentials.json"]:
            (self.source / name).write_text("not an input")
        panel = self.source / "Sources/Workspace.swift"
        original = ("panel.directoryURL = batch.file?.url.deletingLastPathComponent()"
                    " ?? Bundle.main.bundleURL.deletingLastPathComponent()")
        panel.write_text(original)
        icon = self.root / "test.icns"
        icon.write_bytes(b"logo")
        with patch.object(mac, "run") as run:
            mac.embed_helper(self.contents, self.source, self.work, icon, "1.0.1")
        self.assertEqual(original, panel.read_text())
        self.assertNotIn("Bundle.main", (self.work / "Workspace.swift").read_text())
        self.assertEqual(set(mac.SWIFT_FILES) | {"Attachment.js"}, {p.name for p in self.work.iterdir()})
        helper = self.contents / "Helpers/ResumeAssistant.app"
        info = plistlib.loads((helper / "Contents/Info.plist").read_bytes())
        self.assertEqual("local.closure.desktop.preview.resume", info["CFBundleIdentifier"])
        self.assertTrue(info["LSUIElement"])
        self.assertEqual({"Attachment.js", "Closure.icns"},
                         {p.name for p in (helper / "Contents/Resources").iterdir()})
        entry, sign_entry, verify_entry, compile_args, sign, verify = [call.args for call in run.call_args_list]
        self.assertIn("RESUME_LAUNCHER", entry)
        self.assertEqual(self.contents / "Helpers/ResumeLauncher", entry[-1])
        self.assertIn("--sign", sign_entry)
        self.assertEqual(("/usr/bin/codesign", "--verify", "--deep", "--strict", entry[-1]), verify_entry)
        self.assertEqual(helper / "Contents/MacOS/ResumeBatch", compile_args[-1])
        self.assertIn(mac.HOST, compile_args)
        self.assertNotIn("App.swift", str(compile_args))
        self.assertNotIn("Other.swift", str(compile_args))
        self.assertIn("--sign", sign)
        self.assertEqual(("/usr/bin/codesign", "--verify", "--deep", "--strict", helper), verify)

    def test_embedded_resume_keeps_its_existing_web_profile_across_host_changes(self):
        with patch.object(mac, "run"), patch.object(mac, "IDENTIFIER", "another.host"):
            mac.embed_helper(self.contents, self.source, self.work, self.source / "Resources/Attachment.js", "2.0")
        helper = self.contents / "Helpers/ResumeAssistant.app/Contents"
        identifier = plistlib.loads((helper / "Info.plist").read_bytes())["CFBundleIdentifier"]
        self.assertEqual("local.closure.desktop.preview.resume", identifier)
        native = mac.HOST.read_text(encoding="utf-8")
        self.assertIn('app.bundleIdentifier == "' + identifier + '"', native)
        self.assertIn("let profile = WKWebsiteDataStore.default()", native)
        self.assertIn("Portals(batch: empty, dataStore: profile)", native)
        self.assertNotIn("removeData(", native)

    def test_missing_or_linked_inputs_do_not_compile(self):
        file = self.source / "Resources/Attachment.js"
        file.unlink()
        with self.assertRaises(mac.ReleaseError):
            mac.native_inputs(self.source, self.work)
        file.symlink_to(self.source / "Sources/Batch.swift")
        with self.assertRaises(mac.ReleaseError):
            mac.native_inputs(self.source, self.work)

    def test_upgrade_preserves_only_supported_non_secret_defaults(self):
        info = self.contents / "Info.plist"
        allowed = {"CLOSURE_FISH_MODEL": "example", "CLOSURE_FISH_REQUEST_TIMEOUT_SECONDS": "135",
                   "CLOSURE_VOICE_BACKEND": "fish", "CLOSURE_GPT_SOVITS_SERVER_AUTO_START": "false"}
        env = dict(allowed, API_KEY="ignored", JAVA_TOOL_OPTIONS="ignored")
        info.write_bytes(plistlib.dumps({"CFBundleIdentifier": mac.IDENTIFIER, "LSEnvironment": env}))
        self.assertEqual(allowed, mac.voice_settings(self.contents.parent))
        self.assertEqual({}, mac.voice_settings(None))
        info.write_bytes(plistlib.dumps({"CFBundleIdentifier": "other"}))
        with self.assertRaises(mac.ReleaseError):
            mac.voice_settings(self.contents.parent)

    def test_dock_uses_the_bundle_name_even_after_awt_starts(self):
        self.assertEqual("可露希尔", mac.APP_NAME)
        self.assertEqual("java-options=-Dapple.awt.application.name=可露希尔\n"
                         f"java-options=-Duser.dir={self.source}\n", mac.launch_options(self.source))

    def test_refuses_overwrite_or_config_injection(self):
        with patch.object(mac.platform, "system", return_value="Darwin"):
            for path in (self.contents.parent, self.root / "dangling.app"):
                if not path.exists():
                    path.symlink_to(self.root / "absent")
                with self.assertRaises(mac.ReleaseError):
                    mac.package(self.root, self.source, path, None)
        for name in ("$APPDIR", "new\njava-options=-Dexample=true"):
            directory = self.root / name
            directory.mkdir()
            with self.assertRaises(mac.ReleaseError):
                mac.launch_options(directory)

    def test_smoke_uses_an_empty_home_and_not_the_real_runtime(self):
        config = self.work / "Closure.cfg"
        with patch.object(mac, "sign"), patch.object(mac, "execute") as execute:
            execute.return_value = "CLOSURE_FIRST_PAINT"
            with self.assertRaises(mac.ReleaseError):
                mac.smoke(self.contents.parent, self.work, config, "[JavaOptions]\n")
        _, runtime, env, _ = execute.call_args.args
        self.assertTrue(runtime.is_relative_to(self.work))
        self.assertTrue(Path(env["HOME"]).is_relative_to(self.work))
        self.assertIn("-Duser.dir=" + str(runtime) + "\n", config.read_text())
        self.assertIn("-Dclosure.smokeTest=true\n", config.read_text())

    @unittest.skipUnless(shutil.which("java") or sys.platform == "darwin", "Java not installed")
    def test_iconset_sizes_and_retina_avatar(self):
        def size(path):
            header = path.read_bytes()[:24]
            self.assertEqual(b"\x89PNG\r\n\x1a\n", header[:8])
            return struct.unpack(">II", header[16:24])

        java = mac.java_home() / "bin/java" if sys.platform == "darwin" else shutil.which("java")
        subprocess.run([java, "-Djava.awt.headless=true", mac.ART, self.work], check=True, timeout=45)
        icons = self.work / "Closure.iconset"
        self.assertEqual(10, len(list(icons.iterdir())))
        for side in [16, 32, 128, 256, 512]:
            for suffix, n in (("", 1), ("@2x", 2)):
                self.assertEqual((side * n,) * 2, size(icons / f"icon_{side}x{side}{suffix}.png"))
        avatar = mac.ART.parents[2] / "src/main/resources/images/closure-bat.png"
        self.assertEqual((160, 160), size(avatar))
        self.assertEqual(size(avatar), size(self.work / "closure-bat.png"))
