package app.service;

import app.ai.*;
import app.chat.model.AssistantReply;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ChatServiceTest {
    static final String JSON="{\"displayText\":\"已接收这条合成测试输入。\",\"speechText\":\"已接收测试输入。\",\"dominantEmotion\":\"NEUTRAL\"}";

    static final class Outcome implements ChatStreamListener {
        final CompletableFuture<AssistantReply> result=new CompletableFuture<>();
        final AtomicInteger completed=new AtomicInteger();
        final AtomicInteger errors=new AtomicInteger();
        final StringBuilder tokens=new StringBuilder();
        @Override public void onToken(String token){ tokens.append(token); }
        @Override public void onComplete(AssistantReply reply){ completed.incrementAndGet(); result.complete(reply); }
        @Override public void onError(Throwable error){ errors.incrementAndGet(); result.completeExceptionally(error); }
        AssistantReply success() throws Exception { return result.get(5,TimeUnit.SECONDS); }
        Throwable failure() throws Exception {
            try{
                success();
                return fail("Expected a failed request");
            }catch(ExecutionException failure){
                return failure.getCause();
            }catch(CancellationException cancelled){
                return cancelled;
            }
        }
    }

    static final class ManualClient implements AiModelClient {
        record Call(AiChatRequest request,AiStreamListener listener,AtomicBoolean cancelled) {
            void complete(){ listener.onToken(JSON); listener.onComplete(); }
        }
        final BlockingQueue<Call> calls=new LinkedBlockingQueue<>();
        final CompletableFuture<Void> closed=new CompletableFuture<>();
        @Override public void streamChat(AiChatRequest request,AiStreamListener listener){ streamChatCancellable(request,listener); }
        @Override public AiStreamCall streamChatCancellable(AiChatRequest request,AiStreamListener listener){
            AtomicBoolean cancelled=new AtomicBoolean();
            calls.add(new Call(request,listener,cancelled));
            return () -> cancelled.set(true);
        }
        Call take() throws Exception {
            Call call=calls.poll(5,TimeUnit.SECONDS);
            assertNotNull(call);
            return call;
        }
        @Override public void close(){ closed.complete(null); }
    }

    @Test
    void actualRequestUsesTheReviewedCardSeparateContractAndNoInventedGreeting() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var outcome=new Outcome();
            service.streamReply("这是合成的首条输入。",outcome);
            var request=client.take().request();
            String card=Files.readString(Path.of("docs/character/closure-role-card.zh-CN.txt")).strip();
            String bundled=new String(ChatService.class.getResourceAsStream("/prompts/closure-role-card.zh-CN.txt").readAllBytes(),StandardCharsets.UTF_8).strip();
            assertEquals(card,bundled);
            assertEquals(List.of(AiChatRole.SYSTEM,AiChatRole.USER),request.getMessages().stream().map(AiChatMessage::getRole).toList());
            String system=request.getMessages().getFirst().getContent();
            try(var resource=ChatService.class.getResourceAsStream("/prompts/closure-system-prompt.txt")){
                assertNotNull(resource);
                String prompt=new String(resource.readAllBytes(),StandardCharsets.UTF_8).strip();
                String shipped=card+"\n\n"+prompt;
                assertTrue(system.startsWith(shipped));
                assertTrue(system.substring(shipped.length()).stripLeading().startsWith("当前会话能力："));
            }
            assertTrue(system.contains("当前日期"));
            assertTrue(system.contains("重启后清空"));
            assertEquals("这是合成的首条输入。",request.getMessages().getLast().getContent());
        }
    }

    private static void finish(ManualClient.Call call, String display, String speech, String emotion) {
        call.listener().onToken("""
                {"displayText":"%s","speechText":"%s","dominantEmotion":"%s"}
                """.formatted(display, speech, emotion));
        call.listener().onComplete();
    }

    @Test void sixSyntheticConversationsUseOneContractAndNoScriptedAnswers() throws Exception {
        record Scene(String name, String input, String display, String speech, String emotion) { }
        var scenes = List.of(
                new Scene("日常", "橘猫又坐在我刚拆的快递箱里了。",
                        "箱子一打开就有住户了。",
                        "箱子一打开就有住户了。", "NEUTRAL"),
                new Scene("工作", "导入了 12 个文件，只显示 11 个。给我一个检查方向。",
                        "先核对导入日志中的文件名。把入口处的 12 个名字和列表中的 11 个对照，找出缺少的那一项。",
                        "先对照导入的 12 个文件名和显示的 11 个，看看缺了哪一个。", "NEUTRAL"),
                new Scene("好奇", "我捡到一个没装电池的旧八音盒，居然还能响。",
                        "拧几下发条就能响完一曲，还是得一直摇着手柄呢？",
                        "拧几下发条就能响完一曲，还是得一直摇着手柄呢？", "QUESTION"),
                new Scene("无奈", "补丁又把旧开关加回来了，已经第三次了。",
                        "这开关还真舍不得下班。先看看哪次合并把它带回来的吧。",
                        "这开关还真舍不得下班。先看看哪次合并把它带回来的吧。", "TEASING"),
                new Scene("关心", "今天很累，我想先歇会儿，不用帮我排计划。",
                        "好，歇一会儿吧。想聊的时候我在。",
                        "好，歇一会儿吧。想聊的时候我在。", "NEUTRAL"),
                new Scene("得意", "照咱们刚才想的，我去掉了重复加载，启动从 12 秒降到 3 秒了！",
                        "从 12 秒压到 3 秒！你揪出的那次重复加载，果然是个大头。",
                        "从 12 秒压到 3 秒！你揪出的那次重复加载，果然是个大头。", "CHEERFUL"));
        for (var scene : scenes) {
            var client = new ManualClient();
            try (var service = new ChatService(client)) {
                var outcome = new Outcome();
                service.streamReply(scene.input(), outcome);
                var call = client.take();
                var messages = call.request().getMessages();
                var system = messages.getFirst().getContent();
                assertEquals(scene.input(), messages.getLast().getContent());
                assertFalse(system.contains(scene.display()));
                assertFalse(system.contains(scene.speech()));
                assertTrue(system.contains("说话的分寸"));
                var style = system.substring(system.indexOf("说话的分寸"), system.indexOf("现实信息的来源"));
                assertTrue(style.contains("- " + scene.name()), scene.name());
                assertTrue(system.contains("称呼按用户最新确认的写法逐字沿用"));
                assertFalse(system.contains(ChatCadence.HINT));
                for (var word : List.of("displayText", "speechText", "dominantEmotion",
                        "NEUTRAL", "QUESTION", "CHEERFUL", "TEASING", "SERIOUS")) {
                    assertTrue(system.contains(word));
                }
                finish(call, scene.display(), scene.speech(), scene.emotion());
                var reply = outcome.success();
                assertEquals(scene.display(), reply.getDisplayText());
                assertEquals(scene.speech(), reply.getSpeechText());
                assertEquals(scene.emotion(), reply.getDominantEmotion().name());
                assertTrue(client.calls.isEmpty());
            }
        }
    }

    @Test void repeatedVisibleRepliesPromptOnceAndIgnoreFailedOrCancelledTurns() throws Exception {
        var client = new ManualClient();
        try (var service = new ChatService(client)) {
            var a = new Outcome();
            service.streamReply("第一组呢？", a);
            finish(client.take(), "雨燕，第一组有五个。", "数到了五个。", "NEUTRAL");
            a.success();

            var failed = new Outcome();
            service.streamReply("失败的输入", failed);
            var lost = client.take();
            lost.listener().onToken("{\"displayText\":\"雨燕，还有");
            lost.listener().onError(new IllegalStateException("synthetic"));
            assertInstanceOf(IllegalStateException.class, failed.failure());
            var cancelled = new Outcome();
            var handle = service.streamReply("放弃的输入", cancelled);
            var old = client.take();
            service.cancelReplies(List.of(handle));
            assertInstanceOf(CancellationException.class, cancelled.failure());
            finish(old, "雨燕，过时了。", "过时了。", "NEUTRAL");

            var b = new Outcome();
            service.streamReply("第二组呢？", b);
            var second = client.take();
            assertFalse(second.request().getMessages().getFirst().getContent().contains(ChatCadence.HINT));
            finish(second, "雨燕！第二组有三个。", "还有三个。", "NEUTRAL");
            b.success();

            var c = new Outcome();
            service.streamReply("这次叫我雨燕，只报总数。", c);
            var third = client.take();
            var messages = third.request().getMessages();
            var system = messages.getFirst().getContent();
            assertEquals(6, messages.size());
            assertTrue(system.endsWith(ChatCadence.HINT));
            assertEquals(system.indexOf(ChatCadence.HINT), system.lastIndexOf(ChatCadence.HINT));
            assertFalse(system.contains("雨燕"));
            assertEquals("雨燕，第一组有五个。", messages.get(2).getContent());
            assertEquals("雨燕！第二组有三个。", messages.get(4).getContent());
            assertEquals("这次叫我雨燕，只报总数。", messages.getLast().getContent());
            finish(third, "一共八个，雨燕。", "一共八个，雨燕。", "NEUTRAL");
            assertEquals("一共八个，雨燕。", c.success().getDisplayText());

            var d = new Outcome();
            service.streamReply("下一组", d);
            var fourth = client.take();
            assertFalse(fourth.request().getMessages().getFirst().getContent().contains(ChatCadence.HINT));
            fourth.complete();
            d.success();
            assertEquals(4, service.completedTurns().size());
            assertTrue(client.calls.isEmpty());
        }
    }

    @Test
    void queuedRequestIsBuiltAfterCommitAndContainsTheVisibleReplyOnlyOnce() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var a=new Outcome(); var b=new Outcome();
            service.streamReply("备份文件叫 kite.json。",a);
            var first=client.take();
            service.streamReply("刚才选了什么名字？",b);
            assertNull(client.calls.poll(100,TimeUnit.MILLISECONDS));
            first.complete();
            a.success();
            var second=client.take();
            var messages=second.request().getMessages();
            assertEquals(List.of(AiChatRole.SYSTEM,AiChatRole.USER,AiChatRole.ASSISTANT,AiChatRole.USER),messages.stream().map(AiChatMessage::getRole).toList());
            assertEquals("备份文件叫 kite.json。",messages.get(1).getContent());
            assertEquals("已接收这条合成测试输入。",messages.get(2).getContent());
            assertFalse(messages.get(2).getContent().contains("speechText"));
            assertFalse(messages.get(2).getContent().contains("dominantEmotion"));
            assertEquals("刚才选了什么名字？",messages.get(3).getContent());
            second.complete();
            b.success();
            assertEquals(2,service.completedTurns().size());
        }
    }

    @Test
    void transportFailureDoesNotCommitPartialMessagesAndRetryCommitsOnlySuccess() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var failed=new Outcome();
            service.streamReply("合成输入。",failed);
            var first=client.take();
            first.listener().onToken("{\"displayText\":\"只有半截");
            first.listener().onError(new IllegalStateException("合成断流"));
            assertInstanceOf(IllegalStateException.class,failed.failure());
            assertTrue(service.completedTurns().isEmpty());
            var retry=new Outcome();
            service.streamReply("合成输入。",retry);
            var next=client.take();
            assertEquals(2,next.request().getMessages().size());
            next.complete();
            retry.success();
            assertEquals(1,service.completedTurns().size());
            assertEquals(0,failed.completed.get());
        }
    }

    @Test
    void completionWithIncompleteJsonIsAnErrorAndNotHistory() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var failed=new Outcome();
            service.streamReply("合成输入。",failed);
            var call=client.take();
            call.listener().onToken(JSON.substring(0,JSON.length()-1));
            call.listener().onComplete();
            assertInstanceOf(IllegalArgumentException.class,failed.failure());
            assertTrue(service.completedTurns().isEmpty());
        }
    }

    @Test
    void batchCancellationStopsTransportAndDiscardsAllLateEvents() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var a=new Outcome(); var b=new Outcome();
            var request=service.streamReply("第一条待取消。",a);
            var old=client.take();
            var queued=service.streamReply("排队后也取消。",b);
            service.cancelReplies(List.of(request,queued));
            assertInstanceOf(CancellationException.class,a.failure());
            assertInstanceOf(CancellationException.class,b.failure());
            assertTrue(old.cancelled().get());
            var c=new Outcome();
            service.streamReply("全新输入。",c);
            var fresh=client.take();
            assertEquals("全新输入。",fresh.request().getMessages().getLast().getContent());
            assertEquals(2,fresh.request().getMessages().size());
            old.listener().onToken(JSON);
            old.listener().onComplete();
            old.listener().onError(new IllegalStateException("迟到的错误"));
            fresh.complete();
            c.success();
            assertEquals(1,service.completedTurns().size());
            assertEquals("全新输入。",service.completedTurns().getFirst().userText());
            assertEquals(0,a.completed.get());
            assertEquals(1,a.errors.get());
            assertEquals("",a.tokens.toString());
        }
    }

    @Test
    void cancellingOneRequestAllowsTheQueuedReplyToStart() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var first=new Outcome();
            var next=new Outcome();
            var request=service.streamReply("当前要取消。",first);
            var old=client.take();
            service.streamReply("排队继续。",next);
            request.cancel();
            assertInstanceOf(CancellationException.class,first.failure());
            assertTrue(old.cancelled().get());

            var queued=client.take();
            assertEquals("排队继续。",queued.request().getMessages().getLast().getContent());
            queued.complete();
            next.success();
            assertEquals(List.of("排队继续。"),service.completedTurns().stream()
                    .map(ConversationHistory.Turn::userText).toList());
        }
    }

    @Test
    void explicitNewConversationClearsHistoryAndCancelsPendingCalls() throws Exception {
        var client=new ManualClient();
        try(var service=new ChatService(client)){
            var done=new Outcome();
            service.streamReply("已完成的旧轮次。",done);
            client.take().complete(); done.success();
            var pending=new Outcome();
            service.streamReply("未完成的旧轮次。",pending);
            var old=client.take();
            service.newConversation().get(5,TimeUnit.SECONDS);
            assertInstanceOf(CancellationException.class,pending.failure());
            assertTrue(service.completedTurns().isEmpty());
            old.complete();
            var fresh=new Outcome();
            service.streamReply("新会话第一条。",fresh);
            var next=client.take();
            assertEquals(2,next.request().getMessages().size());
            next.complete(); fresh.success();
            assertEquals(1,service.completedTurns().size());
        }
    }

    @Test
    void closeCancelsActiveAndQueuedRequestsAndRejectsFurtherInput() throws Exception {
        var client=new ManualClient();
        var service=new ChatService(client);
        var a=new Outcome(); var b=new Outcome();
        service.streamReply("活动请求。",a);
        var call=client.take();
        service.streamReply("排队请求。",b);
        service.close();
        assertInstanceOf(CancellationException.class,a.failure());
        assertInstanceOf(CancellationException.class,b.failure());
        client.closed.get(5,TimeUnit.SECONDS);
        assertTrue(call.cancelled().get());
        var rejected=new Outcome();
        service.streamReply("关闭之后。",rejected);
        assertInstanceOf(IllegalStateException.class,rejected.failure());
        assertThrows(ExecutionException.class,()->service.newConversation().get(5,TimeUnit.SECONDS));
    }

    @Test
    void synchronousFakeCallbacksStillProduceOrderedBoundedContext() throws Exception {
        var requests=new CopyOnWriteArrayList<AiChatRequest>();
        AiModelClient immediate=(request,listener)->{
            requests.add(request);
            listener.onToken(JSON);
            listener.onComplete();
            listener.onComplete(); // A duplicate terminal callback cannot commit twice.
        };
        try(var service=new ChatService(immediate)){
            for(int i=0;i<20;i++){
                var result=new Outcome();
                service.streamReply("合成轮次"+i,result);
                result.success();
            }
            assertEquals(20,service.completedTurns().size());
            assertEquals(26,requests.getLast().getMessages().size());
            assertEquals("合成轮次7",requests.getLast().getMessages().get(1).getContent());
        }
    }

    @Test
    void unavailableClientNeverPretendsToRememberAnOfflineReply() throws Exception {
        try(var service=new ChatService(null)){
            var result=new Outcome();
            service.streamReply("合成输入。",result);
            assertInstanceOf(IllegalStateException.class,result.failure());
            assertTrue(service.completedTurns().isEmpty());
        }
    }
}
