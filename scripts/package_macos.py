#!/usr/bin/env python3
"""Build a self-contained local macOS app from a verified desktop release and native helper sources."""
import argparse
from datetime import date
import os
from pathlib import Path
import platform
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

from install_desktop import installation_root
from launch_installed import (ReleaseError, digest, read_state, release_directory, release_lock,
                              require, verify_release)
from verify_startup import StartupError, execute, java_home

APP_NAME = "可露希尔"
IDENTIFIER = "local.closure.desktop.preview"
# This is the existing WebKit profile. Keep it stable across host renames and upgrades.
RESUME_IDENTIFIER = "local.closure.desktop.preview.resume"
ART = Path(__file__).resolve().parent / "macos/BatIcon.java"
MODULES = ("java.se,jdk.unsupported,jdk.unsupported.desktop,jdk.charsets,jdk.localedata,jdk.crypto.ec,"
           "jdk.crypto.cryptoki,jdk.zipfs,jdk.httpserver,jdk.naming.dns,jdk.security.auth,jdk.management,jdk.jfr")
HOST = ART.with_name("ResumeHost.swift")
SWIFT_FILES = ("Automatic.swift", "Batch.swift", "Portals.swift", "Workspace.swift")


def run(*args):
    subprocess.run(list(map(str, args)), check=True, timeout=240)


def sign(bundle):
    run("/usr/bin/codesign", "--force", "--sign", "-", "--timestamp=none", bundle)
    run("/usr/bin/codesign", "--verify", "--deep", "--strict", bundle)


def native_inputs(source, work):
    """Stage just the native compilation units and attachment script."""
    inputs = source / "Sources"
    resources = source / "Resources"
    for directory in (source, inputs, resources):
        require(not directory.is_symlink() and directory.is_dir(), "缺少原生助手目录或目录为链接")
    for path in [*(inputs / name for name in SWIFT_FILES), resources / "Attachment.js"]:
        require(not path.is_symlink() and path.is_file() and path.stat().st_size > 0,
                "缺少原生助手文件或文件无效 " + path.name)
        shutil.copyfile(path, work / path.name)
    # The stand-alone helper opens its parent folder. A nested app should use the normal file picker.
    panel = work / "Workspace.swift"
    text = panel.read_text(encoding="utf-8")
    selected = "panel.directoryURL = batch.file?.url.deletingLastPathComponent()"
    standalone = selected + " ?? Bundle.main.bundleURL.deletingLastPathComponent()"
    panel.write_text(text.replace(standalone, selected), encoding="utf-8")


def embed_helper(contents, source, work, icon, version):
    native_inputs(source, work)
    helper = contents / "Helpers/ResumeAssistant.app"
    launcher = contents / "Helpers/ResumeLauncher"
    inner = helper / "Contents"
    (inner / "MacOS").mkdir(parents=True)
    (inner / "Resources").mkdir()
    swift = ("/usr/bin/xcrun", "swiftc", "-target", platform.machine() + "-apple-macosx14.0",
             "-module-cache-path", work / "swift-cache", "-O", "-parse-as-library")
    run(*swift, "-D", "RESUME_LAUNCHER", HOST, "-o", launcher)
    sign(launcher)
    run(*swift, HOST, *(work / name for name in SWIFT_FILES), "-o", inner / "MacOS/ResumeBatch")
    shutil.copyfile(work / "Attachment.js", inner / "Resources/Attachment.js")
    shutil.copyfile(icon, inner / "Resources/Closure.icns")
    info = dict(CFBundleName="简历助手", CFBundleDisplayName="简历助手", CFBundleExecutable="ResumeBatch",
                CFBundleIdentifier=RESUME_IDENTIFIER, CFBundlePackageType="APPL", CFBundleVersion=version,
                CFBundleShortVersionString=version, CFBundleIconFile="Closure.icns", LSMinimumSystemVersion="14.0",
                CFBundleDevelopmentRegion="zh_CN", CFBundleLocalizations=["zh_CN"], NSPrincipalClass="NSApplication",
                NSHighResolutionCapable=True, LSUIElement=True)
    (inner / "Info.plist").write_bytes(plistlib.dumps(info))
    sign(helper)


def voice_settings(previous):
    """An upgrade may keep non-secret voice defaults, never credentials or arbitrary launch variables."""
    if previous is None:
        return {}
    info = plistlib.loads((previous / "Contents/Info.plist").read_bytes())
    require(info.get("CFBundleIdentifier") == IDENTIFIER, "旧版本应用标识不匹配")
    env = info.get("LSEnvironment", {})
    patterns = {"CLOSURE_VOICE_BACKEND": r"[a-zA-Z0-9_-]+", "CLOSURE_FISH_MODEL": r"[a-zA-Z0-9._-]+",
                "CLOSURE_FISH_REQUEST_TIMEOUT_SECONDS": r"[0-9]{1,5}",
                "CLOSURE_GPT_SOVITS_SERVER_AUTO_START": r"true|false"}
    return {key: env[key] for key, pattern in patterns.items()
            if isinstance(env.get(key), str) and re.fullmatch(pattern, env[key])}


def launch_options(runtime):
    require(runtime.is_absolute() and runtime.is_dir()
            and not any(c in str(runtime) for c in "\r\n$"), "原运行目录无效或含不支持的符号")
    # Without an AWT name the running Dock item switches to the Java entry class.
    return (f"java-options=-Dapple.awt.application.name={APP_NAME}\n"
            f"java-options=-Duser.dir={runtime}\n")


