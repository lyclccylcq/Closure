package app.memory;

import app.ai.AiModelClient;
import app.ai.AiModelConfig;
import app.ai.OpenAiCompatibleChatClient;
import app.service.ChatService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;

/** One application registry; windows borrow services and never own their lifetime. */
public final class Conversations implements AutoCloseable {
    private static volatile Conversations application;
    private final Path directory;
    private final Supplier<AiModelClient> clients;
    private final Map<String,ChatService> services=new ConcurrentHashMap<>();
    private final ExecutorService io=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"conversation-storage");t.setDaemon(true);return t;});
    private ConversationStore storage;
    private volatile boolean closed,closing;

    public Conversations(Path directory,Supplier<AiModelClient> clients) { this.directory=directory;this.clients=clients; }
    public static synchronized Conversations application() {
        if(application==null) {
            application=new Conversations(Path.of(System.getProperty("closure.conversationsDirectory",Path.of(System.getProperty("user.home"),".closure","conversations").toString())),()->{
                try{return new OpenAiCompatibleChatClient(AiModelConfig.fromEnvironment());}catch(RuntimeException invalid){return null;}
            });
            Runtime.getRuntime().addShutdownHook(new Thread(()->application.close(),"closure-conversations-close"));
        }
        return application;
    }
    private synchronized ConversationStore store() { if(closed)throw new IllegalStateException("会话管理已关闭");if(storage==null)storage=new ConversationStore(directory);return storage; }
    public <T> CompletableFuture<T> read(Function<ConversationStore,T> action) {
        if(closed||closing)return CompletableFuture.failedFuture(new IllegalStateException("会话管理已关闭"));
        try{return CompletableFuture.supplyAsync(()->action.apply(store()),io);}catch(java.util.concurrent.RejectedExecutionException closed){return CompletableFuture.failedFuture(closed);}
    }
    public ChatService daily() { return service(new ConversationStore.Session("daily","日常通讯","","",0)); }
    public ChatService service(ConversationStore.Session session) {
        if(closed||closing)throw new IllegalStateException("会话管理已关闭");
        return services.computeIfAbsent(session.id(),id->new ChatService(clients.get(),this::store,session));
    }
    public CompletableFuture<ChatService> create(String project) { return read(s->s.create(project)).thenApply(this::service); }
    public ChatService temporary() { return new ChatService(clients.get()); }

    /** Share only the configured client factory. No conversation is opened for a project analysis. */
    public app.service.ChatProjectAnalysis projectAnalysis() {
        return new app.service.ChatProjectAnalysis(() -> {
            if (closed || closing) throw new IllegalStateException("工作台已关闭");
            return clients.get();
        });
    }
    public CompletableFuture<List<ConversationStore.Session>> sessions() { return read(ConversationStore::sessions); }
    public CompletableFuture<String> active() { return read(s->s.setting("active-session","daily")); }
    public void active(String id) { read(s->{s.selectSession(id);return null;}); }
    public void invalidateViews() { services.values().forEach(ChatService::refreshFromStore); }
    public CompletableFuture<Void> change(java.util.function.Consumer<ConversationStore> action) {
        return read(s->{action.accept(s);return (Void)null;}).thenRun(this::invalidateViews);
    }
    public CompletableFuture<Void> delete(String id) {
        return change(store -> {
            store.delete(id);
            ChatService removed = services.remove(id);
            if (removed != null) removed.close();
        });
    }
    public CompletableFuture<Void> clearTranscript(String id) {
        return change(store -> {
            long stamp = ChatService.draftStamp();
            store.clearTranscript(id, stamp);
            var service = services.get(id);
            if (service != null) service.draftsCleared(stamp);
        });
    }
    @Override public void close() {
        synchronized(this){if(closed||closing)return;closing=true;}
        io.shutdown();
        try{io.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        var closes=services.values().stream().map(ChatService::shutdown).toArray(CompletableFuture[]::new);
        try{CompletableFuture.allOf(closes).get(5,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception ignored){}
        synchronized(this){closed=true;if(storage!=null)storage.close();}
        io.shutdown();services.clear();
    }
}
