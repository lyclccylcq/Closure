#!/usr/bin/env python3
"""Build, verify and atomically select a local desktop release on macOS or Linux."""
import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile

from launch_desktop import DEPENDENCY_GOAL
from launch_installed import (ReleaseError, command, digest, read_state, release_lock, require,
                              verify_release, write_atomic)
from verify_startup import StartupError, execute, java_home

SOURCE = Path(__file__).resolve().parents[1]
RECEIPT = ".closure-release.json"
BUILD_INPUTS = (".mvn", "mvnw", "pom.xml", "src/main")


def stamp_build(checkout):
    """Label the staged files, never the state of a different checkout at launch time."""
    revision = subprocess.check_output(["git", "rev-parse", "--verify", "HEAD"], cwd=SOURCE, text=True).strip()
    require(re.fullmatch(r"[0-9a-f]{40}", revision), "无法识别构建提交")
    result = subprocess.run(["git", "--work-tree=" + str(checkout), "diff", "--quiet", "--no-ext-diff",
                             "--no-textconv", revision, "--", *BUILD_INPUTS], cwd=SOURCE)
    if result.returncode not in (0, 1):
        result.check_returncode()
    marker = checkout / "src/main/resources/closure-revision.txt"
    marker.parent.mkdir(parents=True, exist_ok=True)
    with marker.open("x", encoding="ascii") as output:
        output.write((revision if result.returncode == 0 else "modified") + "\n")
    return marker


def installation_root():
    if platform.system() == "Darwin":
        return Path.home() / "Library/Application Support/Closure/Desktop"
    return Path.home() / ".local/share/closure/desktop"


def check_assets(archive):
    def properties(name):
        return dict(line.split("=", 1) for line in archive.read(name).decode("utf-8").splitlines()
                    if "=" in line and not line.startswith("#"))

    def check(name, size, checksum):
        data = archive.read(name)
        require(len(data) == int(size) and hashlib.sha256(data).hexdigest() == checksum,
                "内置资源校验失败 " + name)

    art = properties("bundled/art/index.properties")
    voice = properties("bundled/voice/manifest.properties")
    expected = set()
    for i in range(int(art["file.count"])):
        prefix = f"file.{i}."
        name = "bundled/art/" + art[prefix + "path"]
        check(name, art[prefix + "size"], art[prefix + "sha256"])
        expected.add(name)
    require({"bundled/art/pet/model.properties", "bundled/art/mascot/idle.properties"} <= expected
            and any(name.startswith("bundled/art/theme/") for name in expected), "美术清单不完整")
    for i in range(int(voice["clip.count"])):
        prefix = f"clip.{i}."
        name = "bundled/voice/" + voice[prefix + "key"] + ".wav"
        check(name, voice[prefix + "bytes"], voice[prefix + "sha256"])
        expected.add(name)
    require(int(voice["clip.count"]) == 6 and len(expected) == int(art["file.count"]) + 6,
            "语音或美术清单缺失、重复")
    require({name for name in archive.namelist() if name.startswith("bundled/")
             and name.endswith((".png", ".wav"))} <= expected, "发现未登记的内置媒体")


@contextmanager
def build(jdk, offline):
    with tempfile.TemporaryDirectory() as tmp:
        # Stage tracked program inputs only. Keep local files and development target/ out of the release.
        checkout = Path(tmp).resolve()
        names = subprocess.check_output(["git", "ls-files", "-z", "--", *BUILD_INPUTS],
                                        cwd=SOURCE)
        for name in names.decode().rstrip("\0").split("\0"):
            source = SOURCE / name
            require(source.is_file() and not source.is_symlink(), "缺少构建输入 " + name)
            (checkout / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, checkout / name)
        marker = stamp_build(checkout)
        classpath = checkout / "classpath.txt"
        args = [str(checkout / "mvnw"), "-B"] + (["-o"] if offline else [])
        args += ["-DskipTests", "package", DEPENDENCY_GOAL, "-DincludeScope=runtime",
                 "-Dmdep.outputFile=" + str(classpath)]
        subprocess.run(args, cwd=checkout, env=dict(os.environ, JAVA_HOME=str(jdk)), check=True)
        jars = list((checkout / "target").glob("Closure-*.jar"))
        require(len(jars) == 1, "未能定位唯一的可露程序包")
        with zipfile.ZipFile(jars[0]) as archive:
            require(archive.read(marker.name) == marker.read_bytes(), "程序包构建标记与安装输入不符")
        modules = {"Closure.jar": jars[0]}
        for entry in classpath.read_text().strip().split(os.pathsep):
            path = Path(entry)
            require(path.is_absolute() and path.suffix == ".jar", "运行依赖路径无效")
            with zipfile.ZipFile(path) as archive:
                if not any(n.endswith(".class") for n in archive.namelist()):
                    continue  # Unclassified OpenJFX placeholders.
            require(path.name not in modules, "运行依赖文件名冲突")
            modules[path.name] = path
        yield modules


