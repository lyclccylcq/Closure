package app.service;

import app.memory.*;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.util.concurrent.CopyOnWriteArrayList;
import app.ai.AiChatMessage;
import app.ai.AiChatRequest;
import app.ai.AiChatRole;
import app.ai.AiModelClient;
import app.ai.AiModelConfig;
import app.ai.AiStreamCall;
import app.ai.AiStreamListener;
import app.ai.OpenAiCompatibleChatClient;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Owns one conversation independently of chat windows and provider-side session IDs. */
public class ChatService implements AutoCloseable {
    public static final String LOCAL_DIALOGUE_MARKER="CLOSURE_DIALOGUE_V2";
    private static final int MAX_RESPONSE_CHARS=256_000;
    private static final String RUNTIME_CAPABILITIES="""

            当前会话能力：
            - 可以使用本次提供的近期完整对话；较早内容可能已省略，不要编造缺失的前文。
            - 对话只在本次应用运行期间保留，重启后清空；当前没有长期记忆、保存偏好或删除磁盘数据的工具。
            - 当前聊天没有文件操作、执行命令、联网查询或其他行动工具；不要声称已完成这些操作。
            """;

    private final Supplier<ConversationStore> storageFactory;
    private final ConversationStore.Session session;
    private ConversationStore store;
    private RuntimeException storageFailure;
    private final List<Consumer<ConversationStore.Exchange>> observers=new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> shutdown=new CompletableFuture<>();
    private final String ephemeralId="temporary-"+UUID.randomUUID();
    private final AiModelClient aiClient;
    private final String systemPrompt;
    private final PromptEnvironmentContext environmentContext=new PromptEnvironmentContext();
    private final AssistantReplyParser replyParser=new AssistantReplyParser();
    private final ConversationHistory history=new ConversationHistory();
    private final AtomicBoolean closed=new AtomicBoolean();
    private final AtomicLong nextId=new AtomicLong();
    private final Deque<Request> queue=new ArrayDeque<>();
    private final ExecutorService events=Executors.newSingleThreadExecutor(command -> {
        Thread thread=new Thread(command,"chat-conversation");
        thread.setDaemon(true);
        return thread;
    });
    // Only the events thread mutates the queue, active request and reply buffers.
    private Request active;

    public ChatService(){
        this(createAiClient());
    }

    public ChatService(AiModelClient aiClient){ this(aiClient,null,null); }

    public ChatService(AiModelClient aiClient,Supplier<ConversationStore> storageFactory,ConversationStore.Session session){
        this.aiClient=aiClient;
        this.storageFactory=storageFactory;
        this.session=session;
        systemPrompt=loadPrompt("/prompts/closure-role-card.zh-CN.txt") + "\n\n"
                + loadPrompt("/prompts/closure-system-prompt.txt");
        System.out.println(LOCAL_DIALOGUE_MARKER + " role=reviewed context=12-pairs memory="+(session==null?"process-local":"local-sqlite"));
        if(session!=null) post(() -> {
            // Only the store creates sessions. A delayed view must never recreate a deleted row.
            try { store=storageFactory.get();store.session(session.id());loadHistory(); }
            catch(RuntimeException failure) { storageFailure=failure; }
        });
    }

    private enum State { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED }

    public final class Request implements AutoCloseable {
        private final long id=nextId.incrementAndGet();
        private final String reference=UUID.randomUUID().toString();
        private final String input;
        private boolean persisted,local,learn;
        private long memoryVersion;
        private List<String> usedMemories=List.of();
        public String reference(){ return reference; }
        private final ChatStreamListener listener;
        private final AtomicReference<State> state=new AtomicReference<>(State.QUEUED);
        private final StringBuilder raw=new StringBuilder();
        private AiStreamCall transport=AiStreamCall.NONE;
        private boolean notified;

        private Request(String input,ChatStreamListener listener){
            this.input=input;
            this.listener=listener;
        }

        public boolean isDone(){
            State current=state.get();
            return current!=State.QUEUED && current!=State.RUNNING;
        }

        public void cancel(){
            if(markCancelled()) post(() -> cancelInLoop(List.of(this)));
        }

