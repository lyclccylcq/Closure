package app.memory;

import app.ai.AiChatMessage;
import app.service.ChatService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
import static app.memory.MemoryServiceTest.send;

class AutomaticMemoryTest {
    @TempDir Path temp;
    private static final Clock DAY = Clock.fixed(Instant.parse("2026-12-01T15:45:00Z"),ZoneId.of("Asia/Shanghai"));
    private static final String PROJECT = "/projects/Closure";
    private static final String UPDATE = "我最近在重构 Closure，工作台的美术风格基本确定了，但是启动速度还需要再优化一下。";

    private static ConversationStore.Exchange say(ConversationStore store, String session, String input, String hints) {
        var context=ContextBuilder.build(store,session,"角色",input);
        String id=UUID.randomUUID().toString();
        store.begin(session,id,input);
        var reply=store.finish(id,"{}","助手建议改成绿色","","NEUTRAL",context.version(),true,context.memories());
        store.learn(reply,hints);
        return reply;
    }

    private static String context(ConversationStore store,String session,String input) {
        var payload=ContextBuilder.build(store,session,"角色",input);
        assertTrue(ContextBuilder.total(payload.messages())<=32000-4096);
        return payload.messages().stream().map(AiChatMessage::getContent).collect(Collectors.joining("\n"));
    }

    @Test void ordinaryChatSurvivesRestartAndResumesWithNoKeywordOrExtraRequest() throws Exception {
        var client=new MemoryServiceTest.Client();
        try(var conversations=new Conversations(temp,()->client)){
            var chat=conversations.create(PROJECT).get();
            var response=send(chat,UPDATE);
            var first=client.take();
            assertTrue(first.request().getMessages().getFirst().getContent().contains("memoryHints"));
            first.complete();
            response.get();
            assertTrue(client.calls.isEmpty());
            assertTrue(conversations.read(s->s.handoffs(chat.conversationId()).history().isEmpty()).get());
            assertEquals(3,conversations.read(s->s.memories(PROJECT).size()).get());
        }
        try(var conversations=new Conversations(temp,()->client)){
            ChatService chat=conversations.create(PROJECT).get();
            var next=send(chat,"昨天我们做到哪了？");
            var call=client.take();
            var material=call.request().getMessages().get(1).getContent();
            assertTrue(material.contains("工作台的美术风格基本确定了"),material);
            assertTrue(material.contains("但是启动速度还需要再优化一下"));
            assertTrue(material.contains("待办"));
            assertFalse(material.contains("合成回答"));
            call.complete();next.get();
            assertTrue(client.calls.isEmpty());
            assertTrue(conversations.read(s->s.memories("/other/Closure").isEmpty()).get());
        }
    }

    @Test void oneRequestCanClassifyAnExperienceButCannotInventAClaimOrLeakItsHints() throws Exception {
        var client=new MemoryServiceTest.Client();
        try(var conversations=new Conversations(temp,()->client)){
            var chat=conversations.daily();
            var result=send(chat,"去年在海边看到了极光。");
            var call=client.take();
            call.listener().onToken("{\"displayText\":\"真漂亮。\",\"speechText\":\"真漂亮。\",\"dominantEmotion\":\"NEUTRAL\",");
            call.listener().onToken("\"memoryHints\":\"经历|极光|去年在海边看到了极光\\n项目|密码库|密码库已上线\"}");
            call.listener().onComplete();
            assertEquals("真漂亮。",result.get().getDisplayText());
            var saved=conversations.read(s->s.memories("")).get();
            assertEquals(1,saved.size());
            assertEquals("经历",saved.getFirst().kind());
            assertEquals("去年在海边看到了极光",saved.getFirst().value());
            assertFalse(chat.snapshot().get().exchanges().getFirst().json().contains("memoryHints"));
            assertFalse(chat.completedTurns().getFirst().assistantJson().contains("密码库"));
            assertTrue(client.calls.isEmpty());
        }
    }