def verify_window(release, modules):
    # Always use a clean home and an empty CWD. Never prime or open private settings here.
    with tempfile.TemporaryDirectory(prefix="closure-release-") as tmp:
        root = Path(tmp).resolve()
        home, runtime = root / "home", root / "runtime"
        home.mkdir()
        runtime.mkdir()
        env = {k: os.environ[k] for k in ("PATH", "TMPDIR", "LANG", "DISPLAY", "XAUTHORITY",
                                          "WAYLAND_DISPLAY", "XDG_RUNTIME_DIR") if k in os.environ}
        env["HOME"] = str(home)
        args = command(release, modules, runtime, smoke=True)
        args.insert(1, "-Duser.home=" + str(home))
        if platform.system() == "Linux" and not env.get("DISPLAY"):
            args = ["xvfb-run", "--auto-servernum", *args]
        output = execute(args, runtime, env, 90)
        for marker in ("CLOSURE_RUNTIME_DIRECTORY_PASS", "CLOSURE_BUNDLED_ART_READY",
                       "CLOSURE_NEW_MODEL_READY", "synthetic=false", "CLOSURE_FIRST_PAINT"):
            require(marker in output, "缺少启动验证结果 " + marker)


def select(root, current, previous, runtime):
    state = {"format": 1, "current": current, "previous": previous, "runtime": str(runtime)}
    write_atomic(root / "current.json", json.dumps(state, indent=2).encode())


def prune_releases(root, old, current, previous):
    """Called only after commit, under .install.lock. Never infer ownership from age."""
    state = read_state(root)
    require(state["current"] == current and state["previous"] == previous, "选版记录已变化")
    keep = {current["id"], previous["id"]}
    runtimes = [Path(s["runtime"]).resolve() for s in (old, state)]
    legacy = old.get("previous")
    for directory in (root / "releases").iterdir():
        name = directory.name
        if name in keep or not re.fullmatch(r"[0-9a-f]{32}", name):
            continue
        try:
            if directory.is_symlink() or not directory.is_dir() or directory.resolve() != directory:
                continue
            if any(path.is_relative_to(directory) for path in runtimes):
                continue
            receipt = directory / RECEIPT
            if receipt.is_symlink() or (receipt.exists() and not receipt.is_file()):
                continue
            if receipt.is_file():
                candidate = json.loads(receipt.read_bytes())
            elif isinstance(legacy, dict) and name == legacy.get("id"):
                # Existing installations have two slots but no per-release receipts.
                candidate = legacy
            else:
                continue
            require(isinstance(candidate, dict) and candidate["id"] == name, "版本标记不匹配")
            verify_release(root, candidate)
            expected = set(candidate["modules"])
            if receipt.exists():
                expected.add(RECEIPT)
            require(set(os.listdir(directory)) == expected, "版本内有额外文件")
            if RECEIPT not in expected:
                write_atomic(receipt, json.dumps(candidate).encode())
                expected.add(RECEIPT)
            with release_lock(directory, retiring=True) as fd:
                require(set(os.listdir(fd)) == expected, "版本内容已变化")
                for module in candidate["modules"]:
                    os.unlink(module, dir_fd=fd)
                os.unlink(RECEIPT, dir_fd=fd)
                directory.rmdir()
            print("CLOSURE_RELEASE_REMOVED " + name)
        except (OSError, ValueError, KeyError, TypeError, RuntimeError) as error:
            print(f"暂缓清理旧版本 {name}，{error}", file=sys.stderr)


