package app.memory;

import app.ai.AiChatMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static app.memory.MemoryServiceTest.send;
import static org.junit.jupiter.api.Assertions.*;

class WorkContinuityTest {
    private static final Clock DAY = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"),ZoneId.of("Asia/Shanghai"));
    private static final String PROJECT = "/a/Closure";
    private static final String OTHER = "/b/Closure";
    private static final String QUESTION = "我上回遇到的那个问题";
    private static final String PENDING = "启动速度还需要优化";
    private static final String FIXED = "我把启动速度的问题解决了";

    @TempDir Path temp;

    private ConversationStore open(int days) {
        return new ConversationStore(temp,Clock.offset(DAY,Duration.ofDays(days)));
    }

    private static ConversationStore.Exchange say(ConversationStore store,String session,String input) {
        String id = UUID.randomUUID().toString();
        var c = ContextBuilder.build(store,session,"角色",input);
        store.begin(session,id,input);
        var e = store.finish(id,"{}","助手猜测是显卡问题","","NEUTRAL",c.version(),true,c.memories());
        store.learn(e,"");
        return e;
    }

    private static String recall(ConversationStore store,String project,String input) {
        var c = ContextBuilder.build(store,store.create(project).id(),"角色",input);
        assertTrue(ContextBuilder.total(c.messages()) <= Integer.parseInt(store.setting("context-window","32000"))-4096);
        return c.messages().stream().map(AiChatMessage::getContent).collect(Collectors.joining("\n"));
    }

    @Test void daySevenPromptUsesTheUpdatedSourceAndKeepsTheHandoffAndOriginal() {
        String item,session;
        try (var s = open(0)) {
            session = s.create(PROJECT).id();
            say(s,session,PENDING);
            s.saveHandoff(session,s.handoffs(session).latest(),new Handoff.Notes("先保留","","原笔记"));
            item = s.memories(PROJECT).getFirst().id();
            say(s,s.create(OTHER).id(),"导出列表还需要修改");
            say(s,"daily","自行车还需要送修");
        }
        String source;
        try (var s = open(3)) {
            String text = recall(s,PROJECT,QUESTION);
            assertTrue(text.contains(PENDING) && text.contains("待办") && text.contains("2026-12-01"),text);
            assertFalse(text.contains("显卡") || text.contains("自行车") || text.contains("导出列表"));
            assertFalse(recall(s,OTHER,QUESTION).contains(PENDING));
            assertFalse(recall(s,"",QUESTION).contains(PENDING));
            source = say(s,s.create(PROJECT).id(),FIXED).id();
        }
        try (var s = open(7)) {
            assertEquals(1,s.memories(PROJECT).size());
            var updated = s.memories(PROJECT).getFirst();
            assertEquals(item,updated.id());
            assertEquals(source,s.memorySource(updated).id());
            assertEquals("完成",updated.kind());
            for (var query : List.of("上次做到哪了？","之前遇到的那个问题呢","接着上回的报错聊","上回那个问题解决了吗")) {
                String text = recall(s,PROJECT,query);
                assertTrue(text.contains(FIXED) && text.contains(source) && text.contains("2026-12-04"),text);
                assertFalse(text.contains(PENDING));
            }
            assertEquals(PENDING,s.transcript(session,false).getFirst().user());
            assertTrue(s.transcript(session,true).isEmpty());
            assertEquals("原笔记",s.handoffs(session).history().getFirst().notes().next());
        }
        try (var s = open(18)) {
            assertTrue(s.memories(PROJECT).isEmpty());
            String text = recall(s,PROJECT,"上回启动速度的问题");
            assertFalse(text.contains(FIXED) || text.contains(PENDING));
            assertTrue(s.historySearch(PROJECT,"启动速度").size() >= 2);
            assertEquals("原笔记",s.handoffs(session).history().getFirst().notes().next());
        }
    }

    @Test void vagueRequestsFavorOpenWorkAndAskForClarificationWithoutMakingNewFacts() {
        try (var s = open(0)) {
            s.putSetting("context-window","12000");
            say(s,s.create(PROJECT).id(),PENDING);
            say(s,s.create(PROJECT).id(),"力扣提示卡还没完成");
            for (int i=0; i<8; i++) say(s,s.create(PROJECT).id(),"旧模块"+i+"已经修复了");
            String text = recall(s,PROJECT,QUESTION);
            assertTrue(text.contains(PENDING) && text.contains("力扣提示卡") && text.contains("请先追问"),text);
            assertFalse(text.contains("助手猜测"));
            assertEquals(6,text.lines().filter(line -> line.startsWith("记忆 [")).count());
            assertTrue(recall(s,PROJECT,"上回旧模块0的问题呢").contains("旧模块0已经修复了"));
            long version = s.version();
            say(s,s.create(PROJECT).id(),"上次那个问题解决了");
            assertEquals(version,s.version());
            assertEquals(10,s.memories(PROJECT).size());
            assertEquals(2,s.memories(PROJECT).stream().filter(m -> m.kind().equals("待办")).count());
        }
    }

