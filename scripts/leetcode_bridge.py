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
EDITOR_FOCUS = frozenset(("EDITOR_FOCUS", "EDITOR_BLUR"))
SNAPSHOTS = frozenset(("SOURCE", "UNAVAILABLE", "TOO_LONG"))
MAX_CODE = 12000  # UTF-16 code units, shared with JavaScript and the desktop.
MAX_FRAME = 81920  # Enough even when all units arrive as six-byte JSON escapes.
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


def distinct(pairs):
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError()
    return value


def relay(folder, source, sink):
    verify(folder)
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(3)
        client.connect(str(folder / "coach.sock"))
        problem = None
        sync = foreground = False
        while True:
            header = source.read(4)
            if not header:
                return
            size, = struct.unpack("=I", header)
            if size < 1 or size > (MAX_FRAME if sync and foreground else 512):
                raise ValueError()
            raw = source.read(size)
            if len(raw) != size:
                raise ValueError()
            message = json.loads(raw.decode("utf-8"), object_pairs_hook=distinct)
            if not isinstance(message, dict):
                raise ValueError()
            event = message.get("event")
            fields = {"problem", "event", "code"} if event == "SOURCE" else {"problem", "event"}
            if message.keys() != fields or (size > 512 and event != "SOURCE"):
                raise ValueError()
            slug = message["problem"]
            if problem is None:
                if event not in ("START", "START_SYNC") or not re.fullmatch("[a-z0-9][a-z0-9-]{0,159}", slug):
                    raise ValueError()
                problem = slug
                sync = event == "START_SYNC"
            elif slug != problem or not (event in EVENTS or foreground and (
                    event in EDITOR_FOCUS or sync and event in SNAPSHOTS)):
                raise ValueError()
            if event == "SOURCE":
                code = message["code"]
                if not isinstance(code, str) or "\0" in code or len(code.encode("utf-16-le")) > MAX_CODE * 2:
                    raise ValueError()
                del code
            if event in ("ACTIVE", "BLUR", "HIDDEN"):
                foreground = event == "ACTIVE"
            item = json.dumps(message, ensure_ascii=False).encode()
            client.sendall(struct.pack(">I", len(item)) + item)
            # Drop both wire representations and the decoded snapshot before waiting.
            del raw, message, item
            if client.recv(1) != b"\x01":
                raise ValueError()
            if event in ("START", "START_SYNC"):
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
    except (OSError, ValueError, TypeError, RecursionError, struct.error):
        print("陪练连接不可用。请检查桌宠是否已开启连接及本机转发注册。", file=sys.stderr)
        sys.exit(1)
