"""Contract for the isolated extension and the user-private Native Messaging host."""
import base64
import hashlib
import json
from pathlib import Path
import os
import socket
import struct
import subprocess
import sys
import tempfile
import unittest

from scripts import leetcode_bridge as bridge

BASE = Path(__file__).resolve().parents[2]
BROWSER = BASE / "browser" / "leetcode"


class PracticeBridgeTests(unittest.TestCase):
    def setUp(self):
        # macOS Unix socket paths are short. Avoid nesting under the checkout or TMPDIR.
        folder = tempfile.TemporaryDirectory(dir="/tmp", prefix="coach-")
        self.addCleanup(folder.cleanup)
        self.home = Path(folder.name)
        self.root = self.home / ".closure-coach"

    def test_minimal_manifest_and_scoped_registration(self):
        data = json.loads((BROWSER / "manifest.json").read_bytes())
        self.assertEqual(3, data["manifest_version"])
        self.assertEqual({"activeTab", "scripting", "nativeMessaging"}, set(data["permissions"]))
        for key in ("content_scripts", "host_permissions", "externally_connectable", "optional_permissions"):
            self.assertNotIn(key, data)
        digest = hashlib.sha256(base64.b64decode(data["key"])).hexdigest()
        extension = "".join(chr(97 + int(c, 16)) for c in digest[:32])
        self.assertEqual(bridge.ORIGIN, "chrome-extension://" + extension + "/")
        bridge.register(self.home, "chrome", True)
        bridge.register(self.home, "edge", True)
        path = next((self.home / "Library" / "Application Support" / "Google").rglob("*.json"))
        manifest = json.loads(path.read_bytes())
        self.assertEqual([bridge.ORIGIN], manifest["allowed_origins"])
        self.assertTrue(os.access(manifest["path"], os.X_OK))
        self.assertEqual("stdio", manifest["type"])
        bridge.register(self.home, "chrome", False)
        self.assertFalse(path.exists())
        self.assertTrue(Path(manifest["path"]).exists())
        bridge.register(self.home, "edge", False)
        self.assertFalse(Path(manifest["path"]).exists())
        path.write_text("{}")
        with self.assertRaises(ValueError):
            bridge.register(self.home, "chrome", True)
        self.assertEqual("{}", path.read_text())

    def test_real_native_frames_end_on_rejected_message(self):
        bridge.register(self.home, "chrome", True)
        with socket.socket(socket.AF_UNIX) as server:
            server.bind(str(self.root / "coach.sock"))
            server.listen(1)
            server.settimeout(4)
            for rejected in ({"problem": "two", "event": "EDIT"}, {"problem": "one", "event": "EDIT", "source": "secret"},
                             {"problem": "one", "event": "START"}, {"problem": "one", "event": "OTHER"}):
                with subprocess.Popen([sys.executable, str(self.root / "native-host"), bridge.ORIGIN],
                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                        env={**os.environ, "HOME": str(self.home)}) as host:
                    try:
                        with server.accept()[0] as peer:
                            peer.settimeout(4)
                            with peer.makefile("rb") as reader:
                                for event in ("START", "ACTIVE", "EDIT", "RUN", "WRONG", "TICK"):
                                    message = {"problem": "one", "event": event}
                                    self.send(host, message)
                                    size, = struct.unpack(">I", reader.read(4))
                                    self.assertEqual(message, json.loads(reader.read(size)))
                                    peer.sendall(b"\x01")
                                    if event == "START":
                                        length, = struct.unpack("=I", host.stdout.read(4))
                                        self.assertEqual({"ready": True}, json.loads(host.stdout.read(length)))
                                self.send(host, rejected)
                                self.assertEqual(b"", reader.read(1))
                                self.assertNotEqual(0, host.wait(timeout=5))
                                self.assertNotIn(b"secret", host.stderr.read())
                    finally:
                        if host.poll() is None:
                            host.kill()

    @staticmethod
    def send(host, obj):
        payload = json.dumps(obj).encode()
        host.stdin.write(struct.pack("=I", len(payload)) + payload)
        host.stdin.flush()

    def test_unknown_origin_and_public_directory_fail_closed(self):
        self.root.mkdir(mode=0o700)
        self.root.chmod(0o755)
        with self.assertRaises(ValueError):
            bridge.register(self.home, "chrome", True)
        result = subprocess.run([sys.executable, str(BASE / "scripts/leetcode_bridge.py"),
                                "chrome-extension://other/"], capture_output=True, timeout=4)
        self.assertEqual(2, result.returncode)
        self.assertEqual(b"", result.stdout)

    def test_browser_observation_and_lifecycle(self):
        for source in BROWSER.glob("*.js"):
            subprocess.run(["node", "--check", str(source)], check=True, timeout=10)
        subprocess.run(["node", str(BROWSER / "test.cjs")], check=True, timeout=15)