    @Test void oldSourceCannotUndoANewerCompletionOrRestoreItAfterForgetting() {
        try (var s = open(0)) {
            String id = s.create(PROJECT).id();
            s.begin(id,"earlier",PENDING);
            say(s,s.create(PROJECT).id(),FIXED);
            var old = s.finish("earlier","{}","收到","","NEUTRAL",s.version(),true,List.of());
            s.learn(old,"");
            assertEquals(1,s.memories(PROJECT).size());
            assertEquals("完成",s.memories(PROJECT).getFirst().kind());
            assertFalse(recall(s,PROJECT,QUESTION).contains(PENDING));
            var derived = say(s,s.create(PROJECT).id(),QUESTION);
            s.forget(s.memories(PROJECT).getFirst().id());
            assertTrue(s.transcript(derived.session(),true).isEmpty());
            assertTrue(s.memories(PROJECT).isEmpty());
            String next = recall(s,PROJECT,"上次启动速度的问题");
            assertFalse(next.contains(PENDING) || next.contains(FIXED));
        }
    }

    @Test void manuallyCorrectedItemWinsAgainstASpellingVariant() {
        try (var s = open(0)) {
            say(s,s.create(PROJECT).id(),PENDING);
            var old = s.memories(PROJECT).getFirst();
            s.remember(PROJECT,old.key(),"按手工记录等待确认",old.source(),old.expires());
            say(s,s.create(PROJECT).id(),FIXED);
            assertEquals(1,s.memories(PROJECT).size());
            assertEquals("按手工记录等待确认",s.memories(PROJECT).getFirst().value());
            assertTrue(recall(s,PROJECT,QUESTION).contains("按手工记录等待确认"));
        }
    }

    @Test void preUpgradeSpellingIsReusedWithoutRewritingOtherKeys() throws Exception {
        String item;
        try (var s = open(0)) {
            say(s,s.create(PROJECT).id(),"启动速度的问题还没解决");
            item = s.memories(PROJECT).getFirst().id();
        }
        // Model just the old build's key format in the temporary v1 fixture.
        try (var db = DriverManager.getConnection("jdbc:sqlite:"+temp.resolve("conversations.sqlite"));
             var p = db.prepareStatement("UPDATE memories SET key=? WHERE id=?")) {
            p.setString(1,"工作 · 启动速度的问题");
            p.setString(2,item);
            assertEquals(1,p.executeUpdate());
        }
        try (var s = open(1)) {
            say(s,s.create(PROJECT).id(),"启动速度已经优化好了");
            assertEquals(1,s.memories(PROJECT).size());
            var updated = s.memories(PROJECT).getFirst();
            assertEquals(item,updated.id());
            assertEquals("完成",updated.kind());
            assertEquals("工作 · 启动速度的问题",updated.key());
            assertFalse(recall(s,PROJECT,QUESTION).contains("还没解决"));
        }
    }

    @Test void sameComponentDifferentIssuesAndSimilarNamesStaySeparate() {
        try (var s = open(0)) {
            for (String value : List.of("启动速度还需要优化","启动动画还需要优化","测试环境还没解决",
                    "环境还没解决","移动端的启动速度还需要优化","同步还需要检查导入","同步还需要检查导出",
                    "我已经修好了测试环境的问题",FIXED)) {
                say(s,s.create(PROJECT).id(),value);
            }
            var entries = s.memories(PROJECT);
            assertEquals(7,entries.size(),entries.toString());
            assertEquals(2,entries.stream().filter(m -> m.kind().equals("完成")).count());
            for (String key : List.of("启动动画","环境","移动端的启动速度","同步 导入","同步 导出"))
                assertTrue(entries.stream().anyMatch(m -> m.key().equals("工作 · "+key) && m.kind().equals("待办")),key);
        }
    }

    @Test void referencesToExplicitProgressAreRememberedAndNounPrefixesAreKept() {
        try (var s = open(0)) {
            for (var input : List.of("昨天我正在排查登录问题","我上周卡在表单报错","之前我还在处理跨项目报错","我上周正在解决启动速度的问题"))
                say(s,s.create(PROJECT).id(),input);
            var memories = s.memories(PROJECT);
            assertEquals(4,memories.size());
            for (String subject : List.of("登录问题","表单报错","跨项目报错","启动速度"))
                assertTrue(memories.stream().anyMatch(m -> m.kind().equals("进展") && m.key().equals("工作 · "+subject)),subject);
            assertTrue(recall(s,PROJECT,QUESTION).contains("昨天我正在排查登录问题"));
            say(s,s.create(PROJECT).id(),"先序遍历还需要优化");
            say(s,s.create(PROJECT).id(),"我还没解决再平衡的问题");
            say(s,s.create(PROJECT).id(),"等待时间已经优化好了");
            for (String topic : List.of("先序遍历","再平衡","等待时间"))
                assertTrue(s.memories(PROJECT).stream().anyMatch(m -> m.key().equals("工作 · "+topic)),topic);
        }
    }

