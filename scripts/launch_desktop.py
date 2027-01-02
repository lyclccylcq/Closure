#!/usr/bin/env python3
"""Build changed sources once, then launch the desktop JVM from its private runtime."""
import argparse
import contextlib
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import zipfile

from verify_startup import StartupError, java_home

CACHE_VERSION = 1
DEPENDENCY_GOAL = "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath"


def fingerprint(paths, root):
    value = hashlib.sha256()
    for path in sorted(paths):
        value.update(path.relative_to(root).as_posix().encode())
        value.update(b"\0")
        # Bundled media are verified by their hashed index and runtime loader. Avoid
        # reading 140 MB twice on every cached launch; ordinary code stays content-hashed.
        if "bundled" in path.relative_to(root).parts and path.suffix in {".png", ".wav"}:
            metadata = path.stat()
            value.update(f"media:{metadata.st_size}:{metadata.st_mtime_ns}".encode())
        else:
            value.update(path.read_bytes())
        value.update(b"\0")
    return value.hexdigest()


def build_identity(checkout):
    paths = [checkout / "pom.xml", checkout / "scripts/launch_desktop.py"]
    paths.extend(path for path in (checkout / "src/main").rglob("*") if path.is_file())
    return fingerprint(paths, checkout)


def output_identity(checkout):
    classes = checkout / "target/classes"
    if not (classes / "app/Main.class").is_file():
        raise StartupError("Desktop classes are not built")
    return fingerprint((path for path in classes.rglob("*") if path.is_file()), classes)


def dependency_signature(paths):
    return [{"path": str(path), "size": path.stat().st_size, "modified": path.stat().st_mtime_ns}
            for path in paths]


def cached_dependencies(checkout, jdk):
    try:
        cache = json.loads((checkout / "target/desktop-launch.json").read_text())
        paths = [Path(row["path"]) for row in cache["dependencies"]]
        if (cache["version"] != CACHE_VERSION or cache["jdk"] != str(jdk)
                or not paths or any(not path.is_absolute() or path.suffix != ".jar" or not path.is_file() for path in paths)
                or cache["source"] != build_identity(checkout)
                or cache["output"] != output_identity(checkout)
                or cache["dependencies"] != dependency_signature(paths)):
            return None
        return paths
    except (OSError, ValueError, KeyError, TypeError, StartupError):
        return None


@contextlib.contextmanager
def build_lock(target):
    # macOS/Linux launchers can be double-clicked again while the first build is running.
    import fcntl
    target.mkdir(parents=True, exist_ok=True)
    with (target / "desktop-launch.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def prepare_desktop(checkout, jdk, environment, offline=False):
    paths = cached_dependencies(checkout, jdk)
    if paths is not None:
        return paths, "cached-jvm"
    with build_lock(checkout / ".ai-workflow"):
        paths = cached_dependencies(checkout, jdk)
        if paths is not None:
            return paths, "cached-jvm"
        output = checkout / "target/desktop-classpath.txt"
        command = [str(checkout / "mvnw"), "-q"] + (["-o"] if offline else [])
        command += ["-DskipTests", "clean", "compile", DEPENDENCY_GOAL, "-DincludeScope=runtime",
                    "-Dmdep.regenerateFile=true", "-Dmdep.outputFile=" + str(output)]
        result = subprocess.run(command, cwd=checkout, env=environment)
        if result.returncode:
            raise StartupError("Desktop build failed; the app has not started")
        paths = []
        for item in output.read_text().strip().split(os.pathsep):
            path = Path(item)
            if not path.is_absolute() or path.suffix != ".jar" or not path.is_file():
                raise StartupError("Desktop dependency path is invalid")
            with zipfile.ZipFile(path) as archive:
                # JavaFX publishes empty unclassified jars beside the actual platform modules.
                if any(name.endswith(".class") for name in archive.namelist()):
                    paths.append(path)
        if not paths:
            raise StartupError("Desktop runtime dependencies are missing")
        cache = {"version": CACHE_VERSION, "jdk": str(jdk), "source": build_identity(checkout),
                 "output": output_identity(checkout), "dependencies": dependency_signature(paths)}
        with tempfile.NamedTemporaryFile(mode="w", dir=checkout / "target", delete=False) as stream:
            json.dump(cache, stream); temporary = Path(stream.name)
        os.replace(temporary, checkout / "target/desktop-launch.json")
        return paths, "built-jvm"


def desktop_command(checkout, runtime, jdk, dependencies, smoke=False):
    command = [str(jdk / "bin/java")]
    # Reuse the cache identity already verified during prepare_desktop. This is not a Git revision.
    try:
        identity = json.loads((checkout / "target/desktop-launch.json").read_text())["source"]
        if isinstance(identity, str) and re.fullmatch("[a-f0-9]{64}", identity):
            command.append("-Dclosure.sourceFingerprint=" + identity)
    except (OSError, KeyError, ValueError, TypeError):
        pass
    if smoke:
        command += ["-Dclosure.smokeTest=true", "-Dclosure.expectedRuntimeDirectory=" + str(runtime)]
    command += ["--module-path", os.pathsep.join(map(str, [checkout / "target/classes", *dependencies])),
                "--module", "com.example.closure/app.Main"]
    return command


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-directory", type=Path,
                        default=Path(os.environ.get("CLOSURE_RUNTIME_DIRECTORY", Path(__file__).resolve().parents[1])))
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--smoke", action="store_true", help="run the existing window startup self-check")
    parser.add_argument("--pet-only", action="store_true", help="compatibility option; startup always shows only the pet")
    args = parser.parse_args(argv)
    checkout = Path(__file__).resolve().parents[1]
    try:
        runtime = args.runtime_directory.resolve(strict=True)
        if not runtime.is_dir():
            raise StartupError("Runtime directory must be a directory")
        environment = dict(os.environ)
        jdk = java_home(); environment["JAVA_HOME"] = str(jdk)
        started = time.monotonic()
        dependencies, mode = prepare_desktop(checkout, jdk, environment, args.offline)
        print(f"CLOSURE_DESKTOP_LAUNCH source={checkout} runtime={runtime}", flush=True)
        print(f"CLOSURE_DESKTOP_READY mode={mode} preparation_ms={round((time.monotonic()-started)*1000)}", flush=True)
        return subprocess.call(desktop_command(checkout, runtime, jdk, dependencies, args.smoke),
                               cwd=runtime, env=environment)
    except (OSError, ValueError, zipfile.BadZipFile, StartupError) as error:
        print(str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
