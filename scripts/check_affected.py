#!/usr/bin/env python3
"""Run only checks affected by the exact change set. Never fall back to a full suite."""
import argparse
import fnmatch
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NATIVE = {
    "BundledResourcesWindowTest": "nativeBundledResourcesTest",
    "ResetWatchWindowTest": "nativeResetWatchTest",
    "WorkbenchSettingsMenuTest": "nativeSettingsMenuTest",
    "MemoryWindowTest": "nativeMemoryTest",
    "WorkbenchArtWindowTest": "nativeWorkbenchArtTest",
    "AccountMenuWindowTest": "nativeAccountMenuTest",
    "AccountManagerWindowTest": "nativeAccountManagerTest",
    "AccountFundsWindowTest": "nativeAccountFundsTest",
    "PetSpeechBubbleWindowTest": "nativeSpeechBubbleTest",
    "MainStartupWindowTest": "nativeMainStartupTest",
    "NewModelWindowTest": "nativeSpriteTest",
    "PetWorkbenchDockTest": "nativeDockTest",
    "WorkbenchWindowTest": "nativeWorkbenchTest",
    "ChatWindowLifecycleTest": "nativeChatTest",
    "ChatTypographyLayoutTest": "nativeTypographyTest",
    "StartupGreetingWindowTest": "nativeGreetingTest",
    "WorkbenchBalanceWindowTest": "nativeBalanceTest",
    "OpenAiAdminWindowTest": "nativeAdminTest",
    "FundsSyncWindowTest": "nativeFundsTest",
    "PersistentAdminWindowTest": "nativePersistentAdminTest",
    "PersistentAdminRestartWindowTest": "nativeRestartAdminTest",
    "MacOsKeychainNativeTest": "nativeKeychainTest",
}
GROUPS = {
    "bundled-art": (["app/assets/BundledAssetsTest.java", "app/character/animation/sprite/SpriteModelTest.java", "app/ui/chat/WorkbenchAssetsTest.java"], [], ["BundledResourcesWindowTest"]),
    "bundled-voice": (["app/voice/Bundled*Test.java", "app/voice/FishAudioClientTest.java", "app/voice/FishAudioConfigTest.java", "app/service/ChatSpeechControllerTest.java"], [], []),
    "reset-feed": (["app/resetwatch/ResetFeedTest.java"], [], []),
    "course-ai-import": (["app/reminder/AiCourseScheduleImportConverterTest.java"], [], []),
    "reset-watch": (["app/resetwatch/*Test.java"], [], ["ResetWatchWindowTest"]),
    "reset-watch-window": ([], [], ["ResetWatchWindowTest"]),
    "reset-watch-fixture": ([], [], []),
    "greeting-window": ([], [], ["StartupGreetingWindowTest"]),
    "settings-menu": ([], [], ["WorkbenchSettingsMenuTest"]),
    "memory-window": ([], [], ["MemoryWindowTest"]),
    "memory-fixture": ([], [], []),
    "memory-probe": (["app/memory/ConversationStoreTest.java"], [], []),
    "conversation-memory": (["app/memory/*Test.java", "app/service/ChatServiceTest.java", "app/service/ConversationHistoryTest.java"], [], ["MemoryWindowTest", "ChatWindowLifecycleTest"]),
    "memory-ui": ([], [], ["MemoryWindowTest", "ChatWindowLifecycleTest"]),
    "workbench-art": (["app/ui/chat/WorkbenchAssetsTest.java"], [],
                      ["WorkbenchArtWindowTest", "WorkbenchWindowTest", "PetWorkbenchDockTest", "ChatTypographyLayoutTest"]),
    "workbench-surface": ([], [], ["WorkbenchWindowTest", "PetWorkbenchDockTest", "ChatTypographyLayoutTest"]),
    "workbench-style": ([], [], ["WorkbenchArtWindowTest", "WorkbenchWindowTest", "PetWorkbenchDockTest", "ChatTypographyLayoutTest"]),
    "workbench-changes": (["app/ui/chat/ProjectChangesTest.java"], [], ["WorkbenchWindowTest", "PetWorkbenchDockTest", "ChatTypographyLayoutTest"]),
    "workbench-window": ([], [], ["WorkbenchWindowTest"]),
    "settings-restart": ([], [], ["PersistentAdminRestartWindowTest"]),
    "theme-import": ([], ["test_workbench_assets"], []),
    "admin-state": (["app/billing/PersistentAdminServiceTest.java", "app/billing/RuntimeBalanceServiceTest.java", "app/billing/MacOsAdminKeyStoreTest.java"], [],
                    ["AccountMenuWindowTest", "AccountManagerWindowTest", "PersistentAdminRestartWindowTest"]),
    "account-settings": (["app/ui/account/AccountQueriesTest.java"], [],
                         ["AccountMenuWindowTest", "AccountManagerWindowTest", "AccountFundsWindowTest", "PetWorkbenchDockTest"]),
    "account-query": (["app/ui/account/AccountQueriesTest.java", "app/billing/BalanceReportTest.java"], [],
                      ["AccountMenuWindowTest", "PetWorkbenchDockTest"]),
    "account": (["app/ui/account/AccountQueriesTest.java", "app/billing/RuntimeBalanceServiceTest.java",
                 "app/billing/PersistentAdminServiceTest.java", "app/billing/OpenAiFundsTest.java"], [],
                ["AccountMenuWindowTest", "AccountManagerWindowTest", "AccountFundsWindowTest", "PersistentAdminRestartWindowTest"]),
    "funds-format": (["app/billing/BalanceReportTest.java"], [], ["AccountMenuWindowTest"]),
    "pet-window": (["app/character/CharacterControllerTest.java", "app/character/DesktopRoamingControllerTest.java"], [],
                   ["MainStartupWindowTest", "PetWorkbenchDockTest", "AccountMenuWindowTest"]),
    "speech-bubble": ([], [], ["PetSpeechBubbleWindowTest"]),
    "workflow": ([], ["test_check_affected", "test_ai_dispatch", "test_ai_workflow"], []),
    "selection": ([], ["test_check_affected"], []),
    "dispatch": ([], ["test_ai_dispatch", "test_check_affected"], []),
    "model": (["app/character/**/*Test.java", "app/character/*Test.java", "app/ui/pet/*Test.java"],
              [], ["NewModelWindowTest", "PetWorkbenchDockTest", "MainStartupWindowTest"]),
    "startup": ([], [], ["MainStartupWindowTest"]),
    "desktop-release": ([], ["test_installed_desktop"], []),
    "pet-startup": (["app/ui/PetStartupTest.java"], [], ["StartupGreetingWindowTest", "ResetWatchWindowTest"]),
    "launcher": ([], ["test_launch_desktop", "test_startup"], ["MainStartupWindowTest"]),
    "import": ([], ["test_pet_model_import"], []),
    "billing": (["app/billing/*Test.java"], [],
                ["AccountMenuWindowTest", "AccountManagerWindowTest", "AccountFundsWindowTest",
                 "PersistentAdminRestartWindowTest", "MacOsKeychainNativeTest"]),
    "weather": (["app/weather/*Test.java"], [], ["StartupGreetingWindowTest"]),
    "reminder": (["app/reminder/*Test.java"], [], []),
    "ai": (["app/ai/*Test.java", "app/service/ChatService*Test.java",
            "app/service/ConversationHistoryTest.java"], [], ["ChatWindowLifecycleTest"]),
    "chat": (["app/service/Assistant*Test.java", "app/service/Chat*Test.java",
              "app/service/ConversationHistoryTest.java", "app/service/PromptEnvironmentContextTest.java",
              "app/service/SpeechTextSanitizerTest.java"], [], ["ChatWindowLifecycleTest"]),
    "speech": (["app/voice/*Test.java", "app/service/*Speech*Test.java",
                "app/service/PcmAudioStreamTest.java"], [], ["ChatWindowLifecycleTest", "StartupGreetingWindowTest"]),
    "chat-ui": ([], [], ["ChatWindowLifecycleTest", "ChatTypographyLayoutTest"]),
    "workbench": ([], [], ["WorkbenchWindowTest", "PetWorkbenchDockTest", "ChatTypographyLayoutTest",
                            "WorkbenchBalanceWindowTest", "OpenAiAdminWindowTest", "FundsSyncWindowTest",
                            "PersistentAdminWindowTest"]),
    "mascot": ([], [], ["WorkbenchWindowTest", "PetWorkbenchDockTest"]),
    "fonts": (["app/ui/UiFontsTest.java"], [], ["ChatTypographyLayoutTest"]),
    "qwen-adapter": ([], ["test_qwen_adapter"], []),
    "qwen-training": ([], ["test_qwen_joint_training"], []),
    "qwen-startup": ([], ["test_qwen_startup"], []),
    "qwen-consistency": ([], ["test_qwen_voice_consistency"], []),
    "build": ([], [], []),
}
RETIRED_MODEL_TESTS = {"PetPointerWindowTest", "PetRoamingWindowTest",
                       "SpinePlayerTest", "SpineRendererTest", "SpinePoseAnimatorTest", "SoftwareRasterizerTest"}


