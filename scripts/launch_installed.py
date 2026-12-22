#!/usr/bin/env python3
"""Start an installed Closure module set. This file ships alone, without the source tree."""
import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time


class ReleaseError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise ReleaseError(message)


def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest()


def write_atomic(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        tmp = Path(out.name)
        try:
            out.write(data)
            out.flush()
            os.fsync(out.fileno())
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)


def read_state(root):
    state = json.loads((root / "current.json").read_bytes())
    require(isinstance(state, dict) and state.get("format") == 1, "无法识别桌面安装记录")
    return state


def release_directory(root, release):
    require(isinstance(release, dict), "缺少可用的桌面版本")
    name = release["id"]
    require(isinstance(name, str) and re.fullmatch(r"[0-9a-f]{32}", name), "无效的版本目录")
    directory = root / "releases" / name
    require(not directory.parent.is_symlink() and not directory.is_symlink() and directory.is_dir(),
            "版本目录缺失或无效")
    return directory


@contextmanager
def release_lock(directory, *, retiring=False):
    # Protect the JVM's lazy reads even when two newer releases are installed.
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd, (fcntl.LOCK_EX | fcntl.LOCK_NB) if retiring else fcntl.LOCK_SH)
        require(os.path.samestat(directory.lstat(), os.fstat(fd)), "版本目录已更换")
        yield fd
    finally:
        os.close(fd)


def verify_release(root, release):
    directory = release_directory(root, release)
    modules = release["modules"]
    require(isinstance(modules, dict) and "Closure.jar" in modules and len(modules) > 1,
            "运行依赖清单不完整")
    files = []
    for filename, checksum in modules.items():
        require(re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.+-]*\.jar", filename), "无效的模块名")
        path = directory / filename
        require(not path.is_symlink() and path.is_file() and digest(path) == checksum,
                "模块缺失或损坏 " + filename)
        files.append(path)
    return files


def command(release, modules, runtime, smoke=False):
    java = Path(release["java"])
    require(java.is_absolute() and java.is_file() and os.access(java, os.X_OK),
            "安装时使用的 JDK 21 已不可用，请选择 JDK 21 重新安装")
    args = [str(java)]
    if smoke:
        args += ["-Dclosure.smokeTest=true", "-Dclosure.expectedRuntimeDirectory=" + str(runtime)]
    return args + ["--module-path", os.pathsep.join(map(str, modules)),
                   "--module", "com.example.closure/app.Main"]


def launch(root, args, started):
    state = read_state(root)
    selected = args.runtime_directory or os.environ.get("CLOSURE_RUNTIME_DIRECTORY") or state["runtime"]
    runtime = Path(selected).expanduser().resolve(strict=True)
    require(runtime.is_dir(), "原运行目录不可用，请检查 --runtime-directory")
    release = state["current"]
    with release_lock(release_directory(root, release)):
        modules = verify_release(root, release)
        argv = command(release, modules, runtime, args.smoke)
        elapsed = round((time.monotonic() - started) * 1000)
        print(f"CLOSURE_DESKTOP_READY mode=installed-jvm preparation_ms={elapsed}", flush=True)
        return subprocess.call(argv, cwd=runtime)


def main():
    started = time.monotonic()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-directory")
    parser.add_argument("--offline", action="store_true", help="compatibility flag, no build is performed")
    parser.add_argument("--smoke", action="store_true")
    parser.add_argument("--pet-only", action="store_true", help="compatibility flag")
    args = parser.parse_args()
    try:
        return launch(Path(__file__).resolve().parent, args, started)
    except (OSError, KeyError, TypeError, ValueError, ReleaseError) as error:
        print(f"可露启动失败，{error}。请运行安装脚本修复或使用 --rollback 回退。", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
