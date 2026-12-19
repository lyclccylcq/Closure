package app.ui.chat;

import app.ai.*;
import app.character.CharacterState;
import app.character.CharacterController;
import app.character.animation.AnimationController;
import app.character.animation.AnimationPlayer;
import app.character.animation.AnimationType;
import app.service.AssistantSpeechService;
import app.memory.Conversations;
import app.service.ChatSpeechController;
import app.service.SpeechLifecycleListener;
import app.voice.VoiceProfileRegistry;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.ListView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in real Swing/JavaFX windows, synthetic backend and silent speech spy only. */
@EnabledIfSystemProperty(named="closure.nativeChatTest",matches="true")
class ChatWindowLifecycleTest {
    @TempDir Path temp;
    private WorkbenchWindow window;
    private JFXPanel panel;
    private CharacterController character;

    static final class MotionSpy implements AnimationPlayer {
        volatile AnimationType current;
        final List<AnimationType> played=new CopyOnWriteArrayList<>();
        @Override public void play(AnimationType value){ current=value; played.add(value); }
        @Override public void playOnce(AnimationType value,Runnable completion){ play(value); completion.run(); }
        @Override public void stop(){ current=null; }
        @Override public boolean isPlaying(){ return current!=null; }
    }

    record Call(AiChatRequest request,AiStreamListener listener,CompletableFuture<Void> cancelled){
        void finish(String text){
            String json="{\"displayText\":\""+text+"\",\"speechText\":\""+text+"\",\"dominantEmotion\":\"NEUTRAL\"}";
            listener.onToken(json); listener.onComplete();
        }
    }

    static final class Client implements AiModelClient {
        final BlockingQueue<Call> calls=new LinkedBlockingQueue<>();
        final AtomicBoolean closed=new AtomicBoolean();
        @Override public void streamChat(AiChatRequest r,AiStreamListener l){ streamChatCancellable(r,l); }
        @Override public AiStreamCall streamChatCancellable(AiChatRequest r,AiStreamListener l){
            var cancelled=new CompletableFuture<Void>();
            calls.add(new Call(r,l,cancelled));
            return () -> cancelled.complete(null);
        }
        Call take() throws Exception {
            Call c=calls.poll(5,TimeUnit.SECONDS); assertNotNull(c); return c;
        }
        @Override public void close(){ closed.set(true); }
    }

    static final class SpeechSpy implements AssistantSpeechService {
        final BlockingQueue<String> spoken=new LinkedBlockingQueue<>();
        @Override public CompletableFuture<Void> speak(String text,VoiceProfile profile){
            spoken.add(text); return CompletableFuture.completedFuture(null);
        }
        @Override public void stop(){ }
        String take() throws Exception {
            String value=spoken.poll(5,TimeUnit.SECONDS); assertNotNull(value); return value;
        }
    }

