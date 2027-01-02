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
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NATIVE = {
    "CoachWindowTest": "nativeCoachTest",
    "PlatformPaneTest": "nativePlatformTest",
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
    "coach": (["app/coach/*Test.java"], [], ["CoachWindowTest"]),
    "leetcode-bridge": ([], ["test_leetcode_bridge"], []),
    "platforms": (["app/platform/*Test.java", "app/ui/ResumeMenuItemTest.java"], [], ["PlatformPaneTest"]),
    "bundled-art": (["app/assets/BundledAssetsTest.java", "app/character/animation/sprite/SpriteModelTest.java", "app/ui/chat/WorkbenchAssetsTest.java"], [], ["BundledResourcesWindowTest"]),
    "bundled-voice": (["app/voice/Bundled*Test.java", "app/voice/FishAudioClientTest.java", "app/voice/FishAudioConfigTest.java", "app/service/ChatSpeechControllerTest.java"], [], []),
    "reset-feed": (["app/resetwatch/ResetFeedTest.java"], [], []),
    "course-ai-import": (["app/reminder/AiCourseScheduleImportConverterTest.java"], [], []),
    "github-brief": (["app/githubbrief/*Test.java"], [], ["ResetWatchWindowTest", "StartupGreetingWindowTest"]),
    "reset-watch": (["app/resetwatch/*Test.java"], [], ["ResetWatchWindowTest"]),
    "reset-watch-window": ([], [], ["ResetWatchWindowTest"]),
    "reset-watch-fixture": ([], [], []),
    "greeting-window": ([], [], ["StartupGreetingWindowTest"]),
    "settings-menu": ([], [], ["WorkbenchSettingsMenuTest"]),
    "desktop-build": (["app/service/DesktopBuildTest.java"], ["test_installed_desktop"], ["WorkbenchSettingsMenuTest"]),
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
    "project-review": (["app/service/ChatProject*Test.java"], [], ["WorkbenchWindowTest"]),
    "workbench-name": (["app/ui/account/AccountQueriesTest.java"], [], ["MainStartupWindowTest", "MemoryWindowTest"]),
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
    "pet-window": (["app/character/CharacterControllerTest.java", "app/character/DesktopRoamingControllerTest.java",
                    "app/ui/HolidayGreetingsTest.java"], [],
                   ["MainStartupWindowTest", "PetWorkbenchDockTest", "AccountMenuWindowTest"]),
    "pet-pointer": (["app/ui/PetPointerTest.java"], [],
                    ["MainStartupWindowTest", "NewModelWindowTest", "PetWorkbenchDockTest", "CoachWindowTest"]),
    "idle-chatter": (["app/ui/IdleChatterTest.java"], [], []),
    "desktop-schedule": (["app/ui/DesktopScheduleTest.java"], [], ["StartupGreetingWindowTest"]),
    "holiday-touch": (["app/ui/HolidayGreetingsTest.java", "app/service/ChatSpeechControllerTest.java",
                       "app/voice/BundledFixedPhrasesTest.java"], [], ["MainStartupWindowTest"]),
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
    "dialogue": (["app/service/Assistant*Test.java", "app/service/ChatCadenceTest.java",
                  "app/service/ChatService*Test.java", "app/service/ChatReasoningPolicyTest.java",
                  "app/service/ConversationHistoryTest.java", "app/service/PromptEnvironmentContextTest.java",
                  "app/service/SpeechTextSanitizerTest.java"], [], ["ChatWindowLifecycleTest"]),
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
    if path.startswith("browser/leetcode/") or path == "scripts/leetcode_bridge.py":
        return {"leetcode-bridge"}, []
    if path.startswith(("src/main/java/app/coach/", "src/main/java/app/ui/coach/",
                        "src/test/java/app/coach/", "src/test/java/app/ui/coach/")):
        return {"coach"}, []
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
            if dependency_delta == {"lunar"}:
                return {"holiday-touch", "build"}, []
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
    if path in {"scripts/package_macos.py", "scripts/macos/ResumeHost.swift"}:
        return {"desktop-release", "platforms"}, ["test_package_macos"]
    if path == "scripts/macos/BatIcon.java":
        return {"chat-ui"}, ["test_package_macos"]
    if path in {"scripts/install_desktop.py", "scripts/launch_installed.py"}:
        return {"desktop-release", "launcher"}, []
    if path in {"src/main/java/app/ui/PetStartup.java", "src/test/java/app/ui/PetStartupTest.java"}:
        return {"pet-startup", "startup"}, []
    if path in {"src/main/java/app/ui/PetPointer.java", "src/test/java/app/ui/PetPointerTest.java"}:
        return {"pet-pointer"}, []
    if path in {"src/main/java/app/ui/IdleChatter.java", "src/test/java/app/ui/IdleChatterTest.java"}:
        return {"idle-chatter"}, []
    if path in {"src/main/java/app/ui/DesktopSchedule.java", "src/test/java/app/ui/DesktopScheduleTest.java"}:
        return {"desktop-schedule", "reminder"}, []
    if path == "src/test/java/app/ui/PetScheduleFixture.java":
        return {"greeting-window"}, []
    if path in {"scripts/launch_desktop.py", "scripts/launch-desktop.command", "scripts/verify_startup.py"}:
        return {"launcher"}, []
    if path in {"scripts/import_pet_model.py", "scripts/pet_smoke_assets.py"}:
        return {"model", "import", "launcher"}, []
    if path == "scripts/import_workbench_mascot.py":
        return {"mascot"}, []
    if path in {"config/fish-voice.example.properties", "deploy/tts/start-fish-preview.sh",
                "deploy/tts/FishVoiceSmoke.java"}:
        return {"bundled-voice"}, ["test_fish_preview"]
    if path == "deploy/tts/qwen_runtime.py":
        return {"qwen-consistency"}, []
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
    if path == "src/main/java/app/util/JsonReader.java":
        return {"platforms", "reset-feed"}, []
    if Path(path).name in {"ResumeMenuItem.java", "ResumeMenuItemTest.java"}:
        return {"platforms", "pet-window"}, []
    if path.startswith(("src/main/java/app/platform/", "src/test/java/app/platform/")) or Path(path).name in {
            "PlatformPane.java", "PlatformPaneTest.java", "WorkbenchComponents.java",
            "ComponentPane.java", "ResumeAssistantPane.java"}:
        return {"platforms"}, []
    if Path(path).name == "ResetFeed.java":
        return {"reset-feed"}, []
    if Path(path).name in {"AiCourseScheduleImportConverter.java", "AiCourseScheduleImportConverterTest.java"}:
        return {"course-ai-import"}, []
    if Path(path).name == "ResetLinks.java":
        return {"reset-watch-window", "speech-bubble", "workbench-surface"}, []
    if path.startswith("src/test/java/app/resetwatch/") and path.endswith("Test.java"):
        return {"reset-watch-fixture"}, []
    if "/githubbrief/" in path or path.endswith("/ui/resetwatch/GitHubPane.java"):
        return {"github-brief"}, []
    if "/resetwatch/" in path:
        return {"reset-watch-window" if "/ui/" in path else "reset-watch"}, []
    if Path(path).name == "StartupGreetingWindowTest.java":
        return {"greeting-window"}, []
    if Path(path).name == "ResetWatchWindowTest.java":
        return {"reset-watch-window"}, []
    if path == "src/main/java/app/service/DesktopBuild.java":
        return {"desktop-build", "desktop-release"}, []
    if path == "src/main/resources/ui/daily-tools.css":
        return {"memory-window", "settings-menu"}, []
    if path == "src/main/java/app/ui/chat/WorkResumePane.java":
        return {"memory-window"}, []
    if path == "src/main/java/app/ui/chat/DiagnosticsWindow.java":
        return {"settings-menu"}, []
    if path == "src/main/resources/ui/settings-menu.css" or Path(path).name in {"WorkbenchSettingsMenu.java", "WorkbenchSettingsMenuTest.java"}:
        return {"settings-menu"}, []
    if path == "src/main/resources/ui/message-bubbles.css":
        return {"chat-ui"}, []
    if path == "src/main/resources/ui/workbench.css":
        return {"workbench-style"}, []
    if Path(path).name in {"WorkbenchView.java", "WorkbenchWindow.java",
                           "WorkbenchSessions.java", "WorkbenchSessionCell.java"}:
        return {"workbench-surface", "memory-ui"}, []
    if (path.startswith(("src/main/java/app/service/ChatProject", "src/main/java/app/ui/chat/ProjectReview"))
            or path == "src/main/resources/ui/project-review.css"):
        return {"project-review"}, []
    if path in {"src/main/java/app/service/ChatCadence.java",
                "src/main/resources/prompts/closure-system-prompt.txt",
                "src/main/resources/prompts/closure-role-card.zh-CN.txt"}:
        return {"dialogue"}, []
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
        if path in {"src/main/java/app/ui/HolidayGreetings.java", "src/test/java/app/ui/HolidayGreetingsTest.java",
                    "src/main/resources/META-INF/licenses/lunar-java.txt"}:
            return {"holiday-touch"}, []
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
    direct_tests = set()
    for path in sorted(set(paths)):
        chosen, direct_python = groups_for(path, dependency_delta)
        if path_groups and path in path_groups:
            chosen = path_groups[path]
        elif (path.startswith("src/test/java/") and path.endswith("Test.java")
              and Path(path).stem not in RETIRED_MODEL_TESTS and (root / path).is_file()):
            # A test exercises its owner, but changing it does not change that owner.
            # Helpers, probes and deleted tests still need the normal path mapping.
            direct_tests.add(path)
            reasons[path] = ["test:" + Path(path).stem]
            continue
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
    for path in direct_tests:
        name = Path(path).stem
        if name in NATIVE:
            natives.add(name)
        else:
            java.add(path[len("src/test/java/"):-5].replace("/", "."))
    natives = sorted(name for name in natives if any((root / "src/test/java").rglob(name + ".java")))
    return {"groups": sorted(groups), "paths": sorted(set(paths)), "reasons": reasons,
            "python": sorted("scripts.tests." + name for name in python),
            "java": sorted(java), "native": natives,
            "build": bool(direct_tests or groups & {"pet-pointer", "idle-chatter", "desktop-schedule", "desktop-build",
                                    "coach", "platforms", "workbench-name", "model", "startup", "launcher", "build", "billing", "weather", "reminder", "ai", "holiday-touch",
                                    "chat", "dialogue", "speech", "chat-ui", "workbench", "mascot", "fonts", "speech-bubble", "account", "funds-format", "pet-window", "workbench-art", "workbench-surface", "workbench-style", "workbench-changes", "workbench-window", "project-review", "settings-restart", "account-query", "account-settings", "admin-state", "conversation-memory", "memory-ui", "memory-fixture", "memory-probe", "memory-window", "settings-menu", "github-brief", "reset-watch", "reset-watch-window", "reset-watch-fixture", "greeting-window", "reset-feed", "course-ai-import", "bundled-art", "bundled-voice"}),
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
        "greeting-window": (r"(?m)^    private (?:void|CompletableFuture<String>) showStartupWeatherGreeting\(", "    private void initPopupMenu() {",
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


WORKBENCH = "src/main/java/app/ui/chat/WorkbenchWindow.java"
ACCOUNT = "src/main/java/app/ui/account/AccountQueries.java"
PET = "src/main/java/app/ui/PetWindow.java"
VIEW = "src/main/java/app/ui/chat/WorkbenchView.java"


def monitor_entry_change(path, before, after):
    """Compare only the GitHub and reset menu text and the existing notification bridge."""
    if path == VIEW:
        return (before.replace('shortcut("workbench-reset-watch", "Tibo 动态",',
                               'shortcut("workbench-reset-watch", "GitHub 与重置",')
                      .replace('"账户、会话与 Tibo 动态"', '"账户、会话、GitHub 与重置"')
                      .replace('"账户、会话与 Tibo 动态、版本与语音诊断"',
                               '"账户、会话、GitHub 与重置、版本与语音诊断"') == after and before != after)
    if path != PET:
        return False
    renamed = before.replace('resetItem = new JMenuItem("Tibo 动态…")', 'resetItem = new JMenuItem("GitHub 与重置…")')
    return renamed != before and (renamed == after or reset_bridge_only_edit(renamed, after))


# The startup fixture already checks the menu label. These other windows use
# that same label to navigate, for diagnostics or as example project content.
NAME_EXAMPLES = {
    "src/test/java/app/ui/pet/NewModelWindowTest.java",
    "src/test/java/app/ui/chat/PetWorkbenchDockTest.java",
    "src/test/java/app/ui/chat/ChatWindowLifecycleTest.java",
    "src/test/java/app/ui/chat/WorkbenchWindowTest.java",
}
NAME_METHODS = {
    "app.ui.account.AccountQueriesTest": "missingCredentialDirectsTheUserToManagementInsteadOfTreatingItAsZeroBalance",
    "app.ui.chat.MemoryWindowTest": "handoffsPersistInTheirProjectAndResumeWithoutReplacingDrafts",
}
DISPLAY_FIELD = re.compile(r'(?m)^    public static final String DISPLAY_NAME = "([\w.-]+)";$')
# Keep string and character literals intact, including embedded comment markers.
JAVA_TOKEN = re.compile(r'''"""[\s\S]*?"""|"(?:\\.|[^"\\\r\n])*"|'(?:\\.|[^'\\\r\n])*'|//[^\r\n]*|/\*[\s\S]*?\*/''')


def comments_only(before, after):
    # Unicode escapes are interpreted before Java tokenization. Do not guess
    # whether a comment is code or text inside a multi-line literal.
    if any(marker in source for source in (before, after) for marker in ('"""', r"\u", "\r")):
        return False

    def code(source):
        value = JAVA_TOKEN.sub(lambda m: " " if m[0].startswith("/") else m[0], source)
        return [line.rstrip() for line in value.split("\n") if line.strip()]
    return before != after and code(before) == code(after)


def display_rename(before, after):
    old, new = DISPLAY_FIELD.findall(before), DISPLAY_FIELD.findall(after)
    if len(old) == len(new) == 1 and old != new and DISPLAY_FIELD.sub("", before) == DISPLAY_FIELD.sub("", after):
        return old[0], new[0]
    return None


def shared_account_hint(before, after, old, new):
    """Allow replacing only the inline label in the existing credential hint."""
    literal = '请打开 ' + old + ' 的“设置／管理”'
    if before.count(literal) != 1:
        return False
    if before.replace(literal, '请打开 ' + new + ' 的“设置／管理”') == after:
        return True
    normalized = after.replace("import app.ui.chat.WorkbenchWindow;\n", "", 1)
    normalized = re.sub(r'请打开 " \+ WorkbenchWindow\.DISPLAY_NAME\s*\+ " 的“设置／管理”',
                        lambda _: literal, normalized, count=1)
    return before == normalized


def only_name_method(before, after, method, old, new):
    """Limit a suite only when all code outside its named test stays intact."""
    body = re.compile(r"(?m)^    @Test void " + re.escape(method)
                      + r"\(\) throws Exception \{\n(?:        .*\n|\n)*    \}$")
    if len(body.findall(before)) != 1 or len(body.findall(after)) != 1:
        return False
    # A fixture may also carry the display name in its JUnit method name.
    other, current = body.sub("", before), body.sub("", after)
    return other == current or other.replace("@Test void " + old.lower(), "@Test void " + new.lower()) == current


def java_scopes(root, paths, base, head):
    changes, overrides, reasons = {}, {}, {}
    for path in paths:
        if not path.startswith("src/") or not path.endswith(".java"):
            continue
        try:
            before, after = (git(root, "show", ref + ":" + path).decode() for ref in (base, head))
        except (subprocess.CalledProcessError, UnicodeDecodeError):
            continue  # Added, deleted or unreadable. Retain the ordinary mapping.
        changes[path] = before, after
        if comments_only(before, after):
            overrides[path] = set()
            reasons[path] = "Only comments or blank lines changed."
        elif path == "src/main/java/module-info.java" and before != after and (
                after.replace("    requires lunar;\n", "", 1) == before
                or before.replace("    requires lunar;\n", "", 1) == after):
            overrides[path] = {"holiday-touch", "build"}
            reasons[path] = "Only the offline holiday calendar module changed. Verify startup and pet taps."
        elif monitor_entry_change(path, before, after):
            overrides[path] = {"reset-watch-window"} if path == PET else {"settings-menu"}
            reasons[path] = "Only the GitHub and reset entry and its notification bridge can differ."
        elif path == PET:
            owned = pet_notification_regions(before, after)
            if owned:
                overrides[path] = owned
                reasons[path] = "Only notification regions " + ", ".join(sorted(owned)) + " changed; all surrounding source is identical."

    names = display_rename(*changes[WORKBENCH]) if WORKBENCH in changes else None
    if not names:
        return overrides, reasons, {}
    old, new = names
    overrides[WORKBENCH] = {"workbench-name"}
    reasons[WORKBENCH] = "Only DISPLAY_NAME changed. Check the title, menu, session label, return action and account hint."
    if ACCOUNT in changes and shared_account_hint(*changes[ACCOUNT], old, new):
        overrides[ACCOUNT] = {"workbench-name"}
        reasons[ACCOUNT] = "Only the credential hint now uses the shared display name."
    label = re.compile(r"(?<!\w)" + re.escape(old) + r"(?!\w)")
    for path in sorted(NAME_EXAMPLES.intersection(changes)):
        before, after = changes[path]
        if r"\u" in before or r'\"""' in before:
            continue
        updated = JAVA_TOKEN.sub(lambda m: label.sub(new, m[0]) if m[0].startswith('"') else m[0], before)
        if updated != before and updated == after:
            overrides[path] = {"workbench-name"}
            reasons[path] = "Only fixture text follows DISPLAY_NAME. MainStartupWindowTest covers the menu."
    methods = {}
    for suite, method in NAME_METHODS.items():
        path = "src/test/java/" + suite.replace(".", "/") + ".java"
        if path not in paths:
            try:
                source = git(root, "show", head + ":" + path).decode()
            except (subprocess.CalledProcessError, UnicodeDecodeError):
                continue
            changes[path] = source, source
        if path in changes and only_name_method(*changes[path], method, old, new):
            methods[suite] = method
    return overrides, reasons, methods


def plan(root, environ):
    base, head = resolve_scope(root, environ)
    paths = paths_between(root, base, head)
    overrides, method_scopes, methods = java_scopes(root, paths, base, head)
    result = select(paths, root, dependency_changes(root, base, head) if "pom.xml" in paths else None, overrides)
    if method_scopes:
        result["method_scopes"] = method_scopes
    # Never apply a label filter to checks requested by another production change.
    if methods and result["groups"] == ["workbench-name"]:
        result["test_methods"] = methods
    result.update(base=base, head=head, tree=git(root, "rev-parse", head + "^{tree}").decode().strip())
    return result


def clean_env(environ):
    return {key: value for key, value in environ.items()
            if not re.search(r"TOKEN|SECRET|PASSWORD|API_KEY|CREDENTIAL", key, re.I)
            and not key.startswith(("CLOSURE_", "GITHUB_", "OPENAI_", "ANTHROPIC_", "FISH_", "AWS_", "AZURE_", "GOOGLE_"))}


MAVEN_VERSION = ("./mvnw", "-B", "--version")
WRAPPER_429 = re.compile(
    r'(?m)^Exception in thread "main" java\.io\.IOException: Server returned HTTP response code: 429 '
    r'for URL: https://repo\.maven\.apache\.org/maven2/org/apache/maven/apache-maven/'
    r'([0-9.]+)/apache-maven-\1-bin\.zip\r?$')


def prepare_ci_maven(root, environ):
    """Back off only on a rate-limited distribution download. Never retry a Maven goal."""
    for delay in (30, 75, None):
        result = subprocess.run(list(MAVEN_VERSION), cwd=root, env=environ, timeout=60,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, errors="replace")
        output = result.stdout
        print(output, end="", flush=True)
        if result.returncode == 0:
            return
        if (delay is None or result.returncode != 1 or not WRAPPER_429.search(output)
                or "org.apache.maven.wrapper.DefaultDownloader.downloadInternal(" not in output):
            result.check_returncode()
        print(f"AFFECTED_WRAPPER_BACKOFF seconds={delay} reason=distribution-http-429", flush=True)
        time.sleep(delay)


def execute(argv, root, environ):
    print("AFFECTED_CHECK " + json.dumps(argv), flush=True)
    if tuple(argv) == MAVEN_VERSION:
        prepare_ci_maven(root, environ)
        return
    subprocess.run(argv, cwd=root, env=environ, check=True, timeout=600)


def run_phase(scope, phase, root=ROOT, environ=None, run=execute):
    source = os.environ if environ is None else environ
    env = clean_env(source)
    executed = []

    def target(suite):
        method = scope.get("test_methods", {}).get(suite)
        return suite + "#" + method if method else suite

    def call(argv, child_env=None):
        executed.append(argv)
        run(argv, root, env if child_env is None else child_env)
    if phase == "contract":
        call(["git", "diff", "--check", scope["base"], scope["head"]])
        for spec in scope["specs"]:
            call(["python3", "scripts/ai_workflow.py", "validate", "--task", spec])
        if scope["python"]:
            call(["python3", "-m", "unittest", "-v", *scope["python"]])
    if phase == "unit" and scope["build"] and source.get("GITHUB_ACTIONS") == "true":
        call(list(MAVEN_VERSION))
    if phase in {"unit", "delivery"}:
        cleaned = False
        if phase == "unit" and scope["java"]:
            argv = ["./mvnw", "-B", "-Djava.awt.headless=true", "-Dtest=" + ",".join(map(target, scope["java"]))]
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
                        "-Dclosure." + NATIVE[name] + "=true", "-Dclosure.uiSounds.silent=true", "-Dtest=" + target(qualified)]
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