class ScopeError(RuntimeError):
    pass


def git(root, *args):
    result = subprocess.run(["git", *args], cwd=root, capture_output=True, check=True, timeout=20)
    return result.stdout


def commit(root, ref):
    if not isinstance(ref, str) or not ref or ref.startswith("-") or not re.fullmatch(r"[A-Za-z0-9_./^-]+", ref):
        raise ScopeError("Invalid test-scope Git reference")
    return git(root, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}").decode().strip()


def resolve_scope(root, environ):
    head = commit(root, "HEAD")
    expected = environ.get("CLOSURE_TEST_HEAD")
    if expected and commit(root, expected) != head:
        raise ScopeError("Test scope head does not match the checked-out commit")
    base = environ.get("CLOSURE_TEST_BASE")
    if not base and environ.get("GITHUB_EVENT_PATH"):
        event = json.loads(Path(environ["GITHUB_EVENT_PATH"]).read_bytes())
        if "pull_request" in event:
            base = event["pull_request"]["base"]["sha"]
            if event["pull_request"]["head"]["sha"] != head:
                raise ScopeError("CI must check out the exact PR head")
        else:
            base = event.get("before")
    if not base:
        try:
            remote = commit(root, "origin/main")
            base = git(root, "merge-base", remote, head).decode().strip() if remote != head else head + "^"
        except subprocess.CalledProcessError:
            base = head + "^"
    if base == "0" * 40:
        raise ScopeError("Initial push has no change base; provide CLOSURE_TEST_BASE explicitly")
    return commit(root, base), head