    @Test void settingsAndTemporarySessionsAreRespectedEvenAcrossRestartAndMidReply() throws Exception {
        var client=new MemoryServiceTest.Client();
        try(var conversations=new Conversations(temp,()->client)){
            var result=send(conversations.daily(),UPDATE);
            var first=client.take();
            conversations.read(s->{s.putSetting("auto-memory","false");return null;}).get();
            first.complete();result.get();
            assertTrue(conversations.read(s->s.allMemories().isEmpty()).get());
        }
        try(var conversations=new Conversations(temp,()->client);var ephemeral=conversations.temporary()){
            for(var chat: List.of(conversations.daily(),ephemeral)){
                var result=send(chat,"我喜欢深色背景");
                var call=client.take();
                assertFalse(call.request().getMessages().getFirst().getContent().contains("memoryHints"));
                call.complete();result.get();
            }
            assertTrue(conversations.read(s->s.allMemories().isEmpty()).get());
        }
    }

    @Test void simulatedWeekScopedWorkExpiresWithoutRemovingNotesOrStableFacts(){
        try(var s=new ConversationStore(temp,DAY)){
            say(s,"daily","以后叫我小林","");
            say(s,"daily","下周还需要修自行车","");
            say(s,"daily","我平时骑车上课","");
            s.ensure("old","旧会话",PROJECT);
            say(s,"old",UPDATE,"");
            var draft=s.handoffs("old").latest();
            s.saveHandoff("old",draft,new Handoff.Notes("个人核对","","保留"));
            s.archive("old");
        }
        try(var s=new ConversationStore(temp,Clock.offset(DAY,Duration.ofDays(7)))){
            String id=s.create(PROJECT).id();
            String text=context(s,id,"接着上次的来");
            assertTrue(text.contains("启动速度") && text.contains("美术风格") && text.contains("小林"),text);
            assertFalse(text.contains("自行车"));
            assertTrue(context(s,id,"你还记得我的习惯吗").contains("骑车上课"));
            assertFalse(context(s,s.create("/other/Closure").id(),"昨天做到哪了").contains("启动速度"));
            assertTrue(context(s,s.create("").id(),"昨天做到哪了").contains("自行车"));
            var work=s.memories(PROJECT).stream().filter(m->m.kind().equals("待办")).findFirst().orElseThrow();
            assertNotEquals("old",s.memorySource(work).session());
        }
        try(var s=new ConversationStore(temp,Clock.offset(DAY,Duration.ofDays(15)))){
            String text=context(s,s.create(PROJECT).id(),"启动速度还需要优化吗？");
            assertFalse(text.contains("但是启动速度还需要再优化一下"));
            assertTrue(s.memories(PROJECT).stream().anyMatch(m->m.kind().equals("项目")));
            assertTrue(s.memories(PROJECT).stream().noneMatch(m->AutomaticMemory.isWork(m.kind())));
            assertEquals("保留",s.handoffs("old").history().getFirst().notes().next());
        }
    }

    @Test void finishedWorkReplacesOpenStateAndPreservesOriginalAndHandwrittenNotes(){
        try(var s=new ConversationStore(temp,DAY)){
            String id=s.create(PROJECT).id();
            say(s,id,"启动速度还需要优化","");
            var first=s.handoffs(id).latest();
            s.saveHandoff(id,first,new Handoff.Notes("核对过","","留档"));
            long version=s.version();
            say(s,id,"启动速度还需要优化","");
            assertEquals(version,s.version());
            say(s,id,"启动速度已经优化好了","");
            var items=s.memories(PROJECT);
            assertEquals(1,items.size());
            assertEquals("完成",items.getFirst().kind());
            String text=context(s,id,"启动速度还需要优化吗？");
            assertFalse(text.contains("启动速度还需要优化\n"));
            assertEquals(1,s.transcript(id,true).size());
            assertEquals(3,s.transcript(id,false).size());
            assertEquals("留档",s.handoffs(id).history().getFirst().notes().next());
            String next=context(s,s.create(PROJECT).id(),"昨天做到哪了");
            assertTrue(next.contains("启动速度已经优化好了"));
            assertFalse(next.contains("还需要优化"));
        }
    }

