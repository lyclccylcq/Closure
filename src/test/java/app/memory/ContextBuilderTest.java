package app.memory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class ContextBuilderTest {
    @TempDir Path temp;
    @Test void olderSourceRangesRecentPairsAndRelevantChineseRecallStayWithinBudget(){
        try(var s=new ConversationStore(temp)){
            for(int i=0;i<30;i++)ConversationStoreTest.turn(s,"daily","turn-"+i,i==0?"项目代号是银杏":"合成讨论 "+i,"回答 "+i,List.of());
            s.remember("","回复偏好","简短一些","manual",0);var b=ContextBuilder.build(s,"daily","固定人设和协议","之前的银杏项目是什么？");
            String text=b.messages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n"));assertTrue(text.contains("覆盖至消息"));assertTrue(text.contains("银杏"));assertTrue(text.contains("用户目标/要求原文"));assertTrue(text.contains("来源=manual"));
            assertEquals("之前的银杏项目是什么？",b.messages().getLast().getContent());assertTrue(ContextBuilder.total(b.messages())<=32000-4096);
            assertFalse(b.messages().stream().anyMatch(m->m.getContent().contains("speechText")));assertEquals(12,b.messages().stream().filter(m->m.getRole()==app.ai.AiChatRole.ASSISTANT).count());
        }
    }
    @Test void expiredAndOtherProjectFactsLeaveAllDerivedContext(){
        Clock clock=Clock.fixed(Instant.parse("2026-12-02T02:00:00Z"),ZoneId.of("Asia/Shanghai"));
        try(var s=new ConversationStore(temp,clock)){
            var a=s.create("/a");var b=s.create("/b");
            ConversationStoreTest.turn(s,a.id(),"a","端口 9001","确认",List.of());ConversationStoreTest.turn(s,b.id(),"b","端口 9002","确认",List.of());
            s.remember("/a","端口","9001","a",0);s.remember("/b","端口","9002","b",0);
            var expires=s.remember("","临时安排","今晚不开会","manual",clock.millis()-1);ConversationStoreTest.turn(s,a.id(),"derived","安排","今晚不开会",List.of(expires.id()));
            String text=ContextBuilder.build(s,a.id(),"角色","端口和安排").messages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n"));assertTrue(text.contains("9001"));assertFalse(text.contains("9002"));assertFalse(text.contains("今晚不开会"));
        }
    }
    @Test void reportsOnlyUnusedInputBytesAfterSelectingMessages() {
        try (var store = new ConversationStore(temp)) {
            store.putSetting("context-window", "12000");
            int budget = 12000 - 4096;
            var selected = ContextBuilder.build(store, "daily", "角色", "临时提问");
            assertEquals(budget, selected.remainingBytes() + ContextBuilder.total(selected.messages()));
            assertEquals(0, new ContextBuilder.Context(selected.messages(), List.of(), 0).remainingBytes());
            int n = budget - ContextBuilder.estimate("角色") - ContextBuilder.estimate("问");
            var exact = ContextBuilder.build(store, "daily", "角色", "问" + "x".repeat(n));
            assertEquals(0, exact.remainingBytes());
            assertEquals(budget, ContextBuilder.total(exact.messages()));
            assertThrows(IllegalArgumentException.class,
                    () -> ContextBuilder.build(store, "daily", "角色", "问" + "x".repeat(n + 1)));
        }
    }

    @Test void oversizedCurrentInputIsRejectedWithoutSilentTruncation(){
        try(var s=new ConversationStore(temp)){
            s.putSetting("context-window","12000");assertThrows(IllegalArgumentException.class,()->ContextBuilder.build(s,"daily","角色","中".repeat(6000)));
            ConversationStoreTest.turn(s,"daily","huge","中".repeat(20_000),"长文",List.of());
            var c=ContextBuilder.build(s,"daily","角色","接着讨论");assertTrue(ContextBuilder.total(c.messages())<12000-4096);assertEquals("接着讨论",c.messages().getLast().getContent());
        }
    }
    @Test void forgettingAlsoExcludesRepliesDerivedThroughLaterHistory(){
        try(var s=new ConversationStore(temp)){
            var memory=s.remember("","采购计划","蓝色键盘","manual",0);
            var first=ContextBuilder.build(s,"daily","角色","采购计划怎样");assertTrue(first.memories().contains(memory.id()));
            ConversationStoreTest.turn(s,"daily","first","采购计划怎样","那个方案已经确认",first.memories());
            var second=ContextBuilder.build(s,"daily","角色","解释刚才的方案");assertTrue(second.memories().contains(memory.id()),"Dependencies propagate through recent history even without a direct memory match");
            ConversationStoreTest.turn(s,"daily","second","解释刚才的方案","我们按这个做",second.memories());
            s.forget(memory.id());assertTrue(s.transcript("daily",true).isEmpty());
            String prompt=ContextBuilder.build(s,"daily","角色","方案怎么样").messages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining());assertFalse(prompt.contains("我们按这个做"));
        }
    }

}