def paths_between(root, base, head):
    raw = git(root, "diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", base, head)
    return sorted(value.decode() for value in raw.split(b"\0") if value)


def dependency_changes(root, base, head):
    def artifacts(ref):
        try:
            xml = ET.fromstring(git(root, "show", ref + ":pom.xml"))
        except subprocess.CalledProcessError:
            return {}
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        properties = {node.tag.split("}")[-1]: node.text for node in xml.findall("./m:properties/*", ns)}
        result = {}
        for dependency in xml.findall("./m:dependencies/m:dependency", ns):
            name = dependency.findtext("m:artifactId", namespaces=ns)
            version = dependency.findtext("m:version", default="", namespaces=ns)
            if version.startswith("${") and version.endswith("}"):
                version = properties.get(version[2:-1], version)
            result[name] = version
        return result
    before, after = artifacts(base), artifacts(head)
    return {name for name in set(before) | set(after) if before.get(name) != after.get(name)}


def groups_for(path, dependency_delta=None):
    if path.endswith(".md"):
        return set(), []
    if path.startswith("scripts/tests/test_") and path.endswith(".py"):
        return set(), [Path(path).stem]
    if path == "scripts/import_workbench_assets.py":
        return {"theme-import", "workbench-art"}, []
    if path == "scripts/check_affected.py":
        return {"selection"}, []
    if path in {"scripts/ai_dispatch.py", "scripts/ai_dispatch_config.json"}:
        return {"dispatch"}, []
    if path in {"scripts/ai_workflow.py", ".github/workflows/ai-workflow.yml", "docs/ai/templates/task.spec.json"}:
        return {"workflow"}, []
    if path in {"pom.xml", "src/main/java/module-info.java"}:
        if path == "pom.xml" and dependency_delta:
            if dependency_delta <= {"sqlite-jdbc"}:
                return {"conversation-memory", "build"}, []
            if dependency_delta <= {"spine-libgdx", "gdx"}:
                return {"model", "build"}, []
            if all(value.startswith("javafx-") for value in dependency_delta):
                return {"workbench", "chat-ui", "fonts", "model", "build"}, []
            raise ScopeError("New dependency needs an explicit affected-test mapping: " + ", ".join(sorted(dependency_delta)))
        return ({"conversation-memory", "build"} if path.endswith("module-info.java") else {"build"}), []
    if path.startswith(".mvn/") or path in {"mvnw", "mvnw.cmd"}:
        return {"build", "launcher"}, []
    if path in {"scripts/install_desktop.py", "scripts/launch_installed.py"}:
        return {"desktop-release", "launcher"}, []
    if path in {"src/main/java/app/ui/PetStartup.java", "src/test/java/app/ui/PetStartupTest.java"}:
        return {"pet-startup", "startup"}, []
    if path in {"scripts/launch_desktop.py", "scripts/launch-desktop.command", "scripts/verify_startup.py"}:
        return {"launcher"}, []
    if path in {"scripts/import_pet_model.py", "scripts/pet_smoke_assets.py"}:
        return {"model", "import", "launcher"}, []
    if path == "scripts/import_workbench_mascot.py":
        return {"mascot"}, []
    if path.startswith("scripts/"):
        for token, group in [("voice_consistency", "qwen-consistency"), ("joint_training", "qwen-training"),
                             ("qwen_adapter", "qwen-adapter"), ("qwen", "qwen-startup")]:
            if token in path:
                return {group}, []
        raise ScopeError("Script needs an affected-test mapping: " + path)
    if path.startswith("src/main/resources/bundled/art/") or Path(path).name in {"BundledAssets.java", "BundledAssetsTest.java", "BundledResourcesWindowTest.java", "SpriteModel.java", "WorkbenchAssets.java", "WorkbenchMascot.java"}:
        return {"bundled-art"}, []
    if path.startswith("src/main/resources/bundled/voice/") or ("/voice/" in path and Path(path).name.startswith("Bundled")) or Path(path).name in {"FishAudioClient.java", "FishAudioClientTest.java", "FishAudioConfig.java", "FishAudioConfigTest.java", "ChatSpeechController.java", "ChatSpeechControllerTest.java"}:
        return {"bundled-voice"}, []
    if path == "src/main/java/app/Main.java":
        return {"startup"}, []
    if Path(path).name == "ResetFeed.java":
        return {"reset-feed"}, []
    if Path(path).name in {"AiCourseScheduleImportConverter.java", "AiCourseScheduleImportConverterTest.java"}:
        return {"course-ai-import"}, []
    if Path(path).name == "ResetLinks.java":
        return {"reset-watch-window", "speech-bubble", "workbench-surface"}, []
    if path.startswith("src/test/java/app/resetwatch/") and path.endswith("Test.java"):
        return {"reset-watch-fixture"}, []
    if "/resetwatch/" in path:
        return {"reset-watch-window" if "/ui/" in path else "reset-watch"}, []
    if Path(path).name == "StartupGreetingWindowTest.java":
        return {"greeting-window"}, []
    if Path(path).name == "ResetWatchWindowTest.java":
        return {"reset-watch-window"}, []
    if path == "src/main/resources/ui/settings-menu.css" or Path(path).name in {"WorkbenchSettingsMenu.java", "WorkbenchSettingsMenuTest.java"}:
        return {"settings-menu"}, []
    if path == "src/main/resources/ui/message-bubbles.css":
        return {"chat-ui"}, []
    if path == "src/main/resources/ui/workbench.css":
        return {"workbench-style"}, []
    if Path(path).name in {"WorkbenchView.java", "WorkbenchWindow.java"}:
        return {"workbench-surface", "memory-ui"}, []
    if path.startswith("src/"):
        if path == "src/test/java/app/ui/chat/MemoryWindowTest.java":
            return {"memory-window"}, []
        if path.startswith("src/test/java/app/memory/"):
            return ({"memory-probe"} if Path(path).name == "MemoryRestartProbe.java" else {"memory-fixture"}), []
        if "/memory/" in path or Path(path).name == "ChatService.java":
            return {"conversation-memory"}, []
        if Path(path).name in {"MemoryWindow.java", "MemoryWindowTest.java", "MemoryRestartProbe.java"}:
            return {"memory-ui"}, []
        if Path(path).name == "WorkbenchWindowTest.java":
            return {"workbench-window"}, []
        if Path(path).name == "ChatTypographyLayoutTest.java":
            return {"workbench-surface"}, []
        if Path(path).name in {"ProjectChanges.java", "ProjectChangesTest.java", "WorkbenchProjectPane.java"}:
            return {"workbench-changes"}, []
        if Path(path).name in {"PersistentAdminRestartWindowTest.java", "PersistentAdminRestartProbe.java"}:
            return {"settings-restart"}, []
        if Path(path).name in {"RuntimeBalanceService.java", "PersistentAdminServiceTest.java"}:
            return {"admin-state"}, []
        if Path(path).name in {"AccountManagerWindow.java", "BalanceSyncWindow.java", "AccountManagerWindowTest.java", "AccountFundsWindowTest.java"}:
            return {"account-settings"}, []
        if Path(path).name in {"AccountQueries.java", "PetAccountMenus.java", "AccountQueriesTest.java", "AccountMenuWindowTest.java"}:
            return {"account-query"}, []
        if any(name in path for name in ["WorkbenchAssets", "WorkbenchFeedback", "WorkbenchArtWindowTest", "WorkbenchTheme"]):
            return {"workbench-art"}, []
        if Path(path).name in {"WorkbenchBalancePane.java", "WorkbenchBalanceWindowTest.java", "OpenAiAdminWindowTest.java",
                               "FundsSyncWindowTest.java", "PersistentAdminWindowTest.java", "PersistentAdminRestartWindowTest.java",
                               "PersistentAdminRestartProbe.java"}:
            return {"account"}, []
        if "/ui/account/" in path:
            return {"account"}, []
        if path in {"src/main/java/app/billing/BalanceReport.java", "src/test/java/app/billing/BalanceReportTest.java"}:
            return {"funds-format"}, []
        if path == "src/main/java/app/ui/PetWindow.java":
            return {"pet-window", "startup"}, []
        if path in {"src/main/java/app/ui/quick/PetSpeechBubbleWindow.java",
                    "src/test/java/app/ui/quick/PetSpeechBubbleWindowTest.java"}:
            return {"speech-bubble"}, []
        if any(value in path for value in ["/billing/", "WorkbenchBalance", "OpenAiAdmin", "FundsSync", "PersistentAdmin", "OpenAiFunds"]):
            return {"billing"}, []
        if "/character/" in path or "/ui/pet/" in path or "/animations/" in path:
            return {"model"}, []
        if path in {"src/main/java/app/Main.java", "src/main/java/app/ui/PetWindow.java"}:
            return {"model", "startup"}, []
        if "MainStartupWindowTest" in path:
            return {"startup"}, []
        if "/weather/" in path or "StartupGreeting" in path:
            return {"weather"}, []
        if "/reminder/" in path:
            return {"reminder"}, []
        if "/ai/" in path:
            return {"ai"}, []
        if "/voice/" in path:
            return {"speech"}, []
        if "/service/" in path:
            return ({"speech"} if any(value in path for value in ["Speech", "Audio", "Pcm"]) else {"chat"}), []
        if any(value in path for value in ["WorkbenchMascot", "PetWorkbenchDock", "WorkbenchPetDock"]):
            return {"mascot"}, []
        if any(value in path for value in ["UiFonts", "Typography", "/ui/fonts/"]):
            return {"fonts"}, []
        if "/ui/chat/" in path or "/ui/workbench" in path:
            return ({"workbench"} if "Workbench" in Path(path).name else {"chat-ui"}), []
        if "/images/" in path or "/util/AvatarLoader" in path:
            return {"chat-ui", "mascot"}, []
        if "/prompts/" in path or "/chat/model/" in path:
            return {"chat"}, []
        if path.endswith((".fxml", ".properties.example")) or "/audio" in path:
            return {"build"}, []
        raise ScopeError("Runtime path needs an affected-test mapping: " + path)
    if path == "docs/character/preview-spine.command":
        return {"model"}, []
    if path.startswith(("docs/", ".agents/")) or path in {"README.md", "AGENTS.md", "CLAUDE.md", ".gitignore"}:
        return set(), []
    if path.startswith(".github/") and path.endswith(".md"):
        return set(), []
    raise ScopeError("Path needs an affected-test mapping: " + path)


