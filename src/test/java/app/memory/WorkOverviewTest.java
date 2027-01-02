package app.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WorkOverviewTest {
    @TempDir Path temp;

    private ConversationStore open(int days) {
        Clock day = Clock.fixed(Instant.parse("2026-12-24T13:00:00Z"), ZoneOffset.UTC);
        return new ConversationStore(temp, Clock.offset(day, Duration.ofDays(days)));
    }

    private static void say(ConversationStore store, String session, String message) {
        String id = UUID.randomUUID().toString();
        store.begin(session, id, message);
        var reply = store.finish(id, "{}", "助手建议换框架", "", "NEUTRAL", store.version(), true, List.of());
        store.learn(reply, "");
    }

    @Test void resumesAcrossAWeekWithoutMixingProjectsOrAskingForAHandoff() {
        String project = "/a/Closure";
        String original = "配色统一用深紫色，启动速度还需要优化，登录按钮还需要检查";
        try (var store = open(0)) {
            store.ensure("one", "旧会话", project);
            store.ensure("other", "同名项目", "/b/Closure");
            say(store, "one", original);
            say(store, "one", "我喜欢苹果");
            say(store, "other", "启动速度还需要优化");
            say(store, "daily", "壁纸还需要调整");
            store.draft("one", "原来的草稿");
        }
        try (var store = open(3)) {
            store.ensure("two", "新会话", project);
            say(store, "two", "我把启动速度的问题解决了");
            say(store, "two", "正在测试安装程序");
            say(store, "two", "那个问题好了");
        }
        try (var store = open(7)) {
            var viewer = store.create(project);
            var items = store.workItems(viewer.id());
            assertEquals(List.of("待办","进展","项目约定","完成"),
                    items.stream().map(ConversationStore.WorkItem::category).toList(), items.toString());
            assertEquals("登录按钮还需要检查", items.getFirst().memory().value());
            assertEquals("我把启动速度的问题解决了", items.getLast().memory().value());
            var source = store.workSource(viewer.id(), items.getFirst());
            assertEquals(original, source.words());
            assertEquals("原来的草稿", source.session().draft());
            assertNull(store.workSource("other", items.getFirst()));
            assertEquals("待办", store.workItems("other").getFirst().category());
            assertEquals("壁纸还需要调整", store.workItems("daily").getFirst().memory().value());
            assertEquals(store.workItems("daily"), store.workItems(store.create("").id()));
            assertTrue(store.workItems("not-a-session").isEmpty());
            assertTrue(store.transcript(viewer.id(), false).isEmpty());
            assertTrue(store.handoffs("one").history().isEmpty());
        }
        try (var store = open(17)) {
            var items = store.workItems("one");
            assertEquals(List.of("项目约定"), items.stream().map(ConversationStore.WorkItem::category).toList());
        }
    }

    @Test void rejectsStaleActionsAndSeparatesCorrectionsFromTheirOriginalStatus() {
        try (var store = open(0)) {
            say(store, "daily", "启动速度还需要优化");
            var before = store.workItems("daily").getFirst();
            assertThrows(IllegalArgumentException.class, () -> store.editMemory(before.memory(), "修改", "个人"));
            assertThrows(IllegalArgumentException.class, () -> store.editMemory(before.memory(), "", "完成"));
            assertEquals(before, store.workItems("daily").getFirst());
            store.editMemory(before.memory(), "启动优化已经取消", "完成");
            assertNull(store.workSource("daily", before));
            assertThrows(IllegalArgumentException.class, () -> store.forget(before.memory()));
            assertThrows(IllegalArgumentException.class, () -> store.editMemory(before.memory(), "迟到的编辑", "进展"));
            var edited = store.workItems("daily").getFirst();
            assertEquals("完成", edited.category());
            assertTrue(edited.corrected());
            assertEquals(before.memory().expires(), edited.memory().expires());
            assertEquals("启动优化已经取消", edited.memory().value());
            var prompt = ContextBuilder.build(store, store.create("").id(), "角色", "上次做到哪了")
                    .messages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining());
            assertTrue(prompt.contains("完成 工作 · 启动速度=启动优化已经取消"), prompt);
            assertFalse(prompt.contains("启动速度还需要优化"), prompt);
            assertEquals("启动速度还需要优化", store.workSource("daily", edited).words());
            store.forget(edited.memory().id());
            assertNull(store.workSource("daily", edited));
            assertTrue(store.workItems("daily").isEmpty());
            assertFalse(store.transcript("daily", false).isEmpty());
        }
    }

    @Test void onlyLiveSourcedRowsAreActionableAfterExpiryClearArchiveOrDeletion() {
        ConversationStore.WorkItem first;
        try (var store = open(0)) {
            store.ensure("viewer", "查看", "");
            store.remember("", "工作 · 全局", "手动记下的", "manual:abc", 0);
            say(store, "daily", "启动速度还需要优化");
            assertEquals(1, store.workItems("viewer").size());
            first = store.workItems("viewer").getFirst();
            store.archive("daily");
            assertNull(store.workSource("viewer", first));
            first = store.workItems("viewer").getFirst();
            assertNotEquals("daily", first.sessionId());
            assertNotNull(store.workSource("viewer", first));
        }
        try (var store = open(14)) {
            assertNull(store.workSource("viewer", first));
            var expired = first.memory();
            assertThrows(IllegalArgumentException.class, () -> store.editMemory(expired, "不要复活过期记录", "完成"));
            say(store, "daily", "登录按钮还需要检查");
            var item = store.workItems("viewer").getFirst();
            store.clearTranscript("daily", Long.MAX_VALUE);
            assertNull(store.workSource("viewer", item));
            say(store, "viewer", "有待优化的日程");
            var fromViewer = store.workItems("daily").getFirst();
            store.delete("viewer");
            assertNull(store.workSource("daily", fromViewer));
            assertTrue(store.workItems("daily").isEmpty());
        }
    }
}