    @Test void descriptiveFragmentsAreNotProgressReportsAndOptionalTextCannotOverflowTheWindow() {
        String fragment = "我之前正在排查的提示卡问题";
        assertTrue(AutomaticMemory.extract(fragment,"进展|提示卡|"+fragment).isEmpty());
        try (var s = open(0)) {
            s.putSetting("context-window","12000");
            say(s,s.create(PROJECT).id(),PENDING);
            int limit = 12000 - 4096;
            String system = "A".repeat(limit - ContextBuilder.estimate(QUESTION) - ContextBuilder.estimate(""));
            var payload = ContextBuilder.build(s,s.create(PROJECT).id(),system,QUESTION);
            assertEquals(limit,ContextBuilder.total(payload.messages()));
            assertEquals(QUESTION,payload.messages().getLast().getContent());
            assertTrue(payload.memories().isEmpty());
        }
    }

    @Test void conditionsAndWishesNeverTurnIntoCompletions() {
        for (String input : List.of("等我把窗口闪退的问题解决了","我想把窗口闪退的问题解决了","等窗口闪退修好了",
                "窗口闪退解决了就好","修复了窗口闪退就能用","上回那个窗口闪退解决了就可以继续",
                "等我解决了窗口闪退再说","我想解决了窗口闪退再去睡觉","登录错误解决了的话就好","过去那个问题已经解决了")) {
            String subject = input.contains("窗口闪退") ? "窗口闪退" : input.substring(0,2);
            for (var hints : List.of("","完成|"+subject+"|"+input))
                assertTrue(AutomaticMemory.extract(input,hints).isEmpty(),input);
        }
    }

    @Test void noTopicNoAssertionAndNoQuestionCanCloseAnItemEvenWithHints() {
        for (String text : List.of("那个问题已经修好了","我上次的那个故障解决了","启动速度的问题解决了没",
                "我只是举个例子说启动速度已经完成了","启动速度已经优化好了才怪","启动速度修好了再继续写",
                "那个问题已经解决了","我把之前那个问题解决了","这件事完成了","上回那个 bug 已经解决了",
                "启动速度已经优化好了吗","启动速度是否已完成","启动速度好像已经优化好了","他说启动速度已经修复",
                "我没说启动速度已经修好了","我打算把启动速度的问题解决了","启动速度只完成了一半","启动速度并未解决",
                "我之前提到的启动速度问题","上次那个问题解决了？",QUESTION)) {
            assertTrue(AutomaticMemory.extract(text,"完成|问题|"+text).stream().noneMatch(m -> m.kind().equals("完成")),text);
        }
        for (String text : List.of("我还没解决启动速度的问题","启动速度的问题还没有解决","我还要优化启动速度",
                "启动速度还没有优化好","启动速度目前还没解决","启动速度还没优化完")) {
            var f = AutomaticMemory.extract(text,"").getFirst();
            assertEquals("待办",f.kind());
            assertEquals("工作 · 启动速度",f.key(),text);
        }
        for (String text : List.of(FIXED,"启动速度我已经优化好了","上次提到的启动速度已经优化好了",
                "我上次提到的启动速度已经优化好了","我上次说的启动速度已经修好了",
                "启动速度的问题已经修好","我已经修好了启动速度的问题","启动速度的问题已经解决了")) {
            var f = AutomaticMemory.extract(text,"").getFirst();
            assertEquals("工作 · 启动速度",f.key(),text);
            assertEquals("完成",f.kind());
            assertEquals(text,f.value());
        }
    }

    @Test void noWorkMeansAskForDetailsNotAnArbitraryPastChat() {
        try (var s = open(0)) {
            say(s,s.create(PROJECT).id(),"周末买了块漂亮的布");
            String none = recall(s,PROJECT,QUESTION);
            assertFalse(none.contains("漂亮的布") || none.contains("显卡"));
            assertTrue(none.contains("请先追问"));
            say(s,s.create(PROJECT).id(),"按下回车以后页面直接闪退");
            String clue = recall(s,PROJECT,QUESTION);
            assertTrue(clue.contains("用户原话") && clue.contains("页面直接闪退"));
            assertFalse(clue.contains("显卡"));
        }
    }

    @Test void oneRequestPerMessageAndOptOutAndTemporaryChatStillWork() throws Exception {
        var client = new MemoryServiceTest.Client();
        try (var app = new Conversations(temp,()->client)) {
            var first = send(app.create(PROJECT).get(),PENDING);
            client.take().complete();
            first.get();
        }
        try (var app = new Conversations(temp,()->client); var scratch = app.temporary()) {
            var response = send(app.create(PROJECT).get(),QUESTION);
            var request = client.take();
            String data = request.request().getMessages().get(1).getContent();
            assertTrue(data.contains(PENDING) && data.contains("请先追问"),data);
            request.complete();
            response.get();
            app.change(s -> s.putSetting("auto-memory","false")).get();
            for (var chat : List.of(scratch,app.create(PROJECT).get())) {
                var call = send(chat,QUESTION);
                var item = client.take();
                assertFalse(item.request().getMessages().stream()
                        .anyMatch(m -> m.getContent().contains(PENDING) || m.getContent().contains("请先追问")));
                item.complete();
                call.get();
            }
            assertTrue(client.calls.isEmpty());
        }
    }
}