def select(paths, root=ROOT, dependency_delta=None, path_groups=None):
    groups, python, reasons = set(), set(), {}
    for path in sorted(set(paths)):
        chosen, direct_python = (path_groups[path], []) if path_groups and path in path_groups else groups_for(path, dependency_delta)
        groups.update(chosen)
        python.update(direct_python)
        reasons[path] = sorted(chosen) + direct_python
    patterns, natives = set(), set()
    for group in groups:
        tests, modules, native = GROUPS[group]
        patterns.update(tests)
        python.update(modules)
        natives.update(native)
    java = set()
    for path in (root / "src/test/java").rglob("*Test.java"):
        relative = path.relative_to(root / "src/test/java").as_posix()
        if path.stem in natives:
            continue
        if path.stem in NATIVE or path.stem in RETIRED_MODEL_TESTS:
            continue
        if any(fnmatch.fnmatchcase(relative, pattern) for pattern in patterns):
            java.add(relative[:-5].replace("/", "."))
    # An edited test itself is in scope even when its production file was unchanged.
    for path in paths:
        if path.startswith("src/test/java/") and path.endswith("Test.java") and (root / path).is_file():
            name = Path(path).stem
            if name in NATIVE:
                natives.add(name)
            elif name not in RETIRED_MODEL_TESTS:
                java.add(path[len("src/test/java/"):-5].replace("/", "."))
    natives = sorted(name for name in natives if any((root / "src/test/java").rglob(name + ".java")))
    return {"groups": sorted(groups), "paths": sorted(set(paths)), "reasons": reasons,
            "python": sorted("scripts.tests." + name for name in python),
            "java": sorted(java), "native": natives,
            "build": bool(groups & {"model", "startup", "launcher", "build", "billing", "weather", "reminder", "ai",
                                    "chat", "speech", "chat-ui", "workbench", "mascot", "fonts", "speech-bubble", "account", "funds-format", "pet-window", "workbench-art", "workbench-surface", "workbench-style", "workbench-changes", "workbench-window", "settings-restart", "account-query", "account-settings", "admin-state", "conversation-memory", "memory-ui", "memory-fixture", "memory-probe", "memory-window", "settings-menu", "reset-watch", "reset-watch-window", "reset-watch-fixture", "greeting-window", "reset-feed", "course-ai-import", "bundled-art", "bundled-voice"}),
            "startup": bool(groups & {"model", "startup", "launcher", "build"}),
            "clean_build": any((path.endswith(".java") or path.startswith("src/main/resources/")) and not (root / path).exists()
                               for path in paths),
            "specs": sorted(path for path in paths if path.startswith("docs/ai/tasks/") and path.endswith(".json")
                            and (root / path).is_file())}