        private boolean markCancelled(){
            State previous;
            do{
                previous=state.get();
                if(previous!=State.QUEUED && previous!=State.RUNNING) return false;
            }while(!state.compareAndSet(previous,State.CANCELLED));
            return true;
        }

        @Override public void close(){ cancel(); }
    }

    public Request streamReply(String input,ChatStreamListener listener){
        Objects.requireNonNull(input,"input");
        Objects.requireNonNull(listener,"listener");
        if(input.isBlank()) throw new IllegalArgumentException("输入不能为空");
        Request request=new Request(input,listener);
        if(closed.get()){
            request.state.set(State.FAILED);
            notifyError(request,new IllegalStateException("通讯会话已关闭"));
            return request;
        }
        if(!post(() -> {
            if(closed.get()){
                request.state.set(State.CANCELLED);
                notifyError(request,new CancellationException("通讯会话已关闭"));
                return;
            }
            try {
                if(storageFailure!=null)throw storageFailure;
                if(store!=null){store.begin(session.id(),request.reference,input);request.persisted=true;}
            }catch(RuntimeException failure){request.state.set(State.FAILED);notifyError(request,failure);return;}
            queue.addLast(request);
            startNext();
        })){
            request.state.set(State.FAILED);
            notifyError(request,new IllegalStateException("通讯会话已关闭"));
        }
        return request;
    }

    public List<ConversationHistory.Turn> completedTurns(){
        return history.completedTurns();
    }

    public void cancelReplies(Collection<Request> requests){
        List<Request> pending=List.copyOf(requests);
        if(!pending.isEmpty()){
            post(() -> cancelInLoop(pending.stream().filter(Request::markCancelled).toList()));
        }
    }

    public CompletableFuture<Void> newConversation(){
        CompletableFuture<Void> result=new CompletableFuture<>();
        if(closed.get() || !post(() -> {
            cancelAllInLoop();
            try { if(store!=null)store.archive(session.id());history.clear();publish(null);result.complete(null); }
            catch(RuntimeException failure){result.completeExceptionally(failure);}
        })){
            result.completeExceptionally(new IllegalStateException("通讯会话已关闭"));
        }
        return result;
    }

    private void startNext(){
        if(active!=null || closed.get()) return;
        while(!queue.isEmpty()){
            Request next=queue.removeFirst();
            if(!next.state.compareAndSet(State.QUEUED,State.RUNNING)){
                notifyError(next,new CancellationException("已停止回复"));
                continue;
            }
            active=next;
            notifySafely(next.listener::onStarted);
            if(store!=null){
                try {
                    String local=store.executeCommand(session.id(),next.input,next.reference);
                    if(local!=null){next.local=true;next.memoryVersion=store.version();next.raw.append(localJson(local));complete(next);continue;}
                }catch(RuntimeException failure){fail(next,failure);return;}
            }
            if(aiClient==null){
                fail(next,new IllegalStateException("通讯模块还没接上，请检查本地 AI 配置。"));
                return;
            }
            List<AiChatMessage> previous=history.requestMessages();
            List<AiChatMessage> messages=new ArrayList<>();
            messages.add(AiChatMessage.system(systemPrompt + RUNTIME_CAPABILITIES
                    + environmentContext.currentContextPrompt()));
            messages.addAll(previous);
            messages.add(AiChatMessage.user(next.input));
            int remainingBytes = Integer.MAX_VALUE;
            if(store!=null){
                try {
                    String capabilities="\n当前会话能力：本机保存当前会话；可使用附带的有来源记忆与历史摘录，片段不等于全部前文。明确记忆命令支持“记住：内容”“记住项目：内容”“更正记忆：名称=新内容”“忘掉：名称”。只有应用事务完成才确认已保存或删除。没有通用联网、文件操作或命令执行工具。\n";
                    next.learn=AutomaticMemory.enabled(store) && AutomaticMemory.suitable(next.input);
                    if(next.learn) capabilities+=AutomaticMemory.INSTRUCTIONS;
                    var context=ContextBuilder.build(store,session.id(),systemPrompt+capabilities+environmentContext.currentContextPrompt(),next.input);
                    messages=new ArrayList<>(context.messages());next.usedMemories=context.memories();next.memoryVersion=context.version();
                    remainingBytes = context.remainingBytes();
                }catch(RuntimeException failure){fail(next,failure);return;}
            }
            ChatCadence.guide(messages, remainingBytes);
            // Rebuild from committed context, so cancelled turns cannot alter the policy.
            ChatReasoningPolicy policy=new ChatReasoningPolicy();
            for(AiChatMessage message:previous){
                if(message.getRole()==AiChatRole.USER) policy.effortFor(message.getContent());
            }
            AiChatRequest request=new AiChatRequest(messages,null,0.8)
                    .withReasoningEffort(policy.effortFor(next.input));
            try{
                if(next.state.get()!=State.RUNNING){
                    cancelInLoop(List.of(next));
                    return;
                }
                next.transport=Objects.requireNonNull(aiClient.streamChatCancellable(request,new AiStreamListener(){
                    @Override public void onToken(String token){ post(() -> token(next,token)); }
                    @Override public void onComplete(){ post(() -> complete(next)); }
                    @Override public void onError(Throwable error){ post(() -> fail(next,error)); }
                }),"transport");
                if(next.state.get()==State.CANCELLED) cancelTransport(next);
            }catch(RuntimeException error){
                fail(next,error);
            }
            return;
        }
    }

