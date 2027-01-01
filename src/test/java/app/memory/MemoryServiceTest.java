package app.memory;
import app.ai.*;
import app.service.*;
import app.chat.model.AssistantReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
class MemoryServiceTest {
    @TempDir Path temp;
    @Test void removalStopsQueuedAndLateRepliesAndStaleViewsCannotRecreateChat() throws Exception {
        var client = new Client();
        try (var registry = new Conversations(temp,()->client)) {
            var service = registry.create("").get();
            String id = service.conversationId();
            send(service,"记住：颜色=琥珀").get();
            var pending = send(service,"这轮不要提交");
            var response = client.take();
            var queued = send(service,"记住：颜色=晚霞");
            var stale = service.snapshot().get().session();
            registry.delete(id).get(5,TimeUnit.SECONDS);
            response.complete();
            assertThrows(CancellationException.class,pending::get);
            assertThrows(CancellationException.class,queued::get);
            assertThrows(ExecutionException.class,()->registry.service(stale).snapshot().get());
            assertTrue(registry.sessions().get().stream().noneMatch(s -> s.id().equals(id)));
            assertTrue(registry.read(s->s.allMemories().isEmpty()).get());

            var daily = registry.daily();
            send(daily,"记住：颜色=深蓝").get();
            long stamp = ChatService.draftStamp();
            daily.saveDraft("原草稿",stamp);
            registry.clearTranscript("daily").get();
            daily.saveDraft("迟到的保存",stamp);
            var snapshot = daily.snapshot().get();
            assertTrue(snapshot.exchanges().isEmpty());
            assertEquals("",snapshot.session().draft());
            assertSame(daily,registry.daily());
            var reply=send(daily,"继续聊天");
            var next=client.take();
            assertTrue(next.request().getMessages().stream().noneMatch(m->m.getContent().contains("深蓝")));
            next.complete();
            reply.get();
        }
    }
    static class Client implements AiModelClient{
        record Call(AiChatRequest request,AiStreamListener listener){void complete(){listener.onToken("{\"displayText\":\"合成回答\",\"speechText\":\"合成回答\",\"dominantEmotion\":\"NEUTRAL\"}");listener.onComplete();}}
        final BlockingQueue<Call> calls=new LinkedBlockingQueue<>();
        public void streamChat(AiChatRequest r,AiStreamListener l){calls.add(new Call(r,l));}
        Call take()throws Exception{Call c=calls.poll(5,TimeUnit.SECONDS);assertNotNull(c);return c;}
    }
    static class Result implements ChatStreamListener{
        final CompletableFuture<AssistantReply> result=new CompletableFuture<>();public void onToken(String t){}public void onComplete(AssistantReply r){result.complete(r);}public void onError(Throwable t){result.completeExceptionally(t);}
        AssistantReply get()throws Exception{return result.get(5,TimeUnit.SECONDS);}
    }
    static Result send(ChatService s,String text){var r=new Result();s.streamReply(text,r);return r;}
    @Test void explicitRememberCorrectForgetWorkWithoutCallingModelAndSurviveReopen()throws Exception{
        Client client=new Client();
        try(var registry=new Conversations(temp,()->client)){
            ChatService daily=registry.daily();assertSame(daily,registry.service(new ConversationStore.Session("daily","日常通讯","","",0)));
            assertTrue(send(daily,"记住：称呼=小林").get().getDisplayText().contains("记住"));assertNull(client.calls.poll());
            assertEquals("小林",registry.read(s->s.memories("").getFirst().value()).get());
            send(daily,"更正记忆：称呼=阿林").get();assertEquals("阿林",registry.read(s->s.memories("").getFirst().value()).get());
            daily.saveDraft("待发送草稿");assertEquals("待发送草稿",daily.snapshot().get().session().draft());
        }
        try(var registry=new Conversations(temp,()->client)){
            var daily=registry.daily();assertEquals(2,daily.snapshot().get().exchanges().size());
            var reply=send(daily,"你好");var call=client.take();assertTrue(call.request().getMessages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n")).contains("阿林"));assertFalse(call.request().getMessages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n")).contains("小林"));call.complete();reply.get();
            send(daily,"忘掉：称呼").get();var next=send(daily,"继续");var after=client.take();assertFalse(after.request().getMessages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n")).contains("阿林"));after.complete();next.get();
        }
    }
    @Test void queuedCancelledFailedAndLateCallbacksDoNotAddFacts()throws Exception{
        Client client=new Client();try(var registry=new Conversations(temp,()->client)){
            registry.change(s->s.putSetting("auto-memory","true")).get();var daily=registry.daily();
            var first=send(daily,"我希望回复简短一些");var old=client.take();var queued=new Result();var handle=daily.streamReply("排队输入",queued);daily.cancelReplies(List.of(handle));assertThrows(CancellationException.class,queued::get);
            old.listener().onToken("{\"displayText\":\"残片");old.listener().onError(new IllegalStateException("fake"));assertThrows(ExecutionException.class,first::get);old.complete();
            assertTrue(registry.read(s->s.allMemories().isEmpty()).get());assertTrue(registry.read(s->s.transcript("daily",true).isEmpty()).get());
            var normal=send(daily,"我希望回复简短一些");var fresh=client.take();fresh.complete();normal.get();assertEquals(1,registry.read(s->s.memories("").size()).get());
        }
    }
    @Test void forgettingInvalidatesAnInflightReplyBuiltFromOldMemory()throws Exception{
        Client client=new Client();try(var registry=new Conversations(temp,()->client)){
            send(registry.daily(),"记住：称呼=小林").get();var response=send(registry.daily(),"下午好");var old=client.take();
            registry.change(ConversationStore::clearMemories).get();old.complete();assertThrows(CancellationException.class,response::get);
            assertTrue(registry.read(s->s.transcript("daily",true).isEmpty()).get());
        }
    }
    @Test void automaticExtractionRespectsOptOutAndRejectsQuotesTemporaryStatesAndCredentials(){
        try(var s=new ConversationStore(temp)){
            assertTrue(AutomaticMemory.enabled(s));
            s.putSetting("auto-memory","false");
            learn(s,"以后叫我小林");
            assertTrue(s.memories("").isEmpty());
            s.putSetting("auto-memory","true");
            for(String value:List.of("他说“以后叫我小林”","假设我喜欢简短回答","我希望回复今天简短一些"))learn(s,value);assertTrue(s.memories("").isEmpty());
            learn(s,"以后叫我小林");assertEquals("称呼",s.memories("").getFirst().key());
            assertThrows(IllegalArgumentException.class,()->MemoryRules.execute(s,"","记住：api key=sk-synthetic123456789000","source"));
        }
    }
    private static void learn(ConversationStore store,String input) {
        String id=java.util.UUID.randomUUID().toString();
        store.begin("daily",id,input);
        var turn=store.finish(id,"{}","收到","","NEUTRAL",store.version(),true,List.of());
        store.learn(turn,"");
    }

    @Test void onlySelectedRepliesFromTheReopenedConversationGuideTheNextRequest() throws Exception {
        var client = new Client();
        String marker = "前两次接话相似";
        try (var registry = new Conversations(temp, () -> client)) {
            for (String detail : List.of("有两盆。", "都开了花。")) {
                var result = send(registry.daily(), "花架呢？");
                var call = client.take();
                assertFalse(call.request().getMessages().getFirst().getContent().contains(marker));
                call.listener().onToken("""
                        {"displayText":"青雀，%s","speechText":"%s","dominantEmotion":"NEUTRAL"}
                        """.formatted(detail, detail));
                call.listener().onComplete();
                assertEquals("青雀，" + detail, result.get().getDisplayText());
            }
        }
        try (var registry = new Conversations(temp, () -> client)) {
            // Archived excerpts in a user-role material block are not assistant turns.
            try (var temporary = registry.temporary()) {
                for (var other : List.of(temporary, registry.create("").get())) {
                    var next = send(other, "花架呢？");
                    var call = client.take();
                    var messages = call.request().getMessages();
                    assertFalse(messages.getFirst().getContent().contains(marker));
                    assertTrue(messages.stream().noneMatch(m -> m.getRole() == AiChatRole.ASSISTANT));
                    if (other != temporary) {
                        assertTrue(messages.stream().anyMatch(m -> m.getRole() == AiChatRole.USER
                                && m.getContent().contains("青雀")));
                    }
                    call.complete();
                    next.get();
                }
            }
            var result = send(registry.daily(), "花架在什么地方？");
            var call = client.take();
            var messages = call.request().getMessages();
            assertTrue(messages.getFirst().getContent().contains(marker));
            assertFalse(messages.getFirst().getContent().contains("青雀"));
            assertEquals(2, messages.stream().filter(m -> m.getRole() == AiChatRole.ASSISTANT).count());
            assertTrue(messages.stream().skip(1).noneMatch(m -> m.getContent().contains(marker)));
            call.complete();
            result.get();
            assertTrue(registry.read(s -> s.historySearch("", marker).isEmpty()).get());
            assertTrue(registry.read(s -> s.memories("").isEmpty()).get());
            assertTrue(client.calls.isEmpty());
        }
    }

    @Test void newConversationsArchiveAndTemporaryChatsNeverTouchDurableMemory()throws Exception{
        Client client=new Client();try(var registry=new Conversations(temp,()->client)){
            var daily=registry.daily();var first=send(daily,"日常输入");client.take().complete();first.get();daily.newConversation().get();assertTrue(daily.snapshot().get().exchanges().isEmpty());assertEquals(2,registry.sessions().get().size());
            try(var temporary=registry.temporary()){
                var result=send(temporary,"临时输入");var call=client.take();assertFalse(call.request().getMessages().stream().map(app.ai.AiChatMessage::getContent).collect(java.util.stream.Collectors.joining("\n")).contains("日常输入"));call.complete();result.get();
            }
            assertTrue(registry.read(s->s.historySearch("","临时输入").isEmpty()).get());
        }
    }
    @Test void olderViewDraftCannotOverwriteANewerEditDuringShutdown()throws Exception{
        try(var registry=new Conversations(temp,()->new Client())){
            ChatService daily=registry.daily();long old=ChatService.draftStamp(),fresh=ChatService.draftStamp();
            daily.saveDraft("新草稿",fresh);daily.saveDraft("旧窗口内容",old);
            assertEquals("新草稿",daily.snapshot().get().session().draft());
        }
        try(var store=new ConversationStore(temp)){assertEquals("新草稿",store.session("daily").draft());}
    }
    @Test void automaticMemoryFailureDoesNotReclassifyACompletedReply()throws Exception{
        Client client=new Client();try(var registry=new Conversations(temp,()->client)){
            registry.change(s->s.putSetting("auto-memory","true")).get();
            var result=send(registry.daily(),"以后叫我password=example");client.take().complete();assertEquals("合成回答",result.get().getDisplayText());
            assertTrue(registry.read(s->s.memories("").isEmpty()).get());assertEquals("completed",registry.daily().snapshot().get().exchanges().getFirst().state());
        }
    }

    @Test void shutdownDrainsQueuedSessionSelectionWrites()throws Exception{
        var registry=new Conversations(temp,()->new Client());
        String last=registry.create("/synthetic/project").get().conversationId();
        for(int i=0;i<40;i++)registry.active(i==39?last:"daily");
        registry.close();
        try(var store=new ConversationStore(temp)){assertEquals(last,store.setting("active-session","daily"));}
    }

}