def pet_notification_regions(before, after):
    """Prove only the reset bridge and/or greeting methods changed, never other pet code."""
    patterns = {
        "reset-watch-window": (r"(?m)^    private void initResetWatch\(\) \{", "    private void openResetWatchSettings() {",
                               {"initResetWatch", "showResetWatchMessage"}),
        "greeting-window": (r"(?m)^    private (?:void|CompletableFuture<String>) showStartupWeatherGreeting\(", "    private String safeErrorMessage(",
                            {"showStartupWeatherGreeting", "showStartupWeatherGreetingAfterSpeechReady"}),
    }
    if before == after:
        return set()
    masks, chosen = [], set()
    for group, (pattern, end, allowed) in patterns.items():
        regions = []
        for text in [before, after]:
            starts = list(re.finditer(pattern, text))
            if len(starts) != 1 or text.count(end) != 1:
                return set()
            begin, finish = starts[0].start(), text.index(end)
            if begin >= finish:
                return set()
            body = text[begin:finish]
            members = re.findall(r"(?m)^    (?:private|protected|public) .*$", body)
            for member in members:
                match = re.match(r"    private (?:void|CompletableFuture<(?:String|Void)>) (\w+)\(", member)
                if not match or match[1] not in allowed:
                    return set()
            regions.append((begin, finish, body))
        masks.append((group, regions))
        if regions[0][2] != regions[1][2]:
            chosen.add(group)
    surrounding = []
    for index, text in enumerate([before, after]):
        for group, regions in sorted(masks, key=lambda item: item[1][index][0], reverse=True):
            begin, finish, _ = regions[index]
            text = text[:begin] + "<owned-notification-region:" + group + ">" + text[finish:]
        surrounding.append(text)
    return chosen if surrounding[0] == surrounding[1] else set()


