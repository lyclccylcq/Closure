"""Check the public Fish defaults and entry point without JavaFX, network or local credentials."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class FishPreviewTest(unittest.TestCase):
    def test_free_model_migration_and_explicit_paid_choice(self):
        example = (ROOT / "config/fish-voice.example.properties").read_text()
        self.assertIn("fish.model=s3-pro-free", example.splitlines())
        with tempfile.TemporaryDirectory() as folder:
            project = Path(folder)
            script = project / "deploy/tts/start-fish-preview.sh"
            script.parent.mkdir(parents=True)
            shutil.copyfile(ROOT / "deploy/tts/start-fish-preview.sh", script)
            java = project / "jdk/bin/java"
            java.parent.mkdir(parents=True)
            java.write_text('#!/bin/sh\necho \'openjdk version "21.0.1"\'\n')
            java.chmod(0o700)
            wrapper = project / "mvnw"
            wrapper.write_text('#!/bin/sh\necho "stub $1 $CLOSURE_VOICE_BACKEND $CLOSURE_FISH_MODEL '
                               '$CLOSURE_GPT_SOVITS_SERVER_AUTO_START"\n')
            wrapper.chmod(0o700)
            for model in (None, "s2.1-pro-free", "s3-pro-free", "drama-3", "s3-pro", "s3-pro-fre", "s2.1-pro"):
                with self.subTest(model=model):
                    env = {"JAVA_HOME": str(project / "jdk"), "PATH": os.defpath, "CLOSURE_FISH_API_KEY": "dummy"}
                    if model:
                        env["CLOSURE_FISH_MODEL"] = model
                    result = subprocess.run(["bash", str(script)], cwd=project, env=env,
                                            text=True, capture_output=True, timeout=10)
                    if model in ("s3-pro", "s3-pro-fre", "s2.1-pro"):
                        self.assertNotEqual(0, result.returncode)
                        self.assertNotIn("stub", result.stdout)
                    else:
                        expected = "drama-3" if model == "drama-3" else "s3-pro-free"
                        self.assertEqual(0, result.returncode, result.stderr)
                        self.assertIn(f"stub javafx:run fish {expected} false", result.stdout.splitlines())
