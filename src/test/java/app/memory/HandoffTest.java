package app.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class HandoffTest {
    @TempDir Path temp;
    private static final Clock AT = Clock.fixed(Instant.parse("2026-12-12T15:00:00Z"), ZoneOffset.UTC);

    private static void turn(ConversationStore store, String session, String id, String question) {
        ConversationStoreTest.turn(store, session, id, question, "已完成：未经确认的建议", List.of());
    }

    @Test void userFieldsOnlyAndNoImplicitSaveOrContextInjection() {
        try (var store = new ConversationStore(temp, AT)) {
            assertNull(store.handoffs("daily").latest());
            turn(store, "daily", "a", "已完成：桌面启动\n待办: 观察内存\n待办：记录首帧\n下一步：复测");
            var board = store.handoffs("daily");
            assertTrue(board.history().isEmpty());
            var draft = board.latest();
            assertEquals(new Handoff.Notes("桌面启动", "观察内存\n记录首帧", "复测"), draft.notes());
            long before = store.version();
            store.saveHandoff("daily", draft, new Handoff.Notes("内部备注", "", "不要加入模型请求"));
            assertEquals(before, store.version());
            var messages = ContextBuilder.build(store, "daily", "角色", "内部").messages();
            assertTrue(messages.stream().noneMatch(m -> m.getContent().contains("内部备注")));
            assertTrue(store.allMemories().isEmpty());
            turn(store, "daily", "b", "请解释这一段");
            assertEquals(new Handoff.Notes("", "", ""), store.handoffs("daily").latest().notes());
            assertEquals(1, store.handoffs("daily").history().size());
        }
    }

    @Test void exactProjectRestartEditDeleteAndStaleOperations() {
        String a, peer, b;
        try (var store = new ConversationStore(temp, AT)) {
            a = store.create("/one/Closure").id();
            peer = store.create("/one/Closure").id();
            b = store.create("/two/Closure").id();
            turn(store, a, "first", "记录进展");
            store.remember("", "个人", "测试", "manual:1", 0);
            store.remember("/one/Closure", "项目约定", "甲", "manual:2", 0);
            store.remember("/two/Closure", "项目约定", "乙", "manual:3", 0);
            var draft = store.handoffs(a).latest();
            assertThrows(IllegalArgumentException.class, () -> store.saveHandoff(b, draft, draft.notes()));
            store.saveHandoff(a, draft, new Handoff.Notes("进展", "", "明早继续"));
            assertThrows(IllegalArgumentException.class, () -> store.saveHandoff(a, draft, draft.notes()));
            store.draft(a, "草稿原样保留");
        }
        try (var store = new ConversationStore(temp, AT)) {
            assertTrue(store.handoffs(b).history().isEmpty());
            assertTrue(store.handoffs("daily").history().isEmpty());
            var board = store.handoffs(peer);
            assertNull(board.latest());
            assertEquals(List.of("甲"), board.memories().stream().map(ConversationStore.Memory::value).toList());
            var saved = board.history().getFirst();
            assertEquals("明早继续", saved.notes().next());
            assertEquals("草稿原样保留", store.handoffSource(peer, saved).draft());
            assertThrows(IllegalArgumentException.class, () -> store.handoffSource(b, saved));
            assertThrows(IllegalArgumentException.class, () -> store.deleteHandoff(b, saved));
            var notes = new Handoff.Notes("复测通过", "", "");
            store.saveHandoff(peer, saved, notes);
            assertThrows(IllegalArgumentException.class, () -> store.deleteHandoff(a, saved));
            var changed = store.handoffs(a).latest();
            assertEquals(notes, changed.notes());
            store.deleteHandoff(peer, changed);
            assertTrue(store.handoffs(a).history().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> store.saveHandoff(peer, changed, notes));
            assertEquals(1, store.transcript(a, true).size());
        }
    }

    @Test void archiveFollowsExchangeClearAndDeleteCascade() {
        try (var store = new ConversationStore(temp)) {
            turn(store, "daily", "a", "交给明天");
            var draft = store.handoffs("daily").latest();
            store.saveHandoff("daily", draft, draft.notes());
            store.archive("daily");
            var archived = store.handoffs("daily").history().getFirst();
            assertNotEquals("daily", archived.session());
            assertEquals(archived.session(), store.handoffSource("daily", archived).id());
            store.delete(archived.session());
            assertTrue(store.handoffs("daily").history().isEmpty());
            turn(store, "daily", "b", "第二轮");
            var second = store.handoffs("daily").latest();
            store.saveHandoff("daily", second, second.notes());
            store.clearTranscript("daily");
            assertTrue(store.handoffs("daily").history().isEmpty());
            assertNull(store.handoffs("daily").latest());
        }
    }

    @Test void excludedTurnsCannotGenerateOrResurfaceAfterMemoryChanges() {
        try (var store = new ConversationStore(temp, AT)) {
            var m = store.remember("", "偏好", "简要", "manual:1", 0);
            ConversationStoreTest.turn(store, "daily", "a", "开始", "收到", List.of(m.id()));
            var draft = store.handoffs("daily").latest();
            store.saveHandoff("daily", draft, draft.notes());
            var saved = store.handoffs("daily").latest();
            store.forget(m.id());
            assertThrows(IllegalArgumentException.class, () -> store.handoffSource("daily", saved));
            assertTrue(store.handoffs("daily").history().isEmpty());
            for (String state : List.of("cancelled", "failed", "interrupted", "pending")) {
                store.begin("daily", state, "未完成");
                if (!state.equals("pending")) store.terminal(state, state);
            }
            turn(store, "daily", "redacted", "password=example-only");
            store.begin("daily", "local", "记住：偏好=简短");
            store.finish("local", "{}", "本地命令", "", "NEUTRAL", store.version(), false, List.of());
            assertNull(store.handoffs("daily").latest());
            assertThrows(IllegalArgumentException.class, () -> new Handoff.Notes("", "token=placeholder", ""));
            assertThrows(IllegalArgumentException.class, () -> new Handoff.Notes("", "", "字".repeat(1001)));
        }
    }

    @Test void expiredDependencyIsHiddenEvenBeforeAnotherRequest() {
        try (var store = new ConversationStore(temp, AT)) {
            var m = store.remember("", "安排", "今夜", "manual:1", AT.millis() + 100);
            ConversationStoreTest.turn(store, "daily", "turn", "内容", "答复", List.of(m.id()));
            var draft = store.handoffs("daily").latest();
            store.saveHandoff("daily", draft, draft.notes());
        }
        try (var store = new ConversationStore(temp, Clock.offset(AT, java.time.Duration.ofDays(1)))) {
            assertNull(store.handoffs("daily").latest());
            assertTrue(store.handoffs("daily").history().isEmpty());
            assertTrue(store.handoffs("daily").memories().isEmpty());
        }
    }

    @Test void opensExistingV1DatabaseWithoutChangingItsVersionOrExistingTurns() throws Exception {
        try (var store = new ConversationStore(temp)) { turn(store, "daily", "original", "原有会话"); }
        String db = "jdbc:sqlite:" + temp.resolve("conversations.sqlite");
        try (var connection = DriverManager.getConnection(db); var statement = connection.createStatement()) {
            statement.execute("DROP TRIGGER invalidate_handoff");
            statement.execute("DROP TABLE handoffs");
        }
        try (var store = new ConversationStore(temp)) {
            var draft = store.handoffs("daily").latest();
            assertEquals("原有会话", draft.question());
            store.saveHandoff("daily", draft, draft.notes());
        }
        try (var connection = DriverManager.getConnection(db); var statement = connection.createStatement();
             var result = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
    }
}