def reset_bridge_only_edit(before, after):
    return pet_notification_regions(before, after) == {"reset-watch-window"}


def plan(root, environ):
    base, head = resolve_scope(root, environ)
    paths = paths_between(root, base, head)
    overrides, method_scopes = {}, {}
    pet = "src/main/java/app/ui/PetWindow.java"
    if pet in paths:
        try:
            before, after = (git(root, "show", ref + ":" + pet).decode() for ref in [base, head])
            owned = pet_notification_regions(before, after)
            if owned:
                overrides[pet] = owned
                method_scopes[pet] = "Only notification regions " + ", ".join(sorted(owned)) + " changed; all surrounding source is identical."
        except subprocess.CalledProcessError:
            pass  # A new/deleted owner has no narrow proof; keep the normal owner scope.
    result = select(paths, root, dependency_changes(root, base, head) if "pom.xml" in paths else None, overrides)
    if method_scopes:
        result["method_scopes"] = method_scopes
    result.update(base=base, head=head, tree=git(root, "rev-parse", head + "^{tree}").decode().strip())
    return result


def clean_env(environ):
    return {key: value for key, value in environ.items()
            if not re.search(r"TOKEN|SECRET|PASSWORD|API_KEY|CREDENTIAL", key, re.I)
            and not key.startswith(("CLOSURE_", "GITHUB_", "OPENAI_", "ANTHROPIC_", "FISH_", "AWS_", "AZURE_", "GOOGLE_"))}