def install(root, modules, java, runtime):
    releases = root / "releases"
    releases.mkdir(mode=0o700, exist_ok=True)
    require(not releases.is_symlink(), "版本目录不能是符号链接")
    previous = None
    old = {}
    if (root / "current.json").is_file():
        try:
            old = read_state(root)
        except (ValueError, ReleaseError):
            # The caller supplied a runtime explicitly. Keep existing folders for manual recovery.
            old = {}
            print("原安装记录已损坏，旧版本目录已保留。", file=sys.stderr)
        for candidate in (old.get("current"), old.get("previous")):
            try:
                verify_release(root, candidate)
            except (ReleaseError, OSError, TypeError, ValueError, KeyError):
                continue
            previous = candidate
            break

    with zipfile.ZipFile(modules["Closure.jar"]) as archive:
        check_assets(archive)
    release = {"id": uuid.uuid4().hex, "java": str(java),
               "modules": {name: digest(path) for name, path in modules.items()}}
    directory = releases / release["id"]
    directory.mkdir(mode=0o700)
    try:
        for name, source in modules.items():
            require(name == Path(name).name and name.endswith(".jar"), "无效的程序包名")
            shutil.copyfile(source, directory / name)
        verify_window(release, verify_release(root, release))
        write_atomic(directory / RECEIPT, json.dumps(release).encode())
        launcher = root / "launch_installed.py"
        require(not launcher.is_symlink(), "启动器不能是符号链接")
        saved = launcher.read_bytes() if launcher.exists() else None
        write_atomic(launcher, (SOURCE / "scripts/launch_installed.py").read_bytes())
        try:
            select(root, release, previous, runtime)
        except Exception:
            if saved is None:
                launcher.unlink(missing_ok=True)
            else:
                write_atomic(launcher, saved)
            raise
    except Exception:
        shutil.rmtree(directory)
        raise
    # A housekeeping failure must never unwind a successful selection.
    if previous:
        try:
            prune_releases(root, old, release, previous)
        except (OSError, ValueError, KeyError, TypeError, RuntimeError) as error:
            print(f"安装已完成，暂缓清理旧版本，{error}", file=sys.stderr)
    return release["id"]


def rollback(root):
    state = read_state(root)
    previous = state["previous"]
    verify_window(previous, verify_release(root, previous))
    select(root, previous, state["current"], state["runtime"])
    return previous["id"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--install-root", type=Path, default=installation_root())
    parser.add_argument("--runtime-directory", type=Path)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--rollback", action="store_true")
    args = parser.parse_args()
    root = args.install_root.expanduser().resolve()
    try:
        root.mkdir(mode=0o700, parents=True, exist_ok=True)
        with (root / ".install.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            if args.rollback:
                version = rollback(root)
            else:
                selected = args.runtime_directory or os.environ.get("CLOSURE_RUNTIME_DIRECTORY")
                if not selected and (root / "current.json").exists():
                    try:
                        selected = read_state(root)["runtime"]
                        require(isinstance(selected, str) and Path(selected).is_absolute(), "运行目录无效")
                    except (KeyError, ValueError, ReleaseError) as error:
                        raise ReleaseError("请用 --runtime-directory 指定原运行目录以恢复安装记录") from error
                runtime = Path(selected).expanduser() if selected else Path.home() / ".closure/runtime"
                if not selected:
                    runtime.mkdir(mode=0o700, parents=True, exist_ok=True)
                require(runtime.is_dir(), "原运行目录不可用")
                jdk = java_home()
                with build(jdk, args.offline) as modules:
                    version = install(root, modules, jdk / "bin/java", runtime.resolve())
        print(f"CLOSURE_INSTALLED version={version}")
        print(root / "launch_installed.py")
        return 0
    except (OSError, TypeError, KeyError, ValueError, zipfile.BadZipFile, subprocess.SubprocessError,
            StartupError, ReleaseError) as error:
        print(f"安装未完成，{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