    private void token(Request request,String token){
        if(active!=request || request.state.get()!=State.RUNNING || closed.get()) return;
        if(token==null || token.isEmpty()) return;
        if((long)request.raw.length()+token.length()>MAX_RESPONSE_CHARS){
            fail(request,new IllegalArgumentException("模型回复过长，已停止接收"));
            return;
        }
        request.raw.append(token);
        notifySafely(() -> request.listener.onToken(token));
    }

    private void complete(Request request){
        if(active!=request || request.state.get()!=State.RUNNING || closed.get()) return;
        AssistantReplyParser.StructuredReply parsed;
        try{
            parsed=replyParser.parseStructured(request.raw.toString(),request.learn);
        }catch(RuntimeException invalid){
            fail(request,invalid);
            return;
        }
        if(!request.state.compareAndSet(State.RUNNING,State.COMPLETED)) return;
        ConversationStore.Exchange committed=null;
        try {
            if(store!=null){
                synchronized(store){
                    committed=store.finish(request.reference,parsed.json(),parsed.reply().getDisplayText(),
                            parsed.reply().getSpeechText(),parsed.reply().getDominantEmotion().name(),
                            request.memoryVersion,!request.local,request.usedMemories);
                    if(request.learn && committed.eligible()){
                        try { store.learn(committed,parsed.hints()); }
                        catch(RuntimeException ignored){ System.out.println("CLOSURE_MEMORY_AUTOMATIC_SKIPPED"); }
                    }
                }
            }
            history.commit(new ConversationHistory.Turn(request.id,request.input,parsed.json(),parsed.reply()));
        }catch(RuntimeException failure){request.state.set(State.FAILED);terminal(request,"failed");notifyError(request,failure);active=null;post(this::startNext);return;}
        request.notified=true;
        notifySafely(() -> request.listener.onComplete(parsed.reply()));
        if(committed!=null)publish(committed);
        active=null;
        post(this::startNext);
    }

    private void fail(Request request,Throwable error){
        if(active!=request || !request.state.compareAndSet(State.RUNNING,State.FAILED)) return;
        cancelTransport(request);
        terminal(request,"failed");
        notifyError(request,error==null ? new IllegalStateException("模型连接失败") : error);
        active=null;
        post(this::startNext);
    }

    private void cancelInLoop(List<Request> requests){
        for(Request request:requests){
            cancelTransport(request);
            queue.remove(request);
            if(active==request) active=null;
            terminal(request,"cancelled");
            notifyError(request,new CancellationException("已停止回复"));
        }
        post(this::startNext);
    }

    private void cancelAllInLoop(){
        List<Request> pending=new ArrayList<>(queue);
        if(active!=null) pending.addFirst(active);
        queue.clear();
        active=null;
        for(Request request:pending){
            request.state.set(State.CANCELLED);
            cancelTransport(request);
            terminal(request,"cancelled");
            notifyError(request,new CancellationException("已停止回复"));
        }
    }

    private void cancelTransport(Request request){
        notifySafely(request.transport::cancel);
    }