def execute(argv, root, environ):
    print("AFFECTED_CHECK " + json.dumps(argv), flush=True)
    subprocess.run(argv, cwd=root, env=environ, check=True, timeout=600)


def run_phase(scope, phase, root=ROOT, environ=None, run=execute):
    env = clean_env(os.environ if environ is None else environ)
    executed = []
    def call(argv, child_env=None):
        executed.append(argv)
        run(argv, root, env if child_env is None else child_env)
    if phase == "contract":
        call(["git", "diff", "--check", scope["base"], scope["head"]])
        for spec in scope["specs"]:
            call(["python3", "scripts/ai_workflow.py", "validate", "--task", spec])
        if scope["python"]:
            call(["python3", "-m", "unittest", "-v", *scope["python"]])
    if phase in {"unit", "delivery"}:
        cleaned = False
        if phase == "unit" and scope["java"]:
            argv = ["./mvnw", "-B", "-Djava.awt.headless=true", "-Dtest=" + ",".join(scope["java"])]
            if scope["clean_build"]:
                argv.append("clean")
                cleaned = True
            call(argv + ["test"])
        if scope["build"]:
            call(["./mvnw", "-B", "-DskipTests"] + (["clean"] if scope["clean_build"] and not cleaned else []) + ["package"])
    if phase in {"runtime", "delivery"}:
        if scope["startup"]:
            call(["python3", "scripts/verify_startup.py"])
        if "desktop-release" in scope["groups"]:
            with tempfile.TemporaryDirectory(prefix="closure-install-test-") as folder:
                call(["python3", "scripts/install_desktop.py", "--install-root", str(Path(folder) / "app"),
                      "--runtime-directory", folder])
        if scope["native"] and platform.system() == "Darwin":
            native_env = dict(env)
            assets = Path.home() / ".closure/assets/pet"
            if (assets / "model.properties").is_file():
                native_env["CLOSURE_PET_ASSETS_DIRECTORY"] = str(assets)
            for name in scope["native"]:
                case = next((root / "src/test/java").rglob(name + ".java"))
                qualified = case.relative_to(root / "src/test/java").as_posix()[:-5].replace("/", ".")
                argv = ["./mvnw", "-B", "-o", "-Djava.awt.headless=false",
                        "-Dclosure." + NATIVE[name] + "=true", "-Dclosure.uiSounds.silent=true", "-Dtest=" + qualified]
                if name in {"NewModelWindowTest", "PetWorkbenchDockTest"} and (assets / "model.properties").is_file():
                    argv.append("-Dclosure.realPetAssets=" + str(assets))
                call(argv + ["test"], native_env)
                report = ET.parse(root / "target/surefire-reports" / ("TEST-" + qualified + ".xml")).getroot()
                if int(report.get("tests", "0")) == 0 or int(report.get("skipped", "0")):
                    raise ScopeError("Selected native fixture did not execute: " + qualified)
        elif scope["native"]:
            print("AFFECTED_NATIVE_NOT_RUN platform=" + platform.system(), flush=True)
    return executed


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=["plan", "contract", "unit", "runtime", "delivery"])
    parser.add_argument("--github-output", type=Path)
    args = parser.parse_args(argv)
    try:
        scope = plan(ROOT, os.environ)
        print("AFFECTED_TEST_PLAN " + json.dumps(scope, ensure_ascii=False), flush=True)
        if args.github_output:
            with args.github_output.open("a") as output:
                output.write("build=" + str(scope["build"]).lower() + "\n")
                output.write("startup=" + str(scope["startup"]).lower() + "\n")
                output.write("fonts=" + str(scope["startup"] or "fonts" in scope["groups"]).lower() + "\n")
        executed = [] if args.phase == "plan" else run_phase(scope, args.phase)
        folder = ROOT / ".ai-workflow/test-scope" / scope["head"]
        folder.mkdir(parents=True, exist_ok=True)
        (folder / (args.phase + ".json")).write_text(json.dumps({"phase": args.phase, "plan": scope, "commands": executed,
                    "status": "PASS" if executed else "NOT_APPLICABLE"}, ensure_ascii=False, indent=2) + "\n")
        print("AFFECTED_PHASE " + args.phase + " " + ("PASS" if executed else "NOT_APPLICABLE"), flush=True)
        return 0
    except (ScopeError, subprocess.SubprocessError, ValueError, OSError) as failure:
        print("AFFECTED_PHASE_FAIL " + str(failure), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
