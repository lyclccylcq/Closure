"""Policy examples: scope selection must never turn a small change into global regression."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_affected as checks


class DesktopComponentScopeTests(unittest.TestCase):
    def test_daily_tools_cover_their_own_windows_and_release_identity(self):
        for path, windows in [
            ("src/main/java/app/ui/chat/WorkResumePane.java", ["MemoryWindowTest"]),
            ("src/main/java/app/ui/chat/DiagnosticsWindow.java", ["WorkbenchSettingsMenuTest"]),
            ("src/main/resources/ui/daily-tools.css", ["MemoryWindowTest", "WorkbenchSettingsMenuTest"]),
        ]:
            scope = checks.select([path])
            self.assertEqual(scope["native"], windows)
            self.assertTrue(scope["build"])
        build = checks.select(["src/main/java/app/service/DesktopBuild.java"])
        self.assertEqual(build["java"], ["app.service.DesktopBuildTest"])
        self.assertIn("desktop-release", build["groups"])
        self.assertIn("scripts.tests.test_installed_desktop", build["python"])
        self.assertTrue(build["build"])

    def test_session_list_and_cells_cover_memory_and_workbench_windows(self):
        for name in ("WorkbenchSessions", "WorkbenchSessionCell"):
            with self.subTest(name=name):
                scope = checks.select([f"src/main/java/app/ui/chat/{name}.java"])
                self.assertEqual(scope["groups"], ["memory-ui", "workbench-surface"])
                self.assertEqual(scope["native"], ["ChatTypographyLayoutTest", "ChatWindowLifecycleTest",
                                                   "MemoryWindowTest", "PetWorkbenchDockTest", "WorkbenchWindowTest"])
                self.assertTrue(scope["build"])
                self.assertEqual(scope["java"], [])

    def test_pointer_exercises_drag_click_dock_and_coach_without_account_tests(self):
        scope = checks.select(["src/main/java/app/ui/PetPointer.java"])
        self.assertEqual(scope["java"], ["app.ui.PetPointerTest"])
        self.assertEqual(scope["native"], ["CoachWindowTest", "MainStartupWindowTest",
                                           "NewModelWindowTest", "PetWorkbenchDockTest"])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])

    def test_chatter_timer_is_offline_and_schedule_checks_include_wake_and_storage(self):
        idle = checks.select(["src/main/java/app/ui/IdleChatter.java"])
        self.assertEqual(idle["java"], ["app.ui.IdleChatterTest"])
        self.assertEqual(idle["native"], [])
        self.assertTrue(idle["build"])
        schedule = checks.select(["src/main/java/app/ui/DesktopSchedule.java"])
        self.assertIn("app.ui.DesktopScheduleTest", schedule["java"])
        self.assertIn("app.reminder.EventReminderRepositoryTest", schedule["java"])
        self.assertEqual(schedule["native"], ["StartupGreetingWindowTest"])
        helper = checks.select(["src/test/java/app/ui/PetScheduleFixture.java"])
        self.assertEqual(helper["native"], schedule["native"])
        self.assertEqual(helper["java"], [])

    def test_greeting_scope_ends_before_the_real_menu(self):
        original = (checks.ROOT / checks.PET).read_text()
        changed = original.replace("finished.complete(message)", "finished.complete(message.strip())")
        self.assertEqual(checks.pet_notification_regions(original, changed), {"greeting-window"})
        mixed = changed.replace("new JPopupMenu()", "new JPopupMenu(\"test\")")
        self.assertNotEqual(mixed, changed)
        self.assertFalse(checks.pet_notification_regions(original, mixed))


class ProjectReviewScopeTests(unittest.TestCase):
    def test_selected_project_files_use_the_dedicated_analysis_and_workbench(self):
        for path in ("src/main/java/app/service/ChatProjectProposal.java",
                     "src/main/java/app/service/ChatProjectAnalysis.java",
                     "src/main/java/app/ui/chat/ProjectReviewPane.java",
                     "src/main/resources/ui/project-review.css"):
            scope = checks.select([path])
            self.assertEqual(["project-review"], scope["groups"])
            self.assertTrue(scope["build"])
            self.assertEqual(["WorkbenchWindowTest"], scope["native"])
            for name in ("Materials", "Patch", "Structure", "Analysis", "Proposal"):
                self.assertIn("app.service.ChatProject" + name + "Test", scope["java"])
            self.assertNotIn("app.service.ChatServiceTest", scope["java"])
            self.assertFalse(scope["startup"])


class DialogueScopeTests(unittest.TestCase):
    def test_dialogue_guidance_observes_the_response_contract_without_project_file_access(self):
        for path in ("src/main/resources/prompts/closure-system-prompt.txt",
                     "src/main/resources/prompts/closure-role-card.zh-CN.txt",
                     "src/main/java/app/service/ChatCadence.java"):
            scope = checks.select([path])
            self.assertEqual(["dialogue"], scope["groups"])
            self.assertTrue(scope["build"])
            self.assertEqual(["ChatWindowLifecycleTest"], scope["native"])
            for name in ("ChatServiceTest", "ChatCadenceTest", "AssistantReplyParserTest",
                         "ConversationHistoryTest", "SpeechTextSanitizerTest"):
                self.assertIn("app.service." + name, scope["java"])
            self.assertFalse(any(".ChatProject" in t or ".ChatSpeechController" in t for t in scope["java"]))
        combined = checks.select(["src/main/java/app/service/ChatCadence.java",
                                  "src/main/java/app/service/ChatService.java"])
        self.assertIn("app.memory.MemoryServiceTest", combined["java"])
        self.assertIn("MemoryWindowTest", combined["native"])


class CoachScopeTests(unittest.TestCase):
    def test_coach_and_browser_have_independent_checks(self):
        for path in ("src/main/java/app/coach/Practice.java", "src/main/java/app/ui/coach/CoachWindow.java"):
            scope = checks.select([path])
            self.assertEqual(["coach"], scope["groups"])
            self.assertIn("app.coach.PracticeTest", scope["java"])
            self.assertEqual(["CoachWindowTest"], scope["native"])
            self.assertTrue(scope["build"])
        for path in ("browser/leetcode/manifest.json", "scripts/leetcode_bridge.py"):
            scope = checks.select([path])
            self.assertEqual(["scripts.tests.test_leetcode_bridge"], scope["python"])
            self.assertFalse(scope["build"])


class PlatformScopeTests(unittest.TestCase):
    def test_native_helper_and_art_have_checks_without_a_private_build_input(self):
        menu = checks.select(["src/main/java/app/ui/ResumeMenuItem.java"])
        self.assertIn("app.ui.ResumeMenuItemTest", menu["java"])
        self.assertIn("app.platform.ResumeAssistantTest", menu["java"])
        self.assertIn("PetWorkbenchDockTest", menu["native"])
        mac = checks.select(["scripts/package_macos.py"])
        self.assertIn("scripts.tests.test_package_macos", mac["python"])
        self.assertEqual(mac["python"], checks.select(["scripts/macos/ResumeHost.swift"])["python"])
        self.assertIn("scripts.tests.test_installed_desktop", mac["python"])
        self.assertIn("app.platform.ResumeAssistantTest", mac["java"])
        art = checks.select(["scripts/macos/BatIcon.java"])
        self.assertIn("scripts.tests.test_package_macos", art["python"])
        self.assertIn("ChatTypographyLayoutTest", art["native"])


    def test_connections_and_shared_response_limits(self):
        for path in ("src/main/java/app/platform/Logos.java", "src/main/java/app/platform/ResumeAssistant.java",
                     "src/main/java/app/ui/chat/PlatformPane.java", "src/main/java/app/ui/chat/ComponentPane.java",
                     "src/main/java/app/ui/chat/WorkbenchComponents.java", "src/main/java/app/ui/chat/ResumeAssistantPane.java"):
            scope = checks.select([path])
            self.assertEqual(["platforms"], scope["groups"])
            self.assertIn("app.platform.PlatformClientTest", scope["java"])
            self.assertIn("app.platform.ResumeAssistantTest", scope["java"])
            self.assertEqual(["PlatformPaneTest"], scope["native"])
            self.assertTrue(scope["build"])
            self.assertFalse(scope["startup"])
        shared = checks.select(["src/main/java/app/util/JsonReader.java"])
        self.assertEqual(["platforms", "reset-feed"], shared["groups"])


class DisplayScopeTests(unittest.TestCase):
    window = 'class Window {\n    public static final String DISPLAY_NAME = "Atlas";\n}\n'
    renamed = window.replace("Atlas", "Orbit")
    menu_test = "src/test/java/app/ui/pet/NewModelWindowTest.java"
    account_test = "src/test/java/app/ui/account/AccountQueriesTest.java"
    memory_test = "src/test/java/app/ui/chat/MemoryWindowTest.java"
    hint = 'return "请打开 Atlas 的“设置／管理”";'
    shared = 'import app.ui.chat.WorkbenchWindow;\nreturn "请打开 " + WorkbenchWindow.DISPLAY_NAME\n    + " 的“设置／管理”";'

    def scope(self, changes):
        def git(root, command, ref):
            if command == "rev-parse":
                return b"tree"
            self.assertEqual(command, "show")
            rev, path = ref.split(":", 1)
            if path not in changes:
                return (root / path).read_bytes()
            source = changes[path][int(rev == "after")]
            if source is None:
                raise subprocess.CalledProcessError(128, ["git", "show"])
            return source.encode()
        with patch.object(checks, "resolve_scope", return_value=("before", "after")), \
             patch.object(checks, "paths_between", return_value=sorted(changes)), \
             patch.object(checks, "git", side_effect=git):
            return checks.plan(checks.ROOT, {})

    def test_calendar_module_only_targets_taps_and_startup_without_masking_other_module_changes(self):
        module = "src/main/java/module-info.java"
        before = "module example {\n    requires java.sql;\n}\n"
        after = before.replace("    requires java.sql;", "    requires lunar;\n    requires java.sql;")
        for changes in [(before, after), (after, before)]:
            scope = self.scope({module: changes})
            self.assertEqual(scope["groups"], ["build", "holiday-touch"])
            self.assertTrue(scope["startup"])
            self.assertEqual(scope["native"], ["MainStartupWindowTest"])
        mixed = self.scope({module: (before, after.replace("java.sql", "org.xerial.sqlitejdbc"))})
        self.assertIn("conversation-memory", mixed["groups"])

    def test_display_name_and_fixture_text_select_three_checks_without_startup(self):
        changes = {checks.WORKBENCH: (self.window, self.renamed),
                   checks.PET: ("/* Atlas */\nshow();", "/* Orbit */\nshow();"),
                   checks.ACCOUNT: (self.hint, self.shared),
                   self.menu_test: ('match("Atlas");', 'match("Orbit");')}
        # Simulate adding assertions to the two targeted methods.
        for test, method in checks.NAME_METHODS.items():
            path = "src/test/java/" + test.replace(".", "/") + ".java"
            source = (checks.ROOT / path).read_text()
            start = "void " + method + "() throws Exception {"
            self.assertIn(start, source)
            changes[path] = source, source.replace(start, start + '\n        check("Orbit");')
        scope = self.scope(changes)
        self.assertEqual(scope["groups"], ["workbench-name"])
        self.assertEqual(scope["java"], ["app.ui.account.AccountQueriesTest"])
        self.assertEqual(scope["native"], ["MainStartupWindowTest", "MemoryWindowTest"])
        self.assertEqual(scope["test_methods"], checks.NAME_METHODS)
        self.assertIn("fixture text", scope["method_scopes"][self.menu_test])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])
        self.assertEqual(scope["python"], [])

        def commands(phase):
            return checks.run_phase(scope, phase, environ={}, run=lambda *args: None)
        report = checks.ET.Element("testsuite", tests="1", skipped="0")
        with patch.object(checks.platform, "system", return_value="Darwin"), \
             patch.object(checks.Path, "home", return_value=checks.ROOT), \
             patch.object(checks.ET, "parse", return_value=checks.ET.ElementTree(report)):
            unit, runtime, delivery = map(commands, ("unit", "runtime", "delivery"))
        self.assertEqual(delivery, [unit[-1], *runtime])
        self.assertEqual(len(runtime), 2)
        self.assertEqual(len(unit), 2)
        targets = [v for cmd in unit + runtime for v in cmd if v.startswith("-Dtest=")]
        self.assertCountEqual(targets, ["-Dtest=app.MainStartupWindowTest"] +
                              ["-Dtest=" + c + "#" + m for c, m in checks.NAME_METHODS.items()])

    def test_github_and_reset_labels_and_bridge_are_isolated_but_unrelated_changes_keep_the_full_owner(self):
        pet = (checks.ROOT / checks.PET).read_text()
        view = (checks.ROOT / checks.VIEW).read_text()
        before = pet.replace("GitHub 与重置", "Tibo 动态").replace("resetWatch.onDigest(", "resetWatch.onNotice(")
        original = view.replace("账户、会话、GitHub 与重置", "账户、会话与 Tibo 动态").replace("GitHub 与重置", "Tibo 动态")
        scope = self.scope({checks.PET: (before, pet), checks.VIEW: (original, view)})
        self.assertEqual(scope["native"], ["ResetWatchWindowTest", "WorkbenchSettingsMenuTest"])
        self.assertFalse(scope["startup"])
        with_diagnostics = self.scope({checks.VIEW: (original.replace("、版本与语音诊断", ""), view)})
        self.assertIn("WorkbenchWindowTest", with_diagnostics["native"])
        self.assertIn("MemoryWindowTest", with_diagnostics["native"])
        mixed = self.scope({checks.PET: (before, pet + "other();"), checks.VIEW: (original, view + "other();")})
        self.assertTrue(mixed["startup"])
        self.assertIn("WorkbenchWindowTest", mixed["native"])

    def test_github_brief_uses_parser_policy_and_ordered_native_windows(self):
        for path in ["githubbrief/GitHubBrief.java", "githubbrief/GitHubFeed.java", "ui/resetwatch/GitHubPane.java"]:
            scope = checks.select(["src/main/java/app/" + path])
            self.assertEqual(scope["native"], ["ResetWatchWindowTest", "StartupGreetingWindowTest"])
            self.assertEqual(scope["java"], ["app.githubbrief.GitHubBriefTest", "app.githubbrief.GitHubFeedTest"])
            self.assertTrue(scope["build"])
            self.assertFalse(scope["startup"])

    def test_comment_proof_keeps_literals_and_rejects_ambiguous_java(self):
        only = self.scope({checks.PET: ('log("https://a"); // old', 'log("https://a"); // new')})
        self.assertEqual(only["groups"], [])
        self.assertFalse(only["build"] or only["startup"] or only["native"] or only["java"])
        self.assertIn("comments", only["method_scopes"][checks.PET])
        for source in ['log("https://old");', 'log("/*old*/");', 'log("\\"//old");',
                       'String s = """\n//old\n""";', r'//\u000a old();', '/* note */ old();']:
            with self.subTest(source=source):
                self.assertFalse(checks.comments_only(source, source.replace("old", "new")))
        with self.assertRaises(checks.ScopeError):
            self.scope({"src/main/java/app/unknown/Unknown.java": ("// a", "// b")})

    def test_changed_tests_run_directly_and_owners_still_contribute(self):
        scope = checks.select([self.menu_test, self.account_test, "src/test/java/app/MainStartupWindowTest.java"])
        self.assertEqual(scope["native"], ["MainStartupWindowTest", "NewModelWindowTest"])
        self.assertEqual(scope["java"], ["app.ui.account.AccountQueriesTest"])
        self.assertFalse(scope["startup"])
        self.assertTrue(scope["build"])
        mixed = checks.select([self.menu_test, "src/main/java/app/character/CharacterController.java"])
        self.assertIn("app.character.CharacterControllerTest", mixed["java"])
        self.assertTrue(mixed["startup"])

    def test_unproven_and_mixed_edits_keep_their_owners(self):
        for before, after in [(None, self.renamed), (self.window, None),
                              (self.window, self.renamed + 'run();'), (self.window * 2, self.renamed * 2)]:
            scope = self.scope({checks.WORKBENCH: (before, after)})
            self.assertIn("workbench-surface", scope["groups"])
            self.assertNotIn("test_methods", scope)
        mixed = self.scope({checks.WORKBENCH: (self.window, self.renamed),
                            checks.ACCOUNT: (self.hint, self.shared + '\nquery();'),
                            checks.PET: ("show(); // Atlas", "hide(); // Orbit")})
        self.assertIn("account-query", mixed["groups"])
        self.assertTrue(mixed["startup"])
        self.assertIn("app.billing.BalanceReportTest", mixed["java"])
        self.assertNotIn("test_methods", mixed)

    def test_rename_does_not_hide_test_logic_or_changes_in_another_method(self):
        source = (checks.ROOT / self.memory_test).read_text()
        mixed = self.scope({checks.WORKBENCH: (self.window, self.renamed),
                            self.menu_test: ('match("Atlas");', 'click("Orbit");'),
                            self.memory_test: (source, source.replace("ordinaryMessage", "anotherMessage"))})
        self.assertIn("NewModelWindowTest", mixed["native"])
        self.assertNotIn("app.ui.chat.MemoryWindowTest", mixed["test_methods"])
        self.assertIn("app.ui.account.AccountQueriesTest", mixed["test_methods"])
        self.assertNotIn("model", mixed["groups"])