    private void notifyError(Request request,Throwable error){
        if(request.notified) return;
        request.notified=true;
        notifySafely(() -> request.listener.onError(error));
    }

    private static void notifySafely(Runnable callback){
        try{
            callback.run();
        }catch(RuntimeException failure){
            System.out.println("聊天回调失败：" + failure.getClass().getSimpleName());
        }
    }

    private boolean post(Runnable event){
        try{
            events.execute(event);
            return true;
        }catch(RejectedExecutionException ignored){
            // Closing has cancelled owned requests; discard stale provider callbacks.
            return false;
        }
    }

    @Override public void close(){
        if(!closed.compareAndSet(false,true)) return;
        post(() -> {
            cancelAllInLoop();
            try{
                if(aiClient!=null) aiClient.close();
            }finally{
                events.shutdown();shutdown.complete(null);
            }
        });
    }

    public boolean persistent(){return session!=null;}
    public String project(){return session==null?"":session.project();}
    public String conversationId(){return session==null?ephemeralId:session.id();}
    public CompletableFuture<Void> shutdown(){close();return shutdown.copy();}
    public Runnable observe(Consumer<ConversationStore.Exchange> observer){observers.add(observer);return ()->observers.remove(observer);}
    private void publish(ConversationStore.Exchange exchange){for(var observer:observers)notifySafely(()->observer.accept(exchange));}
    private void terminal(Request request,String state){if(store!=null&&request.persisted)try{store.terminal(request.reference,state);}catch(RuntimeException ignored){/* Next open recovers pending rows as interrupted. */}}
    private void loadHistory(){
        history.clear();
        for(var e:store.transcript(session.id(),true)){
            var reply=new app.chat.model.AssistantReply(e.display(),e.speech(),app.voice.model.SpeechEmotion.valueOf(e.emotion()));
            history.commit(new ConversationHistory.Turn(e.sequence(),e.user(),e.json(),reply));
        }
    }
    public record Snapshot(ConversationStore.Session session,List<ConversationStore.Exchange> exchanges){}
    public CompletableFuture<Snapshot> snapshot(){
        CompletableFuture<Snapshot> result=new CompletableFuture<>();
        if(!post(()->{try{if(storageFailure!=null)throw storageFailure;result.complete(new Snapshot(store.session(session.id()),store.transcript(session.id(),false)));}catch(RuntimeException failure){result.completeExceptionally(failure);}}))result.completeExceptionally(new IllegalStateException("会话已关闭"));
        return result;
    }
    private static final AtomicLong draftClock=new AtomicLong();
    private volatile long clearedThrough;
    public void draftsCleared(long stamp) { clearedThrough=stamp; }
    public long draftsClearedThrough() { return clearedThrough; }
    public static long draftStamp(){return draftClock.updateAndGet(old->Math.max(old+1,System.currentTimeMillis()));}
    public void saveDraft(String value){saveDraft(value,draftStamp());}
    public void saveDraft(String value,long stamp){if(session!=null)post(()->{try{if(store!=null)store.draft(session.id(),value,stamp);}catch(RuntimeException failure){storageFailure=failure;}});}
    public void refreshFromStore(){if(session!=null)post(()->{cancelAllInLoop();try{loadHistory();publish(null);}catch(RuntimeException failure){storageFailure=failure;publish(null);}});}
    private static String localJson(String text){
        String value=text.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r");
        return "{\"displayText\":\""+value+"\",\"speechText\":\""+value+"\",\"dominantEmotion\":\"NEUTRAL\"}";
    }

    private static AiModelClient createAiClient(){
        try{
            return new OpenAiCompatibleChatClient(AiModelConfig.fromEnvironment());
        }catch(RuntimeException invalid){
            System.out.println("AI 配置不可用；当前不调用模型。");
            return null;
        }
    }

    private static String loadPrompt(String path){
        try(InputStream stream=ChatService.class.getResourceAsStream(path)){
            if(stream==null) throw new IllegalStateException("缺少对话资源：" + path);
            String text=new String(stream.readAllBytes(),StandardCharsets.UTF_8).strip();
            if(text.isBlank()) throw new IllegalStateException("对话资源为空：" + path);
            return text;
        }catch(IOException error){
            throw new IllegalStateException("读取对话资源失败：" + path,error);
        }
    }
}
