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
    @Test void lambdaRestoresDailyHistoryDraftsAndProvidesMemoryAndTemporaryControls()throws Exception {
        Client client=new Client();var registry=new Conversations(temp.resolve("data"),()->client);
        var timing = SpeechDiagnostics.local();
        var profiles=new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,new VoiceProfile("synthetic",temp.resolve("unused.wav"),"Synthetic","zh")),m->{},true);
        var spoken=new LinkedBlockingQueue<String>();
        var speech=new ChatSpeechController(new AssistantSpeechService(){public CompletableFuture<Void> speak(String text,VoiceProfile profile){spoken.add(text);return CompletableFuture.completedFuture(null);}public void stop(){}public void close(){}},profiles,true,m->{});
        WorkbenchWindow workbench=null;Conversations reopened=null;
        try {
            registry.read(s->{s.begin("daily","seed","合成历史问题");s.finish("seed","{}","合成历史回答","合成历史回答","NEUTRAL",s.version(),true,List.of());s.draft("daily","跨入口草稿");return null;}).get();
            workbench=edt(()->{var w=new WorkbenchWindow(registry,speech,false,CharacterActivityListener.NONE);w.setVisible(true);return w;});
            final WorkbenchWindow first=workbench;await(()->text(root(first)).contains("合成历史回答"));
            assertEquals("跨入口草稿",fx(()->editor(root(first)).getText()));assertNull(spoken.poll());
            edt(()->{first.setVisible(false);return null;});
            edt(()->{first.setVisible(true);return null;});
            await(()->text(root(first)).contains("合成历史回答") && !editor(root(first)).isDisabled());
            assertEquals("跨入口草稿",fx(()->editor(root(first)).getText()));
            timing.enable(true);
            fx(()->{editor(root(first)).setText("跨入口合成输入");((Button)root(first).lookup("#workbench-send")).fire();return null;});
            var continued=client.take();
            assertTrue(continued.request().getMessages().stream().anyMatch(m->m.getContent().contains("合成历史问题")));
            continued.finish();
            await(()->text(root(first)).contains("同一条会话已接上。"));
            assertTrue(fx(()->text(root(first))).contains("跨入口合成输入"));
            assertEquals(1, timing.samples().size());
            assertTrue(timing.samples().getFirst().firstText() >= 0 && timing.samples().getFirst().ready() >= 0);
            assertFalse(timing.samples().toString().contains("跨入口合成输入"));
            timing.clear();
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
            press(first,"workbench-memory");
            await(() -> memory()!=null && memory().getScene().lookup("#memory-handoffs")!=null);
            fx(() -> {
                assertTrue(memory().getScene().lookup("#memory-handoffs").isDisabled());
                memory().close();
                return null;
            });
            fx(()->{editor(root(first)).setText("临时聊天内容");((Button)root(first).lookup("#workbench-send")).fire();return null;});
            var temporary=client.take();String payload=temporary.request().getMessages().stream().map(AiChatMessage::getContent).collect(java.util.stream.Collectors.joining());assertFalse(payload.contains("合成历史问题"));temporary.finish();
            await(()->text(root(first)).contains("同一条会话已接上。"));assertTrue(registry.read(s->s.historySearch("","临时聊天内容").isEmpty()).get());
            assertTrue(timing.samples().isEmpty(), "Temporary chat must not create a diagnostic row");
            fx(()->{((ListView<?>)root(first).lookup("#workbench-sessions")).getSelectionModel().selectFirst();return null;});
            edt(()->{first.dispose();return null;});registry.close();workbench=null;
            reopened=new Conversations(temp.resolve("data"),()->new Client());final Conversations restored=reopened;
            workbench=edt(()->{var w=new WorkbenchWindow(restored,speech,false,CharacterActivityListener.NONE);w.setVisible(true);return w;});
            final WorkbenchWindow second=workbench;await(()->text(root(second)).contains("跨入口合成输入"));
            assertEquals("退出后保留的草稿",fx(()->editor(root(second)).getText()));
            assertEquals(1,fx(()->((ListView<?>)root(second).lookup("#workbench-sessions")).getItems().size()));
            fx(()->{capture(root(second),"memory-restored-workbench");return null;});
            fx(()->{editor(root(second)).setText("立即退出的草稿");return null;});
            edt(()->{second.dispose();return null;});restored.close();workbench=null;reopened=null;
            try(var check=new ConversationStore(temp.resolve("data"))){assertEquals("立即退出的草稿",check.session("daily").draft());}
            System.out.println("CLOSURE_MEMORY_NATIVE_PASS dailyRestored=true restoredHistory=true noRestoreSpeech=true drafts=true editForget=true temporary=true isolatedDatabase=true");
        } finally {
            timing.enable(false);
            WorkbenchWindow w=workbench;edt(()->{if(w!=null)w.dispose();return null;});fx(()->{if(memory()!=null)memory().close();return null;});registry.close();if(reopened!=null)reopened.close();speech.close();
        }
    }

    @Test void refreshKeepsLiveEditorsAndRejectsInvalidatedResults() throws Exception {
        var client = new Client();
        try (var registry = new Conversations(temp.resolve("refresh"), () -> client)) {
            registry.read(store -> {
                store.ensure("focus", "进行中", "");
                store.draft("focus", "保留这份草稿");
                store.putSetting("active-session", "focus");
                return null;
            }).get(5, TimeUnit.SECONDS);
            var window = openWorkbench(registry, 900, 560);
            try {
                var list = fx(() -> (WorkbenchSessions) root(window).lookup("#workbench-sessions"));
                await(() -> "保留这份草稿".equals(editor(root(window)).getText()));
                var selected = fx(list::current);
                var draft = fx(() -> editor(root(window)));
                var changes = new ArrayList<WorkbenchSessions.Session>();
                int start = fx(() -> list.getSelectionModel().getSelectedIndex());
                registry.read(store -> store.ensure("added", "后来加入", "")).get(5, TimeUnit.SECONDS);
                fx(() -> {
                    list.currentProperty().addListener((p, before, after) -> changes.add(after));
                    list.reload();
                    return null;
                });
                await(() -> list.getItems().size() == 3);
                assertNotEquals(start, fx(() -> list.getSelectionModel().getSelectedIndex()));
                assertTrue(fx(changes::isEmpty));
                assertSame(selected, fx(list::current));
                assertSame(draft, fx(() -> editor(root(window))));
                assertEquals("保留这份草稿", fx(draft::getText));

                var temporary = fx(() -> {
                    list.addTemporary();
                    editor(root(window)).setText("只留在临时聊天");
                    changes.clear();
                    return list.current();
                });
                registry.read(store -> store.ensure("another", "再增加一项", "")).get(5, TimeUnit.SECONDS);
                fx(() -> {
                    list.reload();
                    list.invalidateReload();
                    return null;
                });
                // The registry's single I/O queue and then FX have both passed the stale result.
                assertEquals("focus", registry.active().get(5, TimeUnit.SECONDS));
                assertEquals(4, fx(() -> list.getItems().size()));
                fx(() -> { list.reload(); return null; });
                await(() -> list.getItems().size() == 5);
                assertTrue(fx(changes::isEmpty));
                assertSame(temporary, fx(list::current));
                assertEquals("只留在临时聊天", fx(() -> editor(root(window)).getText()));
                assertEquals("focus", registry.active().get(5, TimeUnit.SECONDS));
                fx(() -> { list.reload(); list.close(); return null; });
                registry.active().get(5, TimeUnit.SECONDS);
                assertNull(fx(list::current));
                assertTrue(fx(() -> list.getItems().isEmpty()));
                assertTrue(client.calls.isEmpty());
            } finally {
                edt(() -> { window.dispose(); return null; });
            }
        }
    }

    @Test void continueWorkChecksItsSourceAndKeepsBothDraftsWithoutSending() throws Exception {
        Client client = new Client();
        try (var registry = new Conversations(temp.resolve("continue-db"), () -> client)) {
            registry.read(store -> {
                store.ensure("source", "工作台配色", "/a/Closure");
                store.ensure("peer", "部署检查", "/a/Closure");
                store.ensure("other", "重名项目", "/b/Closure");
                store.begin("source", "seed", "配色统一用深紫色，启动速度还需要优化");
                store.learn(store.finish("seed", "{}", "助手的建议", "", "NEUTRAL",
                        store.version(), true, List.of()), "");
                store.draft("source", "原来的草稿");
                store.draft("peer", "当前草稿");
                store.putSetting("active-session", "peer");
                return null;
            }).get(5, TimeUnit.SECONDS);
            var window = openWorkbench(registry, 900, 560);
            try {
                await(() -> "当前草稿".equals(editor(root(window)).getText()));
                var list = fx(() -> (WorkbenchSessions) root(window).lookup("#workbench-sessions"));
                press(window, "workbench-resume");
                await(() -> available(window, "work-resume"));
                var releaseRead = new CompletableFuture<Void>();
                var blocked = registry.read(store -> releaseRead.join());
                try {
                    press(window, "work-resume");
                    fx(() -> {
                        list.getSelectionModel().select(list.getItems().stream()
                                .filter(row -> row.id().equals("other")).findFirst().orElseThrow());
                        return null;
                    });
                } finally {
                    releaseRead.complete(null);
                }
                blocked.get(5, TimeUnit.SECONDS);
                registry.active().get(5, TimeUnit.SECONDS);
                assertEquals("other", fx(() -> list.current().id()));
                assertNull(fx(() -> root(window).lookup("#work-overview")));
                fx(() -> {
                    list.getSelectionModel().select(list.getItems().stream()
                            .filter(row -> row.id().equals("peer")).findFirst().orElseThrow());
                    return null;
                });
                press(window, "workbench-resume");
                await(() -> available(window, "work-resume"));
                fx(() -> {
                    Parent page = root(window);
                    assertEquals("/a/Closure", ((Label)page.lookup("#work-scope")).getText());
                    assertEquals(2, ((ListView<?>)page.lookup("#work-items")).getItems().size());
                    assertEquals("启动速度还需要优化", ((TextArea)page.lookup("#work-detail")).getText());
                    capture(page, "continue-work");
                    for (String id : List.of("work-original", "work-edit", "work-resume", "work-back")) {
                        var button = (Button)page.lookup("#" + id);
                        assertTrue(button.getWidth() >= button.prefWidth(-1) - 1, id);
                        assertTrue(button.localToScene(button.getBoundsInLocal()).getMaxX() <= page.getScene().getWidth(), id);
                    }
                    return null;
                });
                press(window, "work-original");
                await(() -> ((TextArea)root(window).lookup("#work-detail")).getText().startsWith("配色统一用"));
                press(window, "work-edit");
                await(() -> memory() != null && memory().getScene().lookup("#memory-value") instanceof TextArea field
                        && field.getText().equals("启动速度还需要优化"));
                fx(() -> {
                    var progress = (ComboBox<?>)memory().getScene().lookup("#memory-progress");
                    assertTrue(progress.isVisible());
                    assertEquals("待办", progress.getValue());
                    progress.getSelectionModel().selectLast();
                    ((TextArea)memory().getScene().lookup("#memory-value")).setText("启动速度已达标");
                    ((Button)memory().getScene().lookup("#memory-save")).fire();
                    return null;
                });
                await(() -> ((Label)memory().getScene().lookup("#memory-status")).getText().equals("记忆已保存。"));
                fx(() -> { memory().close(); return null; });
                press(window, "workbench-resume");
                await(() -> available(window, "work-resume"));
                fx(() -> {
                    ((ListView<?>)root(window).lookup("#work-items")).getSelectionModel().selectLast();
                    assertEquals("启动速度已达标", ((TextArea)root(window).lookup("#work-detail")).getText());
                    assertTrue(text(root(window).lookup("#work-overview")).contains("完成  1"));
                    return null;
                });
                press(window, "work-resume");
                await(() -> editor(root(window)) != null && editor(root(window)).getText().equals("原来的草稿"));
                assertEquals("source", fx(() -> list.current().id()));
                assertEquals("当前草稿", registry.read(store -> store.session("peer").draft()).get());
                press(window, "workbench-resume");
                await(() -> available(window, "work-resume"));
                registry.read(store -> { store.clearMemories(); return null; }).get();
                press(window, "work-resume");
                await(() -> ((Label)root(window).lookup("#work-status")).getText().contains("过期"));
                assertTrue(fx(() -> ((TextArea)root(window).lookup("#work-detail")).getText().isEmpty()));
                press(window, "work-refresh");
                await(() -> ((TextArea)root(window).lookup("#work-detail")).getText().contains("自动记忆"));
                fx(() -> { list.addTemporary(); return null; });
                await(() -> root(window).lookup("#work-overview") == null);
                assertFalse(fx(() -> root(window).lookup("#workbench-resume").isVisible()));
                assertTrue(client.calls.isEmpty());
            } finally {
                fx(() -> { if (memory() != null) memory().close(); return null; });
                edt(() -> { window.dispose(); return null; });
            }
        }
    }

    @Test void handoffsPersistInTheirProjectAndResumeWithoutReplacingDrafts() throws Exception {
        Client client = new Client();
        Path data = temp.resolve("handoff-db");
        String project = temp.resolve("Closure").toString();
        try (var registry = new Conversations(data, () -> client)) {
            registry.read(store -> {
                store.ensure("source", "工作台启动与资源检查", project);
                store.ensure("peer", "工作台布局", project);
                store.ensure("other", "其他项目", temp.resolve("other/Closure").toString());
                store.begin("source", "one", "进展：已复核启动入口\n待办：确认资源缓存\n下一步：检查工作台布局");
                store.finish("one", "{}", "博士，明天从这里继续。", "", "NEUTRAL", store.version(), true, List.of());
                store.draft("source", "来源会话未发出的草稿");
                store.draft("peer", "另一个会话的草稿");
                store.remember(project, "测试范围", "只验证受影响的窗口", "manual:fixture", 0);
                store.remember("", "全局偏好", "个人内容", "manual:personal", 0);
                store.putSetting("active-session", "source");
                return null;
            }).get(5, TimeUnit.SECONDS);
            var window = openWorkbench(registry, 1160, 760);
            try {
                await(() -> "来源会话未发出的草稿".equals(editor(root(window)).getText()));
                openNotes(window);
                await(() -> available(window, "handoff-generate") && root(window).lookup("#handoff-progress") != null);
                press(window, "handoff-generate");
                await(() -> available(window, "handoff-save") && root(window).lookup("#handoff-next") instanceof TextArea);
                assertTrue(registry.read(s -> s.handoffs("source").history().isEmpty()).get());
                fx(() -> {
                    var view = root(window);
                    assertEquals("已复核启动入口", ((TextArea)view.lookup("#handoff-progress")).getText());
                    assertEquals("确认资源缓存", ((TextArea)view.lookup("#handoff-pending")).getText());
                    String facts = ((Label)view.lookup("#handoff-facts")).getText();
                    assertTrue(facts.contains("只验证受影响的窗口"));
                    assertFalse(facts.contains("个人内容"));
                    ((TextArea)view.lookup("#handoff-next")).setText("核对 900 像素窗口的按钮位置");
                    return null;
                });
                press(window, "handoff-save");
                await(() -> available(window, "handoff-resume") && root(window).lookup("#handoff-next") instanceof TextArea);
                fx(() -> { capture(root(window), "handoff-saved"); return null; });
                press(window, "handoff-back");
                await(() -> editor(root(window)) != null);
                assertEquals("来源会话未发出的草稿", fx(() -> editor(root(window)).getText()));
            } finally { edt(() -> { window.dispose(); return null; }); }
            registry.read(store -> { store.putSetting("active-session","peer"); return null; }).get();
        }
        try (var registry = new Conversations(data, () -> client)) {
            var window = openWorkbench(registry, 900, 560);
            try {
                await(() -> "另一个会话的草稿".equals(editor(root(window)).getText()));
                openNotes(window);
                await(() -> available(window, "handoff-resume") && root(window).lookup("#handoff-next") instanceof TextArea);
                fx(() -> {
                    var view = root(window);
                    assertEquals("核对 900 像素窗口的按钮位置", ((TextArea)view.lookup("#handoff-next")).getText());
                    assertEquals(1, ((ListView<?>)view.lookup("#handoff-history")).getItems().size());
                    assertEquals("返回 Lambda", ((Button)view.lookup("#handoff-back")).getText());
                    capture(view, "handoff-compact");
                    for (String button : List.of("handoff-save","handoff-resume","handoff-generate","handoff-delete","handoff-back")) {
                        var node = view.lookup("#" + button);
                        var bounds = node.localToScene(node.getBoundsInLocal());
                        assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= view.getScene().getWidth()
                                && bounds.getMaxY() <= view.getScene().getHeight(), button);
                    }
                    return null;
                });
                press(window, "handoff-resume");
                await(() -> editor(root(window)) != null && "来源会话未发出的草稿".equals(editor(root(window)).getText()));
                assertEquals("source", registry.active().get());
                assertEquals("另一个会话的草稿", registry.read(s -> s.session("peer").draft()).get());
                assertTrue(registry.read(s -> s.handoffs("other").history().isEmpty()).get());
                press(window, "workbench-new-session");
                await(() -> editor(root(window)) != null && editor(root(window)).getText().isEmpty());
                openNotes(window);
                await(() -> available(window, "handoff-generate"));
                assertTrue(fx(() -> root(window).lookup("#handoff-empty") != null &&
                        !available(window, "handoff-save") && !available(window, "handoff-resume")));
                assertTrue(client.calls.isEmpty());
                System.out.println("CLOSURE_HANDOFF_NATIVE_PASS generated=true persisted=true project=true resume=true drafts=true empty=true");
            } finally { edt(() -> { window.dispose(); return null; }); }
        }
    }

    private void openNotes(WorkbenchWindow window) throws Exception {
        assertNull(fx(() -> root(window).lookup("#workbench-handoffs")));
        press(window, "workbench-memory");
        await(() -> memory()!=null && memory().getScene().lookup("#memory-handoffs") instanceof Button);
        fx(() -> {
            Button notes=(Button)memory().getScene().lookup("#memory-handoffs");
            assertFalse(notes.isDisabled());
            notes.fire();
            return null;
        });
        await(() -> memory()==null);
    }

    @Test void ordinaryMessageAutomaticallyAppearsWithSourceAndSwitch() throws Exception {
        Client client=new Client();
        try (var registry=new Conversations(temp.resolve("learned"),()->client)) {
            var window=openWorkbench(registry,1100,740);
            try {
                String message="工作台的美术风格基本确定了，但是启动速度还需要再优化一下。";
                fx(() -> { editor(root(window)).setText(message); return null; });
                press(window,"workbench-send");
                client.take().finish();
                await(() -> text(root(window)).contains("同一条会话已接上。"));
                press(window,"workbench-memory");
                await(() -> memory()!=null && memory().getScene().lookup("#memory-sessions")!=null);
                fx(() -> {
                    ((TabPane)memory().getScene().lookup(".tab-pane")).getSelectionModel().select(1);
                    return null;
                });
                await(() -> memory().getScene().lookup("#memory-list") instanceof ListView<?> list && list.getItems().size()==2);
                fx(() -> {
                    var r=memory().getScene().getRoot();
                    var automatic=(CheckBox)r.lookup("#memory-automatic");
                    assertTrue(automatic.isSelected());
                    ((ListView<?>)r.lookup("#memory-list")).getSelectionModel().selectFirst();
                    assertTrue(((TextArea)r.lookup("#memory-value")).getText().contains("启动速度"));
                    assertEquals("普通会话",((ComboBox<?>)r.lookup("#memory-scope")).getValue());
                    capture(r,"automatic-memory");
                    automatic.fire();
                    return null;
                });
                await(() -> !memory().getScene().lookup("#memory-automatic").isDisabled());
                assertFalse(registry.read(AutomaticMemory::enabled).get());
                fx(() -> { ((Button)memory().getScene().lookup("#memory-original")).fire(); return null; });
                await(() -> memory().getScene().lookup("#memory-history-preview") instanceof TextArea area
                        && area.getText().contains(message));
                fx(() -> { capture(memory().getScene().getRoot(),"automatic-source");return null; });
                assertTrue(client.calls.isEmpty());
                System.out.println("CLOSURE_LEARNED_NATIVE_PASS ordinary=true source=true switch=true noExtraCall=true");
            } finally {
                fx(() -> {if(memory()!=null)memory().close();return null;});
                edt(() -> {window.dispose();return null;});
            }
        }
    }

    @Test void sidebarRemovalIsConfirmedRecoversFromFailureAndRefreshesHistory() throws Exception {
        Path data = temp.resolve("removal");
        var client = new Client();
        try (var registry = new Conversations(data, () -> client)) {
            registry.read(store -> {
                store.ensure("origin","周末的观星计划","");
                store.begin("origin","one","周末去山上看星星");
                store.finish("one","{}","好呀，记得带上望远镜！","","NEUTRAL",store.version(),true,List.of());
                store.remember("","出行","周末去山上看星星","one",0);
                store.draft("origin","观星草稿");
                store.begin("daily","two","明天出发");
                store.finish("two","{}","明天见。","","NEUTRAL",store.version(),true,List.of());
                store.draft("daily","日常草稿");
                store.putSetting("active-session","origin");
                return null;
            }).get();
            var window = openWorkbench(registry, 900, 560);
            try {
                await(() -> editor(root(window)).getText().equals("观星草稿") && selectedAction(window)!=null);
                fx(() -> {capture(root(window),"sidebar-portrait");return null;});
                clickRemoval(window,"删除会话");
                fx(() -> {
                    assertEquals("周末的观星计划",((Label)root(window).lookup("#removal-title")).getText());
                    assertEquals("删除后不可恢复。", ((Label)root(window).lookup(".removal-message")).getText());
                    capture(root(window),"sidebar-removal");
                    return null;
                });
                press(window,"removal-cancel");
                assertEquals(2,registry.sessions().get().size());
                assertEquals(1,registry.read(s->s.allMemories().size()).get());
                assertEquals("观星草稿",fx(()->editor(root(window)).getText()));
                try (var db=java.sql.DriverManager.getConnection("jdbc:sqlite:"+data.resolve("conversations.sqlite"));
                     var sql=db.createStatement()) {
                    sql.execute("CREATE TRIGGER reject BEFORE DELETE ON sessions BEGIN SELECT RAISE(ABORT,'test'); END");
                    clickRemoval(window,"删除会话");
                    press(window,"removal-confirm");
                    await(() -> available(window,"removal-confirm") && root(window).lookup(".removal-error").isVisible());
                    assertEquals(2,registry.sessions().get().size());
                    sql.execute("DROP TRIGGER reject");
                }
                press(window,"removal-confirm");
                await(() -> root(window).lookup("#session-removal")==null && editor(root(window))!=null
                        && "日常草稿".equals(editor(root(window)).getText()) && selectedAction(window)!=null);
                assertEquals("daily",registry.active().get());
                assertEquals(1,registry.sessions().get().size());
                assertTrue(registry.read(s->s.allMemories().isEmpty()).get());
                assertFalse(fx(()->text(root(window))).contains("望远镜"));
                press(window,"workbench-memory");
                await(() -> memory()!=null && memory().getScene().lookup("#memory-history-preview") instanceof TextArea a
                        && a.getText().contains("明天见"));
                assertTrue(fx(()->memory().getScene().lookup("#memory-delete-session").isDisabled()));
                clickRemoval(window,"清空记录");
                fx(() -> {
                    assertEquals("日常通讯", ((Label)root(window).lookup("#removal-title")).getText());
                    assertEquals("清空后不可恢复。", ((Label)root(window).lookup(".removal-message")).getText());
                    capture(root(window),"sidebar-clear");
                    return null;
                });
                press(window,"removal-confirm");
                await(() -> editor(root(window))!=null && editor(root(window)).getText().isEmpty()
                        && !text(root(window)).contains("明天见") &&
                        ((TextArea)memory().getScene().lookup("#memory-history-preview")).getText().isEmpty());
                fx(() -> { ((Button)memory().getScene().lookup("#memory-temporary")).fire();return null; });
                await(() -> selectedAction(window)!=null && "关闭临时聊天".equals(selectedAction(window).getAccessibleText()));
                clickRemoval(window,"关闭临时聊天");
                assertEquals("关闭后不可恢复。", fx(() -> ((Label)root(window).lookup(".removal-message")).getText()));
                press(window,"removal-confirm");
                await(() -> ((ListView<?>)root(window).lookup("#workbench-sessions")).getItems().size()==1);
                assertTrue(client.calls.isEmpty());
                System.out.println("CLOSURE_SIDEBAR_DELETE_PASS cancel=true retry=true daily=true temporary=true");
            } finally {
                fx(()->{if(memory()!=null)memory().close();return null;});
                edt(()->{window.dispose();return null;});
            }
        }
        try(var store=new ConversationStore(data)){
            assertEquals(1,store.sessions().size());
            assertTrue(store.transcript("daily",false).isEmpty());
            assertTrue(store.session("daily").draft().isEmpty());
            assertTrue(store.allMemories().isEmpty());
        }
    }

    private static Button selectedAction(WorkbenchWindow window) {
        var list=(ListView<?>)root(window).lookup("#workbench-sessions");
        for (var node:list.lookupAll(".list-cell")) {
            if (node instanceof ListCell<?> cell && !cell.isEmpty() && cell.isSelected()
                    && cell.getItem()==list.getSelectionModel().getSelectedItem())
                return (Button)cell.lookup(".session-remove");
        }
        return null;
    }

    private static void clickRemoval(WorkbenchWindow window,String label) throws Exception {
        fx(()->{
            var button=selectedAction(window);
            assertNotNull(button);
            assertTrue(button.isVisible() && !button.isDisabled());
            assertEquals(label,button.getAccessibleText());
            button.fire();
            return null;
        });
        await(()->available(window,"removal-confirm"));
        assertEquals(label, fx(() -> ((Button)root(window).lookup("#removal-confirm")).getText()));
    }

    private WorkbenchWindow openWorkbench(Conversations registry, int width, int height) throws Exception {
        var window = edt(() -> {
            var w = new WorkbenchWindow(registry, null, false, CharacterActivityListener.NONE);
            w.setSize(width, height);
            w.setVisible(true);
            return w;
        });
        window.whenReady().get(12, TimeUnit.SECONDS);
        await(() -> editor(root(window)) != null);
        return window;
    }

    private static boolean available(WorkbenchWindow window, String id) {
        var node = root(window).lookup("#" + id);
        return node != null && !node.isDisabled();
    }

    private static void press(WorkbenchWindow window, String id) throws Exception {
        fx(() -> {
            assertTrue(available(window, id), id);
            ((Button)root(window).lookup("#" + id)).fire();
            return null;
        });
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