class MavenPreparationTests(unittest.TestCase):
    def setUp(self):
        capture = patch.object(checks, "print", create=True)
        capture.start()
        self.addCleanup(capture.stop)

    rate_limit = ('Exception in thread "main" java.io.IOException: Server returned HTTP response code: 429 '
                  'for URL: https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.8.5/'
                  'apache-maven-3.8.5-bin.zip\n'
                  '\tat org.apache.maven.wrapper.DefaultDownloader.downloadInternal(DefaultDownloader.java:106)\n')

    @staticmethod
    def outcome(code, stdout):
        return subprocess.CompletedProcess(list(checks.MAVEN_VERSION), code, stdout=stdout)

    def test_only_ci_prepares_a_required_java_build_and_preserves_explicit_test_selection(self):
        scope = checks.select(["src/main/java/app/service/SpeechService.java"])
        commands = []
        def capture(argv, _root, child):
            commands.append(argv)
            self.assertNotIn("GITHUB_ACTIONS", child)
            self.assertNotIn("GITHUB_TOKEN", child)
        checks.run_phase(scope, "unit", environ={}, run=capture)
        local = commands.copy()
        self.assertFalse(any("--version" in row for row in local))
        commands.clear()
        ci = {"GITHUB_ACTIONS": "true", "GITHUB_TOKEN": "synthetic"}
        checks.run_phase(scope, "unit", environ=ci, run=capture)
        self.assertEqual([["./mvnw", "-B", "--version"]] + local, commands)
        self.assertTrue(any(any(arg.startswith("-Dtest=") for arg in row) for row in commands))
        commands.clear()
        checks.run_phase(checks.select(["README.md"]), "unit", environ=ci, run=capture)
        self.assertFalse(commands)

    def test_distribution_rate_limit_has_two_bounded_retries_then_fails_closed(self):
        with patch.object(checks.time, "sleep") as sleep, patch.object(subprocess, "run") as run:
            run.side_effect = [self.outcome(1, self.rate_limit), self.outcome(0, "Maven version\n")]
            checks.execute(list(checks.MAVEN_VERSION), checks.ROOT, {})
            self.assertEqual(2, run.call_count)
            sleep.assert_called_once_with(30)
            self.assertTrue(all(x.args[0] == ["./mvnw", "-B", "--version"] for x in run.call_args_list))
            sleep.reset_mock()
            run.reset_mock()
            run.side_effect = [self.outcome(1, self.rate_limit)] * 3
            with self.assertRaises(subprocess.CalledProcessError):
                checks.execute(list(checks.MAVEN_VERSION), checks.ROOT, {})
            self.assertEqual(3, run.call_count)
            self.assertEqual([30, 75], [x.args[0] for x in sleep.call_args_list])

    def test_other_failures_and_real_test_or_build_goals_are_never_retried(self):
        with patch.object(checks.time, "sleep") as sleep, patch.object(subprocess, "run") as run:
            for message in (self.rate_limit.replace("429", "403"),
                            self.rate_limit.replace("apache.org", "example.invalid"),
                            self.rate_limit.replace("3.8.5-bin.zip", "plugin.jar"),
                            self.rate_limit.splitlines()[0], "Build failure"):
                run.reset_mock()
                run.return_value = self.outcome(1, message)
                with self.assertRaises(subprocess.CalledProcessError):
                    checks.execute(list(checks.MAVEN_VERSION), checks.ROOT, {})
                self.assertEqual(1, run.call_count)
            for goal in ("test", "package"):
                run.reset_mock()
                run.side_effect = subprocess.CalledProcessError(1, goal, output=self.rate_limit)
                with self.assertRaises(subprocess.CalledProcessError):
                    checks.execute(["./mvnw", "-B", goal], checks.ROOT, {})
                self.assertEqual(1, run.call_count)
            sleep.assert_not_called()


