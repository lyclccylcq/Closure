#!/usr/bin/python3
"""Register an opt-in Chrome native host or relay a single practice session. No content logs."""
import json
import os
from pathlib import Path
import re
import socket
import stat
import struct
import sys
import tempfile

HOST = "app.closure.practice"
ORIGIN = "chrome-extension://opchmbcafldebcmhdoggcobpieceggof/"
EVENTS = frozenset(("ACTIVE", "BLUR", "HIDDEN", "EDIT", "RUN", "SUBMIT", "SAMPLE_OK",
                    "ACCEPTED", "WRONG", "COMPILE", "RUNTIME", "LIMIT", "UNKNOWN", "TICK"))
BROWSERS = {"chrome": "Google/Chrome", "chromium": "Chromium", "edge": "Microsoft Edge"}


def verify(folder):
    meta = folder.lstat()
    if not stat.S_ISDIR(meta.st_mode) or meta.st_uid != os.getuid() or stat.S_IMODE(meta.st_mode) != 0o700:
        raise ValueError("A private directory is required")


def atomic(path, data, mode):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        f.write(data)
        os.fchmod(f.fileno(), mode)
    os.replace(f.name, path)


def register(home, browser, install):
    folder = home / ".closure-coach"
    binary = folder / "native-host"
    support = home / "Library/Application Support"

    def target(name):
        return support / BROWSERS[name] / "NativeMessagingHosts" / (HOST + ".json")

    path = target(browser)
    manifest = {"name": HOST, "description": "Closure practice status", "path": str(binary),
                "type": "stdio", "allowed_origins": [ORIGIN]}
    if path.is_symlink() or path.exists() and json.loads(path.read_bytes()) != manifest:
        raise ValueError("Unrecognized Chrome registration")
    if install:
        folder.mkdir(mode=0o700, exist_ok=True)
    if not folder.exists():
        return
    verify(folder)
    if binary.is_symlink() or binary.exists() and not binary.read_bytes().startswith(
            b'#!/usr/bin/python3\n"""Register an opt-in Chrome native host'):
        raise ValueError("Unrecognized executable")
    if install:
        path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        atomic(binary, Path(__file__).read_bytes(), 0o700)
        atomic(path, json.dumps(manifest).encode(), 0o600)
    else:
        path.unlink(missing_ok=True)
        if not any(target(name).exists() for name in BROWSERS):
            binary.unlink(missing_ok=True)


def relay(folder, source, sink):
    verify(folder)
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(3)
        client.connect(str(folder / "coach.sock"))
        problem = None
        while True:
            header = source.read(4)
            if not header:
                return
            size, = struct.unpack("=I", header)
            if size < 1 or size > 512:
                raise ValueError()
            raw = source.read(size)
            if len(raw) != size:
                raise ValueError()
            message = json.loads(raw.decode("utf-8"))
            if not isinstance(message, dict) or message.keys() != {"problem", "event"}:
                raise ValueError()
            slug, event = message["problem"], message["event"]
            if problem is None:
                if event != "START" or not re.fullmatch("[a-z0-9][a-z0-9-]{0,159}", slug):
                    raise ValueError()
                problem = slug
            elif slug != problem or event not in EVENTS:
                raise ValueError()
            # Re-encode the two validated values. Never forward untrusted, extra fields.
            item = json.dumps({"problem": slug, "event": event}).encode()
            client.sendall(struct.pack(">I", len(item)) + item)
            if client.recv(1) != b"\x01":
                raise ValueError()
            if event == "START":
                reply = b'{"ready":true}'
                sink.write(struct.pack("=I", len(reply)) + reply)
                sink.flush()
            if event == "ACCEPTED":
                return


def main(args):
    if args and args[0] == ORIGIN:
        relay(Path.home() / ".closure-coach", sys.stdin.buffer, sys.stdout.buffer)
        return 0
    if args and args[0] in ("--install", "--uninstall") and len(args) <= 2:
        browser = args[1] if len(args) == 2 else "chrome"
        if browser in BROWSERS and sys.platform == "darwin":
            register(Path.home(), browser, args[0] == "--install")
            print("已注册本机转发程序。请在扩展页加载 browser/leetcode。" if args[0] == "--install"
                  else "已移除该浏览器的本机转发注册。")
            return 0
    print("用法  python3 scripts/leetcode_bridge.py --install|--uninstall [chrome|chromium|edge]", file=sys.stderr)
    return 2


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except (OSError, ValueError, TypeError, struct.error):
        print("陪练连接不可用。请检查桌宠是否已开启连接及本机转发注册。", file=sys.stderr)
        sys.exit(1)