    static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task=new FutureTask<>(action);
        Platform.runLater(task); return task.get(10,TimeUnit.SECONDS);
    }

    static <T> T swing(Callable<T> action) throws Exception {
        FutureTask<T> task=new FutureTask<>(action);
        SwingUtilities.invokeLater(task); return task.get(15,TimeUnit.SECONDS);
    }

    private void open(Conversations registry,ChatSpeechController speech) throws Exception {
        swing(() -> {
            window=new WorkbenchWindow(registry,speech,false,character);
            window.setVisible(true);
            panel=(JFXPanel)window.getContentPane();
            assertTrue(window.isShowing());
            return null;
        });
        window.whenReady().get(10,TimeUnit.SECONDS);
        awaitEditor(1);
    }

    private WorkbenchView view(){return (WorkbenchView)panel.getScene().getRoot();}

    private void awaitEditor(int count) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        do {
            if(fx(()->{
                var editor=view().lookup("#workbench-editor");
                var sessions=(ListView<?>)view().lookup("#workbench-sessions");
                return view().isVisible() && sessions.getItems().size()==count && editor!=null && !editor.isDisabled();
            })) return;
            Thread.sleep(10);
        } while(System.nanoTime()<deadline);
        fail("The selected Lambda conversation did not finish loading");
    }

    private void send(String text) throws Exception {
        fx(() -> {
            ((TextArea)view().lookup("#workbench-editor")).setText(text);
            ((Button)view().lookup("#workbench-send")).fire();
            return null;
        });
    }
    private void button(String id) throws Exception {
        fx(() -> { ((Button)view().lookup("#workbench-"+id)).fire(); return null; });
    }
    private static void labels(Node node,List<String> result){
        if(node instanceof Label label) result.add(label.getText());
        if(node instanceof Parent parent) for(Node child:parent.getChildrenUnmodifiable()) labels(child,result);
    }

    private long awaitVisibleText(String expected) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        do{
            if(fx(() -> {
                List<String> values=new ArrayList<>();
                labels(view(),values);
                return values.contains(expected);
            })) return System.nanoTime();
            TimeUnit.MILLISECONDS.sleep(10);
        }while(System.nanoTime()<deadline);
        return fail("Streamed text did not appear in the window: "+expected);
    }

    @Test
    void realWindowRecreationStopAndNewConversationPreserveTheRightState() throws Exception {
        var client=new Client();
        var speechSpy=new SpeechSpy();
        Path placeholder=temp.resolve("synthetic-reference.wav");
        Files.writeString(placeholder,"RIFF");
        VoiceProfile profile=new VoiceProfile("neutral",placeholder,"合成参考文本。","zh");
        var registry=new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,profile),m -> { });
        var speech=new ChatSpeechController(speechSpy,registry,true,m -> { });
        var clock=new AtomicLong();
        var motion=new MotionSpy();
        character=new CharacterController(new AnimationController(motion),clock::get,Duration.ofMinutes(2));
        speech.setSpeechLifecycleListener(new SpeechLifecycleListener(){
            @Override public void onSpeechStarted(){ character.setTalking(true); }
            @Override public void onSpeechFinished(){ character.setTalking(false); }
        });
        try(var conversations=new Conversations(temp.resolve("history"),()->client)){
            var service=conversations.daily();
            open(conversations,speech);
            long sent=System.nanoTime();
            send("先处理第二个文件，颜色表。");
            var first=client.take();
            assertEquals(CharacterState.THINKING,character.state());
            first.listener().onToken("{\"displayText\":\"测");
            long firstVisible=awaitVisibleText("测");
            assertTrue(service.completedTurns().isEmpty());
            assertTrue(speechSpy.spoken.isEmpty());
            first.listener().onToken("试已接收。\",\"speechText\":\"测试已接收。\",\"dominantEmotion\":\"NEUTRAL\"}");
            first.listener().onComplete();
            assertEquals("测试已接收。",speechSpy.take());
            System.out.printf("CLOSURE_CHAT_LOCAL_TIMING firstVisibleMs=%d speechRequestMs=%d%n",
                    TimeUnit.NANOSECONDS.toMillis(firstVisible-sent),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-sent));
            fx(() -> null);
            assertTrue(motion.played.contains(AnimationType.THINKING));
            assertTrue(motion.played.contains(AnimationType.TALK));
            assertEquals(AnimationType.IDLE,motion.current);
            swing(() -> {
                window.setVisible(true);
                window.dispatchEvent(new java.awt.event.WindowEvent(window,java.awt.event.WindowEvent.WINDOW_CLOSING));
                assertEquals(AnimationType.IDLE,motion.current);
                clock.addAndGet(Duration.ofMinutes(2).toNanos()); character.checkIdle();
                assertEquals(AnimationType.SLEEP,motion.current);
                window.setVisible(true);
                assertTrue(window.isShowing());
                return null;
            });
            assertEquals(1,service.completedTurns().size());
            swing(() -> { window.dispose(); return null; });
            fx(() -> null);
            assertFalse(client.closed.get());
            assertEquals(AnimationType.SLEEP,motion.current, "Window disposal must not simulate a pet interaction");

            open(conversations,speech);
            List<String> text=fx(() -> {
                List<String> values=new ArrayList<>(); labels(view(),values); return values;
            });
            assertTrue(text.contains("先处理第二个文件，颜色表。"));
            assertTrue(text.contains("测试已接收。"));
            send("刚才选了哪个文件？");
            var followup=client.take();
            assertEquals(CharacterState.THINKING, character.state(), "A real request wakes the character");
            var history=followup.request().getMessages().stream().filter(m->m.getRole()!=AiChatRole.SYSTEM).toList();
            assertEquals(3,history.size());
            assertEquals("先处理第二个文件，颜色表。",history.getFirst().getContent());
            assertTrue(history.get(1).getContent().contains("测试已接收。"));
            followup.finish("颜色表。");
            assertEquals("颜色表。",speechSpy.take());

            send("这一条准备停止。");
            var cancelled=client.take();
            send("排队的这一条也停止。");
            button("stop");
            cancelled.cancelled().get(5,TimeUnit.SECONDS);
            assertNull(client.calls.poll(100,TimeUnit.MILLISECONDS));
            cancelled.finish("迟到的旧回复。");
            button("new-session");
            awaitEditor(2);
            send("新会话第一条。");
            var fresh=client.take();
            assertEquals(1,fresh.request().getMessages().stream().filter(m->m.getRole()!=AiChatRole.SYSTEM).count());
            assertEquals("新会话第一条。",fresh.request().getMessages().getLast().getContent());
            fresh.finish("新会话已开始。");
            assertEquals("新会话已开始。",speechSpy.take());
            fx(() -> null);
            assertEquals(AnimationType.IDLE,motion.current);
            assertEquals(2,service.completedTurns().size(), "New session must preserve the original daily thread");
            var active=conversations.active().get(5,TimeUnit.SECONDS);
            assertNotEquals("daily",active);
            var stored=conversations.read(db->db.transcript(active,true)).get(5,TimeUnit.SECONDS);
            assertEquals(1,stored.size());
            assertEquals("新会话第一条。",stored.getFirst().user());
            assertTrue(speechSpy.spoken.isEmpty());

            send("切静音前的问题。");
            var muteBoundary=client.take();
            speech.setMuted(true);
            speech.setMuted(false);
            muteBoundary.finish("只看文字。");
            awaitVisibleText("只看文字。");
            assertTrue(speechSpy.spoken.isEmpty());

            speech.setMuted(true);
            send("静音期间发送。");
            var muted=client.take();
            speech.setMuted(false);
            muted.finish("仍然安静。");
            awaitVisibleText("仍然安静。");
            assertTrue(speechSpy.spoken.isEmpty());

            send("快速隐藏并恢复。");
            var hidden=client.take();
            // Both Swing events reach JavaFX in the same pulse. The transient hide still counts.
            fx(() -> {
                swing(() -> {
                    window.dispatchEvent(new java.awt.event.ComponentEvent(window,
                            java.awt.event.ComponentEvent.COMPONENT_HIDDEN));
                    window.dispatchEvent(new java.awt.event.ComponentEvent(window,
                            java.awt.event.ComponentEvent.COMPONENT_SHOWN));
                    return null;
                });
                return null;
            });
            awaitEditor(2);
            hidden.finish("保留内容。");
            awaitVisibleText("保留内容。");
            assertTrue(speechSpy.spoken.isEmpty());
            send("现在可以读。");
            client.take().finish("恢复朗读。");
            assertEquals("恢复朗读。",speechSpy.take());
            var refreshed=conversations.read(db->db.transcript(active,true)).get(5,TimeUnit.SECONDS);
            assertEquals(5,refreshed.size());
            assertEquals("保留内容。",refreshed.get(3).display());
            System.out.println("CLOSURE_CHAT_VOICE_BOUNDARIES_PASS muteBefore=true mutedSubmit=true "
                    + "rapidHide=true history=true freshReply=true");
            System.out.println("CLOSURE_CHAT_LOCAL_SMOKE_PASS recreated=true context=true stop=true newSession=true staleSpeech=false requestPose=true idleSleep=true");
        }finally{
            if(window!=null) swing(() -> { window.dispose(); return null; });
            fx(() -> null);
            speech.close();
            character.close();
            Platform.exit();
        }
    }
}