class SelectionTests(unittest.TestCase):
    def test_qwen_runtime_selects_the_offline_generation_and_framing_checks(self):
        scope = checks.select(["deploy/tts/qwen_runtime.py"])
        self.assertEqual(["qwen-consistency"], scope["groups"])
        self.assertEqual(["scripts.tests.test_qwen_voice_consistency"], scope["python"])
        self.assertEqual([], scope["java"])
        self.assertEqual([], scope["native"])
        self.assertFalse(scope["build"])

    def test_release_and_deferred_services_have_explicit_scopes(self):
        release = checks.select(["scripts/install_desktop.py", "scripts/launch_installed.py"])
        self.assertIn("scripts.tests.test_installed_desktop", release["python"])
        with patch.object(checks.platform, "system", return_value="Linux"):
            commands = checks.run_phase(release, "runtime", run=lambda *args: None)
        self.assertTrue(any("scripts/install_desktop.py" in argv and "--install-root" in argv for argv in commands))
        startup = checks.select(["src/main/java/app/ui/PetStartup.java"])
        self.assertEqual(startup["java"], ["app.ui.PetStartupTest"])
        self.assertEqual(startup["native"], ["MainStartupWindowTest", "ResetWatchWindowTest", "StartupGreetingWindowTest"])

    def test_reset_monitor_has_an_explicit_scope_and_fixture_only_retries_stay_local(self):
        scope = checks.select(["src/main/java/app/resetwatch/ResetWatch.java", "src/main/java/app/resetwatch/ResetFeed.java"])
        self.assertEqual(scope["java"], ["app.resetwatch.ResetAnnouncementsTest", "app.resetwatch.ResetFeedTest", "app.resetwatch.ResetMessagesTest", "app.resetwatch.ResetPostTimeTest", "app.resetwatch.ResetWatchManualReportTest", "app.resetwatch.ResetWatchPolicyTest", "app.resetwatch.ResetWatchTest", "app.resetwatch.TiboDigestTest"])
        self.assertEqual(scope["native"], ["ResetWatchWindowTest"])
        self.assertFalse(scope["startup"])
        self.assertFalse(any(".billing." in name or ".voice." in name for name in scope["java"]))
        ui = checks.select(["src/test/java/app/ui/chat/ResetWatchWindowTest.java"])
        self.assertEqual(ui["native"], ["ResetWatchWindowTest"])
        self.assertEqual(ui["java"], [])
        self.assertTrue(ui["build"])
        fixture = checks.select(["src/test/java/app/resetwatch/ResetWatchManualReportTest.java"])
        self.assertEqual(fixture["java"], ["app.resetwatch.ResetWatchManualReportTest"])
        self.assertEqual(fixture["native"], [])
        self.assertTrue(fixture["build"])

    def test_reset_bridge_proof_rejects_mixed_or_unknown_owner_edits(self):
        original = (checks.ROOT / "src/main/java/app/ui/PetWindow.java").read_text()
        changed = original.replace("showResetWatchMessage(report.text())", "showResetWatchMessage(report.text().strip())")
        self.assertNotEqual(original, changed)
        self.assertTrue(checks.reset_bridge_only_edit(original, changed))
        self.assertFalse(checks.reset_bridge_only_edit(original, changed.replace("private void initWorkBreakReminder", "private void changedWorkReminder")))
        self.assertFalse(checks.reset_bridge_only_edit(original, original))
        self.assertFalse(checks.reset_bridge_only_edit("missing boundary", changed))
        unknown = changed.replace("    private void openResetWatchSettings() {", "    private String unrelatedField;\n    private void openResetWatchSettings() {")
        self.assertFalse(checks.reset_bridge_only_edit(original, unknown))

    def test_exact_plan_explains_reset_bridge_scope_and_keeps_broad_fallback(self):
        pet = "src/main/java/app/ui/PetWindow.java"
        original = (checks.ROOT / pet).read_text()
        changed = original.replace("showResetWatchMessage(report.text())", "showResetWatchMessage(report.text().strip())")
        candidate = [changed]
        def fake_git(root, *args):
            if args[0] == "show": return (original if args[1].startswith("before:") else candidate[0]).encode()
            return b"1234567890"
        with patch.object(checks, "resolve_scope", return_value=("before", "after")), patch.object(checks, "paths_between", return_value=[pet]), patch.object(checks, "git", side_effect=fake_git):
            scope = checks.plan(checks.ROOT, {})
            self.assertEqual(scope["native"], ["ResetWatchWindowTest"])
            self.assertFalse(scope["startup"])
            self.assertIn("surrounding source is identical", scope["method_scopes"][pet])
            candidate[0] = changed.replace("private void initWorkBreakReminder", "private void changedWorkReminder")
            scope = checks.plan(checks.ROOT, {})
            self.assertTrue(scope["startup"])
            self.assertIn("MainStartupWindowTest", scope["native"])
            self.assertIn("PetWorkbenchDockTest", scope["native"])
            self.assertNotIn("method_scopes", scope)

    def test_greeting_and_reset_regions_select_only_their_two_windows(self):
        pet = "src/main/java/app/ui/PetWindow.java"
        original = (checks.ROOT / pet).read_text()
        greeting = original.replace('finished.complete(message)', 'finished.complete(message.strip())')
        both = greeting.replace('showResetWatchMessage(report.text())', 'showResetWatchMessage(report.text().strip())')
        self.assertEqual(checks.pet_notification_regions(original, greeting), {"greeting-window"})
        self.assertEqual(checks.pet_notification_regions(original, both), {"greeting-window", "reset-watch-window"})
        self.assertFalse(checks.pet_notification_regions(original, both.replace("private void initWorkBreakReminder", "private void otherReminder")))
        scope = checks.select([pet], path_groups={pet: checks.pet_notification_regions(original, both)})
        self.assertEqual(scope["native"], ["ResetWatchWindowTest", "StartupGreetingWindowTest"])
        self.assertFalse(scope["startup"])
        self.assertEqual(scope["java"], [])
        self.assertEqual(checks.select(["src/test/java/app/ui/chat/StartupGreetingWindowTest.java"])["native"], ["StartupGreetingWindowTest"])

    def test_startup_lazy_course_and_feed_changes_do_not_select_unrelated_windows(self):
        scope = checks.select(["scripts/launch_desktop.py", "src/main/java/app/Main.java",
            "src/main/java/app/resetwatch/ResetFeed.java", "src/main/java/app/reminder/AiCourseScheduleImportConverter.java"])
        self.assertEqual(scope["java"], ["app.reminder.AiCourseScheduleImportConverterTest", "app.resetwatch.ResetFeedTest"])
        self.assertEqual(scope["native"], ["MainStartupWindowTest"])
        self.assertEqual(scope["python"], ["scripts.tests.test_launch_desktop", "scripts.tests.test_startup"])
        self.assertTrue(scope["build"]); self.assertTrue(scope["startup"])
        isolated = checks.select(["src/main/java/app/reminder/AiCourseScheduleImportConverter.java"])
        self.assertEqual(isolated["native"], []); self.assertFalse(isolated["startup"])
        self.assertTrue(isolated["build"])

    def test_bundled_assets_select_only_owned_art_and_fixed_speech_paths(self):
        art = checks.select(["src/main/resources/bundled/art/index.properties", "src/main/java/app/assets/BundledAssets.java", "src/main/java/app/character/animation/sprite/SpriteModel.java", "src/main/java/app/ui/chat/WorkbenchAssets.java"])
        self.assertEqual(art["java"], ["app.assets.BundledAssetsTest", "app.character.animation.sprite.SpriteModelTest", "app.ui.chat.WorkbenchAssetsTest"])
        self.assertEqual(art["native"], ["BundledResourcesWindowTest"])
        self.assertTrue(art["build"]); self.assertFalse(art["startup"])
        voice = checks.select(["src/main/resources/bundled/voice/index.properties", "src/main/java/app/voice/FishAudioClient.java", "src/main/java/app/service/ChatSpeechController.java", "src/test/java/app/voice/FishAudioClientTest.java", "src/test/java/app/voice/FishAudioConfigTest.java", "src/test/java/app/service/ChatSpeechControllerTest.java"])
        self.assertIn("app.voice.FishAudioClientTest", voice["java"])
        self.assertIn("app.voice.FishAudioConfigTest", voice["java"])
        self.assertIn("app.service.ChatSpeechControllerTest", voice["java"])
        self.assertFalse(any("GptSovits" in name or "Qwen" in name for name in voice["java"]))
        self.assertEqual(voice["native"], []); self.assertTrue(voice["build"])

    def test_fish_preview_uses_the_offline_script_and_voice_checks(self):
        for path in ("config/fish-voice.example.properties", "deploy/tts/start-fish-preview.sh",
                     "deploy/tts/FishVoiceSmoke.java"):
            scope = checks.select([path])
            self.assertEqual(["bundled-voice"], scope["groups"])
            self.assertEqual(["scripts.tests.test_fish_preview"], scope["python"])
            self.assertIn("app.voice.FishAudioConfigTest", scope["java"])
            self.assertIn("app.voice.FishAudioClientTest", scope["java"])
            self.assertEqual([], scope["native"])
            self.assertFalse(scope["startup"])

    def test_settings_popup_has_a_dedicated_native_scope_without_backends(self):
        scope = checks.select(["src/main/java/app/ui/chat/WorkbenchSettingsMenu.java",
                               "src/main/resources/ui/settings-menu.css",
                               "src/test/java/app/ui/chat/WorkbenchSettingsMenuTest.java"])
        self.assertEqual(scope["groups"], ["settings-menu"])
        self.assertEqual(scope["native"], ["WorkbenchSettingsMenuTest"])
        self.assertEqual(scope["java"], [])
        self.assertEqual(scope["python"], [])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])

    def test_memory_native_fixture_retry_only_selects_its_window(self):
        scope=checks.select(["src/test/java/app/ui/chat/MemoryWindowTest.java"])
        self.assertEqual(scope["native"],["MemoryWindowTest"])
        self.assertEqual(scope["java"],[])

    def test_memory_fixture_retries_do_not_repeat_unchanged_production_suites(self):
        scope=checks.select(["src/test/java/app/memory/MemoryServiceTest.java","src/test/java/app/memory/ConversationStoreTest.java"])
        self.assertEqual(scope["java"],["app.memory.ConversationStoreTest","app.memory.MemoryServiceTest"])
        self.assertEqual(scope["native"],[])
        self.assertTrue(scope["build"])

    def test_sqlite_memory_and_module_changes_have_explicit_related_scope(self):
        scope=checks.select(["pom.xml","src/main/java/module-info.java","src/main/java/app/memory/ConversationStore.java"],dependency_delta={"sqlite-jdbc"})
        self.assertIn("app.service.ChatServiceTest",scope["java"])
        self.assertIn("MemoryWindowTest",scope["native"])
        self.assertTrue(scope["startup"])
        self.assertFalse(any(".voice." in name or ".weather." in name or ".billing." in name for name in scope["java"]))

    def test_memory_page_and_session_layout_do_not_select_asset_or_keychain_suites(self):
        scope=checks.select(["src/main/java/app/ui/chat/MemoryWindow.java","src/main/java/app/ui/chat/WorkbenchView.java"])
        self.assertIn("MemoryWindowTest",scope["native"])
        self.assertEqual(scope["java"],[])
        self.assertNotIn("MacOsKeychainNativeTest",scope["native"])

    def test_git_summary_maps_to_its_real_git_contract_and_ui_without_backends(self):
        scope=checks.select(["src/main/java/app/ui/chat/ProjectChanges.java","src/main/java/app/ui/chat/WorkbenchProjectPane.java"])
        self.assertEqual(scope["java"],["app.ui.chat.ProjectChangesTest"])
        self.assertIn("WorkbenchWindowTest",scope["native"])
        self.assertNotIn("AccountMenuWindowTest",scope["native"])
        self.assertNotIn("StartupGreetingWindowTest",scope["native"])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])

    def test_a_window_fixture_only_edit_checks_only_that_window(self):
        scope=checks.select(["src/test/java/app/ui/chat/WorkbenchWindowTest.java"])
        self.assertEqual(scope["java"],[])
        self.assertEqual(scope["native"],["WorkbenchWindowTest"])
        self.assertTrue(scope["build"])

    def test_restart_mask_probe_does_not_pull_in_billing_unit_suites(self):
        scope=checks.select(["src/test/java/app/ui/chat/PersistentAdminRestartProbe.java"])
        self.assertEqual(scope["java"],[])
        self.assertEqual(scope["native"],["PersistentAdminRestartWindowTest"])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])

    def test_workbench_styles_keep_ui_coverage_without_asset_or_backend_units(self):
        scope=checks.select(["src/main/resources/ui/workbench.css","src/test/java/app/ui/chat/ChatTypographyLayoutTest.java"])
        self.assertEqual(scope["java"],[])
        self.assertEqual(scope["python"],[])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])
        self.assertIn("WorkbenchArtWindowTest",scope["native"])
        self.assertIn("WorkbenchWindowTest",scope["native"])
        self.assertIn("PetWorkbenchDockTest",scope["native"])
        self.assertIn("ChatTypographyLayoutTest",scope["native"])
        self.assertNotIn("MacOsKeychainNativeTest",scope["native"])
        self.assertNotIn("AccountMenuWindowTest",scope["native"])
        self.assertNotIn("StartupGreetingWindowTest",scope["native"])

    def test_saved_admin_state_checks_cover_storage_and_restart_without_all_billing(self):
        scope=checks.select(["src/main/java/app/billing/RuntimeBalanceService.java"])
        self.assertEqual(scope["groups"],["admin-state"])
        self.assertIn("app.billing.PersistentAdminServiceTest",scope["java"])
        self.assertIn("PersistentAdminRestartWindowTest",scope["native"])
        self.assertNotIn("app.billing.ApiBalanceClientTest",scope["java"])
        self.assertNotIn("NewModelWindowTest",scope["native"])

    def test_settings_presentation_only_selects_its_ui_and_owned_query_contracts(self):
        scope=checks.select(["src/main/java/app/ui/account/AccountManagerWindow.java","src/main/java/app/ui/account/BalanceSyncWindow.java","src/test/java/app/ui/account/AccountManagerWindowTest.java"])
        self.assertEqual(scope["groups"],["account-settings"])
        self.assertEqual(scope["java"],["app.ui.account.AccountQueriesTest"])
        self.assertIn("AccountManagerWindowTest",scope["native"])
        self.assertIn("AccountFundsWindowTest",scope["native"])
        self.assertNotIn("PersistentAdminRestartWindowTest",scope["native"])
        self.assertNotIn("MacOsKeychainNativeTest",scope["native"])

    def test_shared_user_bubble_style_maps_to_chat_layout_without_account_backends(self):
        scope=checks.select(["src/main/java/app/ui/chat/MessageBubble.java","src/main/resources/ui/message-bubbles.css"])
        self.assertEqual(scope["groups"],["chat-ui"])
        self.assertEqual(scope["native"],["ChatTypographyLayoutTest","ChatWindowLifecycleTest"])
        self.assertEqual(scope["java"],[])
        self.assertTrue(scope["build"])

    def test_workbench_art_and_query_changes_do_not_repeat_keychain_or_provider_suites(self):
        scope = checks.select(["src/main/java/app/ui/chat/WorkbenchTheme.java", "src/main/java/app/ui/account/AccountQueries.java",
                               "scripts/import_workbench_assets.py"])
        self.assertIn("WorkbenchArtWindowTest",scope["native"])
        self.assertIn("app.ui.account.AccountQueriesTest",scope["java"])
        self.assertIn("scripts.tests.test_workbench_assets",scope["python"])
        self.assertNotIn("PersistentAdminRestartWindowTest",scope["native"])
        self.assertNotIn("AccountManagerWindowTest",scope["native"])
        self.assertFalse(any(".voice." in t or ".weather." in t or "animation.sprite" in t for t in scope["java"]))

    def test_account_menus_use_account_and_window_checks_without_animation_decoding_or_voice_providers(self):
        scope = checks.select(["src/main/java/app/ui/PetWindow.java", "src/main/java/app/ui/account/AccountManagerWindow.java",
                               "src/main/java/app/billing/BalanceReport.java"])
        self.assertIn("AccountMenuWindowTest", scope["native"])
        self.assertIn("AccountManagerWindowTest", scope["native"])
        self.assertNotIn("PersistentAdminRestartWindowTest", scope["native"])
        self.assertIn("app.billing.BalanceReportTest", scope["java"])
        self.assertFalse(any("animation.sprite" in name or ".voice." in name or ".weather." in name for name in scope["java"]))
        self.assertNotIn("StartupGreetingWindowTest", scope["native"])
        self.assertNotIn("MacOsKeychainNativeTest", scope["native"])

    def test_holiday_lines_cover_real_clicks_mute_and_ordinary_recordings(self):
        scope = checks.select(["src/main/java/app/ui/HolidayGreetings.java"])
        self.assertTrue(scope["build"])
        self.assertEqual(scope["native"], ["MainStartupWindowTest"])
        self.assertCountEqual(scope["java"], ["app.ui.HolidayGreetingsTest", "app.service.ChatSpeechControllerTest",
                                             "app.voice.BundledFixedPhrasesTest"])
        self.assertIn("app.ui.HolidayGreetingsTest", checks.select(["src/main/java/app/ui/PetWindow.java"])["java"])
        calendar = checks.select(["pom.xml", "src/main/resources/META-INF/licenses/lunar-java.txt"],
                                 dependency_delta={"lunar"})
        self.assertTrue(calendar["startup"])
        self.assertEqual(calendar["java"], scope["java"])
        self.assertEqual(calendar["native"], scope["native"])

    def test_desktop_bubble_changes_only_select_its_native_layout_check(self):
        scope = checks.select(["src/main/java/app/ui/quick/PetSpeechBubbleWindow.java",
                               "src/test/java/app/ui/quick/PetSpeechBubbleWindowTest.java"])
        self.assertEqual(scope["groups"], ["speech-bubble"])
        self.assertEqual(scope["native"], ["PetSpeechBubbleWindowTest"])
        self.assertEqual(scope["java"], [])
        self.assertEqual(scope["python"], [])
        self.assertTrue(scope["build"])
        self.assertFalse(scope["startup"])

    def test_billing_changes_exclude_model_weather_and_font_windows(self):
        scope = checks.select(["src/main/java/app/billing/MacOsAdminKeyStore.java",
                               "src/main/java/app/ui/account/AccountManagerWindow.java"])
        self.assertEqual(scope["groups"], ["account-settings", "billing"])
        self.assertIn("app.billing.MacOsAdminKeyStoreTest", scope["java"])
        self.assertIn("PersistentAdminRestartWindowTest", scope["native"])
        self.assertNotIn("NewModelWindowTest", scope["native"])
        self.assertNotIn("ChatTypographyLayoutTest", scope["native"])
        self.assertNotIn("StartupGreetingWindowTest", scope["native"])
        self.assertFalse(scope["startup"])
        self.assertEqual(scope["python"], [])

    def test_model_cleanup_keeps_only_model_and_startup_integration(self):
        scope = checks.select(["src/main/java/app/character/animation/spine/SpineModel.java", "pom.xml"],
                              dependency_delta={"spine-libgdx", "gdx"})
        self.assertIn("app.character.animation.sprite.SpriteModelTest", scope["java"])
        self.assertEqual(scope["native"], ["MainStartupWindowTest", "NewModelWindowTest", "PetWorkbenchDockTest"])
        self.assertTrue(scope["startup"])
        self.assertFalse(any(".billing." in name or ".weather." in name for name in scope["java"]))
        self.assertFalse(any("Spine" in name for name in scope["java"]))

    def test_docs_and_comments_in_resource_readmes_do_not_start_app(self):
        scope = checks.select(["README.md", "AGENTS.md", "docs/ai/test-scope.md",
                               "src/main/resources/animations/README.md"])
        self.assertEqual(scope["java"], [])
        self.assertEqual(scope["python"], [])
        self.assertEqual(scope["native"], [])
        self.assertFalse(scope["build"])

    def test_workflow_changes_select_only_relevant_python_modules(self):
        scope = checks.select(["scripts/check_affected.py", "scripts/ai_dispatch.py",
                               ".github/workflows/ai-workflow.yml", "scripts/ai_dispatch_config.json"])
        self.assertEqual(scope["python"], ["scripts.tests.test_ai_dispatch", "scripts.tests.test_ai_workflow",
                                         "scripts.tests.test_check_affected"])
        self.assertEqual(scope["java"], [])
        self.assertEqual(scope["native"], [])
        self.assertFalse(scope["build"])

    def test_new_runtime_paths_and_dependencies_require_mapping_instead_of_full_fallback(self):
        with self.assertRaises(checks.ScopeError):
            checks.select(["src/main/java/app/newfeature/NewFeature.java"])
        with self.assertRaises(checks.ScopeError):
            checks.select(["pom.xml"], dependency_delta={"unmapped-library"})

    def test_specific_test_edit_is_itself_in_scope(self):
        scope = checks.select(["src/test/java/app/billing/BalanceReportTest.java"])
        self.assertIn("app.billing.BalanceReportTest", scope["java"])
        scope = checks.select(["scripts/tests/test_qwen_adapter.py"])
        self.assertEqual(scope["python"], ["scripts.tests.test_qwen_adapter"])
        self.assertEqual(scope["java"], [])

    def test_java_command_has_explicit_test_names_and_no_directory_discovery(self):
        scope = checks.select(["src/main/java/app/billing/BalanceReport.java"])
        commands = []
        checks.run_phase(scope, "unit", run=lambda argv, root, env: commands.append(argv))
        self.assertTrue(any(any(value.startswith("-Dtest=app.billing.") for value in argv) for argv in commands))
        self.assertTrue(all("discover" not in argv for argv in commands))
        self.assertTrue(all("test" not in argv or any(v.startswith("-Dtest=") for v in argv) for argv in commands))

    def test_delivery_reuses_unit_evidence_and_only_builds_and_runs_affected_runtime(self):
        scope = checks.select(["src/main/java/app/billing/BalanceReport.java"])
        commands = []
        with patch.object(checks.platform, "system", return_value="Linux"):
            checks.run_phase(scope, "delivery", run=lambda argv, root, env: commands.append(argv))
        self.assertEqual(commands, [["./mvnw", "-B", "-DskipTests", "package"]])
        self.assertEqual(checks.run_phase(checks.select(["README.md"]), "delivery", run=lambda *a: self.fail()), [])

    def test_check_children_have_no_user_credentials_or_uncontrolled_scope_flags(self):
        env = checks.clean_env({"CLOSURE_OPENAI_ADMIN_KEY": "synthetic", "OPENAI_API_KEY": "synthetic",
                                "CLOSURE_TEST_BASE": "synthetic", "GITHUB_TOKEN": "synthetic", "JAVA_HOME": "/jdk"})
        self.assertEqual(env, {"JAVA_HOME": "/jdk"})

    def test_ci_and_trusted_defaults_never_schedule_full_test_suites(self):
        workflow = (checks.ROOT / ".github/workflows/ai-workflow.yml").read_text()
        self.assertNotIn("unittest discover", workflow)
        self.assertNotIn("run: ./mvnw", workflow)
        self.assertEqual(workflow.count("ref: ${{ github.event.pull_request.head.sha || github.sha }}"), 2)
        self.assertIn("fetch-depth: 0", workflow)
        config = json.loads((checks.ROOT / "scripts/ai_dispatch_config.json").read_bytes())
        self.assertEqual(config["completion_policy"]["delivery_checks"], ["python3 scripts/check_affected.py delivery"])
        self.assertFalse(any("discover" in key or key.startswith("./mvnw") for key in config["allowed_checks"]))

    def test_git_scope_tracks_both_ends_of_rename_and_detects_dependency_version_change(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=root).decode().strip()
            git("init", "-q"); git("config", "user.name", "Scope Fixture"); git("config", "user.email", "scope@example.invalid")
            pom = '<project xmlns="http://maven.apache.org/POM/4.0.0"><properties><javafx.version>{}</javafx.version></properties><dependencies><dependency><artifactId>javafx-controls</artifactId><version>${{javafx.version}}</version></dependency></dependencies></project>'
            (root / "pom.xml").write_text(pom.format("21"))
            (root / "old.java").write_text("fixture")
            git("add", "."); git("commit", "-qm", "base"); base = git("rev-parse", "HEAD")
            (root / "old.java").rename(root / "new.java"); (root / "pom.xml").write_text(pom.format("22"))
            git("add", "-A"); git("commit", "-qm", "changed"); head = git("rev-parse", "HEAD")
            self.assertEqual(checks.paths_between(root, base, head), ["new.java", "old.java", "pom.xml"])
            self.assertEqual(checks.dependency_changes(root, base, head), {"javafx-controls"})
            self.assertEqual(checks.resolve_scope(root, {"CLOSURE_TEST_BASE": base, "CLOSURE_TEST_HEAD": head}), (base, head))
            with self.assertRaises(checks.ScopeError):
                checks.resolve_scope(root, {"CLOSURE_TEST_BASE": base, "CLOSURE_TEST_HEAD": base})
            event = root / "event.json"; event.write_text(json.dumps({"pull_request": {"base": {"sha": base}, "head": {"sha": base}}}))
            with self.assertRaises(checks.ScopeError):
                checks.resolve_scope(root, {"GITHUB_EVENT_PATH": str(event)})

    def test_unsafe_revision_is_never_interpreted_as_shell(self):
        with self.assertRaises(checks.ScopeError):
            checks.commit(checks.ROOT, "$(touch /tmp/should-not-exist)")


if __name__ == "__main__":
    unittest.main()