def smoke(bundle, work, config, base):
    """Launch the real image with a temporary home. Real settings are added only after it exits."""
    home, runtime = work / "隔离 用户", work / "测试 目录"
    home.mkdir()
    runtime.mkdir()
    config.write_text(base + launch_options(runtime) + "java-options=-Dclosure.smokeTest=true\n"
                      + "java-options=-Duser.home=" + str(home) + "\n"
                      + "java-options=-Dclosure.expectedRuntimeDirectory=" + str(runtime) + "\n")
    sign(bundle)
    env = {k: os.environ[k] for k in ("PATH", "TMPDIR", "LANG") if k in os.environ}
    env["HOME"] = str(home)
    output = execute([str(bundle / "Contents/MacOS/Closure")], runtime, env, 90)
    for marker in ("CLOSURE_RUNTIME_DIRECTORY_PASS", "CLOSURE_BUNDLED_ART_READY",
                   "CLOSURE_NEW_MODEL_READY", "synthetic=false", "CLOSURE_FIRST_PAINT"):
        require(marker in output, "缺少打包启动结果 " + marker)
    print("CLOSURE_MACOS_SMOKE_PASS")


def package(root, source, destination, previous):
    require(platform.system() == "Darwin", "打包需要 macOS")
    require(destination.suffix == ".app" and not destination.is_symlink() and not destination.exists(),
            "请指定尚不存在的 .app 路径，保留旧版以便回退")
    jdk = java_home() / "bin"
    state = read_state(root)
    release = state["current"]
    options = launch_options(Path(state["runtime"]))
    voice = voice_settings(previous)
    destination.parent.mkdir(parents=True, exist_ok=True)
    version = date.today().strftime("%Y.%m.%d")
    # Cloud folders can add Finder metadata while jpackage signs its intermediate bundle.
    with tempfile.TemporaryDirectory(prefix="closure-macos-") as folder:
        work = Path(folder).resolve()
        require(work.stat().st_dev == destination.parent.stat().st_dev, "请先打包到本机系统卷，再复制应用")
        mods = work / "mods"
        mods.mkdir()
        with release_lock(release_directory(root, release)):
            for jar in verify_release(root, release):
                shutil.copyfile(jar, mods / jar.name)
        with zipfile.ZipFile(mods / "Closure.jar") as archive:
            require("images/closure-bat.png" in archive.namelist()
                    and "app/ui/ResumeMenuItem.class" in archive.namelist(), "请先安装含内置助手入口的最新版本")
        icon = work / "Closure.icns"
        run(jdk / "java", "-Djava.awt.headless=true", ART, work)
        run("/usr/bin/iconutil", "-c", "icns", work / "Closure.iconset", "-o", icon)
        run(jdk / "jlink", "--add-modules", MODULES, "--no-header-files", "--no-man-pages",
            "--strip-debug", "--output", work / "runtime")
        run(jdk / "jpackage", "--type", "app-image", "--name", "Closure", "--mac-package-name", APP_NAME,
            "--mac-package-identifier", IDENTIFIER, "--app-version", version, "--dest", work,
            "--runtime-image", work / "runtime", "--module-path", mods, "--module", "com.example.closure/app.Main",
            "--icon", icon, "--copyright", "Closure · 本机版")
        bundle = work / "Closure.app"
        contents = bundle / "Contents"
        require({p.name: digest(p) for p in (contents / "app/mods").iterdir()} == release["modules"],
                "打包后的模块与安装版本不一致")
        embed_helper(contents, source, work, icon, version)
        info_path = contents / "Info.plist"
        info = plistlib.loads(info_path.read_bytes())
        info.update(CFBundleDisplayName=APP_NAME, CFBundleName=APP_NAME, LSMinimumSystemVersion="14.0",
                    NSDesktopFolderUsageDescription="可露希尔在原运行目录中读取配置并保存语音缓存。")
        if voice:
            info["LSEnvironment"] = voice
        info_path.write_bytes(plistlib.dumps(info))
        config = contents / "app/Closure.cfg"
        base = config.read_text().rstrip() + "\n"
        smoke(bundle, work, config, base)
        config.write_text(base + options)
        sign(bundle)
        require(not destination.exists() and not destination.is_symlink(), "打包期间目标已存在")
        bundle.rename(destination)
        print("CLOSURE_MACOS_PACKAGE_READY", destination)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--install-root", type=Path, default=installation_root())
    parser.add_argument("--resume-source", type=Path, required=True, help="本地 ResumeBatch 工程目录")
    parser.add_argument("--output", type=Path, default=Path.home() / "Applications" / f"{APP_NAME}.app")
    parser.add_argument("--previous-app", type=Path, help="沿用旧版可露希尔.app 中的非敏感语音启动参数")
    args = parser.parse_args()
    try:
        package(args.install_root.expanduser().resolve(), args.resume_source.expanduser().absolute(),
                args.output.expanduser().absolute(), args.previous_app.expanduser() if args.previous_app else None)
        return 0
    except (OSError, KeyError, ValueError, TypeError, plistlib.InvalidFileException, zipfile.BadZipFile,
            subprocess.SubprocessError, ReleaseError, StartupError) as error:
        print(f"打包未完成，{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
