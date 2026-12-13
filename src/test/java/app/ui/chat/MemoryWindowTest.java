package app.ui.chat;

import app.memory.*;
import app.ai.*;
import app.service.*;
import app.character.CharacterActivityListener;
import app.voice.VoiceProfileRegistry;
import app.voice.model.*;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Parent;
import javafx.scene.control.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import javax.swing.SwingUtilities;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeMemoryTest",matches="true")
class MemoryWindowTest {
    @TempDir Path temp;
    record Call(AiChatRequest request,AiStreamListener listener){void finish(){listener.onToken("{\"displayText\":\"同一条会话已接上。\",\"speechText\":\"同一条会话已接上。\",\"dominantEmotion\":\"NEUTRAL\"}");listener.onComplete();}}
    static class Client implements AiModelClient {
        final BlockingQueue<Call> calls=new LinkedBlockingQueue<>();
        public void streamChat(AiChatRequest r,AiStreamListener l){calls.add(new Call(r,l));}
        Call take()throws Exception{var c=calls.poll(6,TimeUnit.SECONDS);assertNotNull(c);return c;}
    }
    @Test void nativeEntriesRestoreSharedHistoryDraftsAndProvideMemoryAndTemporaryControls()throws Exception {
        Client client=new Client();var registry=new Conversations(temp.resolve("data"),()->client);
        var profiles=new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,new VoiceProfile("synthetic",temp.resolve("unused.wav"),"Synthetic","zh")),m->{},true);
        var spoken=new LinkedBlockingQueue<String>();
        var speech=new ChatSpeechController(new AssistantSpeechService(){public CompletableFuture<Void> speak(String text,VoiceProfile profile){spoken.add(text);return CompletableFuture.completedFuture(null);}public void stop(){}public void close(){}},profiles,true,m->{});
        WorkbenchWindow workbench=null;ChatWindow desktop=null;Conversations reopened=null;
        try {
            registry.read(s->{s.begin("daily","seed","合成历史问题");s.finish("seed","{}","合成历史回答","合成历史回答","NEUTRAL",s.version(),true,List.of());s.draft("daily","跨入口草稿");return null;}).get();
            workbench=edt(()->{var w=new WorkbenchWindow(registry,speech,false,CharacterActivityListener.NONE);w.setVisible(true);return w;});
            final WorkbenchWindow first=workbench;await(()->text(root(first)).contains("合成历史回答"));
            assertEquals("跨入口草稿",fx(()->editor(root(first)).getText()));assertNull(spoken.poll());
            desktop=edt(()->{var w=new ChatWindow(speech,CharacterActivityListener.NONE,registry.daily());w.setVisible(true);return w;});
            final ChatWindow chat=desktop;await(()->text(root(chat)).contains("合成历史回答"));
            fx(()->{TextField field=(TextField)root(chat).lookup(".text-field");field.setText("跨入口合成输入");field.fireEvent(new javafx.event.ActionEvent());return null;});
            client.take().finish();await(()->text(root(first)).contains("同一条会话已接上。"));assertTrue(fx(()->text(root(chat))).contains("跨入口合成输入"));
            fx(()->{editor(root(first)).setText("退出后保留的草稿");((Button)root(first).lookup("#workbench-memory")).fire();return null;});
            await(()->memory()!=null&&memory().getScene().lookup("#memory-sessions")!=null);
            fx(()->{((TabPane)memory().getScene().lookup(".tab-pane")).getSelectionModel().select(1);return null;});
            fx(()->{Parent r=memory().getScene().getRoot();((TextField)r.lookup("#memory-key")).setText("回复偏好");((TextArea)r.lookup("#memory-value")).setText("解释时简洁一点");((Button)r.lookup("#memory-save")).fire();return null;});
            await(()->registry.read(s->s.memories("").stream().anyMatch(m->m.value().equals("解释时简洁一点"))).get());
            await(()->((ListView<?>)memory().getScene().lookup("#memory-list")).getItems().size()==1);
            fx(()->{capture(memory().getScene().getRoot(),"memory-settings");((ListView<?>)memory().getScene().lookup("#memory-list")).getSelectionModel().selectFirst();((Button)memory().getScene().lookup("#memory-forget")).fire();return null;});
            await(()->registry.read(s->s.memories("").isEmpty()).get());
            await(()->((TextField)memory().getScene().lookup("#memory-key")).getText().isEmpty());
            fx(()->{((TabPane)memory().getScene().lookup(".tab-pane")).getSelectionModel().selectFirst();((Button)memory().getScene().lookup("#memory-temporary")).fire();return null;});
            await(()->((ListView<?>)root(first).lookup("#workbench-sessions")).getItems().size()==2);
            fx(()->{editor(root(first)).setText("临时聊天内容");((Button)root(first).lookup("#workbench-send")).fire();return null;});
            var temporary=client.take();String payload=temporary.request().getMessages().stream().map(AiChatMessage::getContent).collect(java.util.stream.Collectors.joining());assertFalse(payload.contains("合成历史问题"));temporary.finish();
            await(()->text(root(first)).contains("同一条会话已接上。"));assertTrue(registry.read(s->s.historySearch("","临时聊天内容").isEmpty()).get());
            fx(()->{((ListView<?>)root(first).lookup("#workbench-sessions")).getSelectionModel().selectFirst();return null;});
            edt(()->{chat.dispose();first.dispose();return null;});registry.close();workbench=null;desktop=null;
            reopened=new Conversations(temp.resolve("data"),()->new Client());final Conversations restored=reopened;
            workbench=edt(()->{var w=new WorkbenchWindow(restored,speech,false,CharacterActivityListener.NONE);w.setVisible(true);return w;});
            final WorkbenchWindow second=workbench;await(()->text(root(second)).contains("跨入口合成输入"));
            assertEquals("退出后保留的草稿",fx(()->editor(root(second)).getText()));
            assertEquals(1,fx(()->((ListView<?>)root(second).lookup("#workbench-sessions")).getItems().size()));
            fx(()->{capture(root(second),"memory-restored-workbench");return null;});
            fx(()->{editor(root(second)).setText("立即退出的草稿");return null;});
            edt(()->{second.dispose();return null;});restored.close();workbench=null;reopened=null;
            try(var check=new ConversationStore(temp.resolve("data"))){assertEquals("立即退出的草稿",check.session("daily").draft());}
            System.out.println("CLOSURE_MEMORY_NATIVE_PASS sharedEntries=true restoredHistory=true noRestoreSpeech=true drafts=true editForget=true temporary=true isolatedDatabase=true");
        } finally {
            WorkbenchWindow w=workbench;ChatWindow c=desktop;edt(()->{if(w!=null)w.dispose();if(c!=null)c.dispose();return null;});fx(()->{if(memory()!=null)memory().close();return null;});registry.close();if(reopened!=null)reopened.close();speech.close();
        }
    }
    private static Parent root(javax.swing.JFrame window){JFXPanel panel=findPanel(window.getContentPane());return panel==null||panel.getScene()==null?null:panel.getScene().getRoot();}
    private static JFXPanel findPanel(java.awt.Container parent){if(parent instanceof JFXPanel panel)return panel;for(var child:parent.getComponents())if(child instanceof java.awt.Container nested){var panel=findPanel(nested);if(panel!=null)return panel;}return null;}
    private static TextArea editor(Parent root){return (TextArea)root.lookup("#workbench-editor");}
    private static MemoryWindow memory(){return javafx.stage.Window.getWindows().stream().filter(w->w instanceof MemoryWindow&&w.isShowing()).map(w->(MemoryWindow)w).findFirst().orElse(null);}
    private static String text(javafx.scene.Node node){StringBuilder b=new StringBuilder();if(node instanceof Labeled l)b.append(l.getText());if(node instanceof Parent p)for(var child:p.getChildrenUnmodifiable())b.append(text(child));return b.toString();}
    private static void capture(Parent root,String name)throws Exception{root.applyCss();root.layout();Path folder=Path.of("target/memory");Files.createDirectories(folder);ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(null,null),null),"png",folder.resolve(name+".png").toFile());}
    private static <T>T fx(Callable<T> action)throws Exception{var t=new FutureTask<>(action);Platform.runLater(t);return t.get(12,TimeUnit.SECONDS);}
    private static <T>T edt(Callable<T> action)throws Exception{var t=new FutureTask<>(action);SwingUtilities.invokeAndWait(t);return t.get();}
    private static void await(Callable<Boolean> check)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);while(System.nanoTime()<until){if(fx(check))return;Thread.sleep(30);}assertTrue(fx(check));}
}