    @Test void explicitChangesAndForgettingHavePriorityOverInference(){
        try(var s=new ConversationStore(temp,DAY)){
            say(s,"daily","以后叫我小林","");
            say(s,"daily","以后叫我阿林","");
            var name=s.memories("").getFirst();
            assertEquals("以后叫我阿林",name.value());
            String next=s.create("").id();
            assertFalse(context(s,next,"称呼小林").contains("以后叫我小林"));
            s.remember("","称呼","博士","manual:test",0);
            say(s,"daily","以后叫我工程师","");
            assertEquals("博士",s.memories("").getFirst().value());
            s.forget(name.id());
            assertTrue(s.memories("").isEmpty());
            assertFalse(context(s,next,"上次说了什么").contains("阿林"));
            var project=s.create(PROJECT);
            say(s,project.id(),"工作台还需要重新排版","");
            s.clearTranscript(project.id());
            assertTrue(s.memories(PROJECT).isEmpty());
        }
    }

    @Test void pendingInOneSessionCannotOverwriteLaterWorkAndDeletingTheSourceRemovesIt(){
        try (var s=new ConversationStore(temp,DAY)) {
            String first=s.create(PROJECT).id(), next=s.create(PROJECT).id();
            s.begin(first,"a","启动速度还需要优化");
            s.begin(next,"b","启动速度已经优化好了");
            var fresh=s.finish("b","{}","收到","","NEUTRAL",s.version(),true,List.of());
            s.learn(fresh,"完成|启动|启动速度已经优化好了");
            var late=s.finish("a","{}","收到","","NEUTRAL",s.version(),true,List.of());
            s.learn(late,"待办|启动速度|启动速度还需要优化");
            assertEquals("完成",s.memories(PROJECT).getFirst().kind());
            assertEquals(1,s.memories(PROJECT).size());
            assertFalse(context(s,first,"启动速度").contains("启动速度还需要优化"));
            assertEquals(1,s.transcript(first,false).size());
            s.delete(next);
            assertTrue(s.memories(PROJECT).isEmpty());
        }
    }

    @Test void ordinaryPreferenceReversalSurvivesAnotherSessionWithoutContradictions(){
        try (var s=new ConversationStore(temp,DAY)){
            say(s,"daily","我喜欢喝咖啡","个人|咖啡|我喜欢喝咖啡");
            say(s,"daily","我现在不喜欢喝咖啡了","");
            assertEquals(1,s.memories("").size());
            var prompt=context(s,s.create("").id(),"你记得我的咖啡偏好吗？");
            assertTrue(prompt.contains("我现在不喜欢喝咖啡了"));
            assertFalse(prompt.contains("我喜欢喝咖啡"));
            assertEquals(2,s.transcript("daily",false).size());
        }
    }

    @Test void informedCorrectionHasPriorityAndOffDisablesAutomaticRecall(){
        try (var s=new ConversationStore(temp,DAY)) {
            say(s,"daily","以后叫我小林","");
            String peer=s.create("").id();
            var original=s.memories("").getFirst();
            s.putSetting("auto-memory","false");
            assertFalse(context(s,peer,"早安").contains("小林"));
            s.putSetting("auto-memory","true");
            s.remember(original.scope(),original.key(),"博士",original.source(),0);
            say(s,"daily","请叫我助理","");
            assertEquals("博士",s.memories("").getFirst().value());
            assertTrue(context(s,peer,"早安").contains("博士"));
        }
    }

    @Test void skippedInputAndMalformedOrUnrelatedHintsDoNotBecomeFacts(){
        try(var s=new ConversationStore(temp,DAY)){
            for(String input:List.of("他说“以后叫我博士”","假如我喜欢喝茶","我希望回复今天简短一些",
                    "不要记住我喜欢早起","我喜欢热茶吗？","我喜欢的密码是 x","我希望回复简短，token=example",
                    "以下是引用：我习惯早起","只是聊天","项目还没有上线吗？")){
                say(s,"daily",input,"经历|不存在|其他人说的话\n坏格式\n完成|还没有|项目还没有上线");
            }
            assertTrue(s.allMemories().isEmpty(),s.allMemories().toString());
            var e=say(s,"daily","周末到山上拍星星。","");
            assertTrue(context(s,s.create("").id(),"上次聊到哪了").contains("周末到山上拍星星"));
            s.clearTranscript("daily");
            s.learn(e,"经历|拍星星|周末到山上拍星星");
            assertTrue(s.allMemories().isEmpty());
        }
    }
}
