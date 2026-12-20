package app.ui.chat;

import app.service.ChatService;
import app.character.CharacterActivityListener;
import app.ui.UiFonts;
import app.service.AssistantSpeechService;
import app.service.ChatSpeechController;
import app.voice.VoiceProfileRegistry;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static app.ui.chat.ChatWindowLifecycleTest.fx;
import static app.ui.chat.ChatWindowLifecycleTest.swing;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativeWorkbenchTest", matches = "true")
class WorkbenchWindowTest {
    @TempDir Path temporary;
    private WorkbenchWindow window;
    private final List<ChatWindowLifecycleTest.Client> clients = new ArrayList<>();
    private final List<ChatService> services = new ArrayList<>();
    private String previousMascotDirectory;
    private final BlockingQueue<String> spoken = new LinkedBlockingQueue<>();
    private final AtomicInteger speechStops = new AtomicInteger();
    private ChatSpeechController speech;
    private final AtomicInteger activeRequests = new AtomicInteger();

    @AfterEach
    void dispose() throws Exception {
        if (window == null) return;
        swing(() -> {
            window.dispose();
            return null;
        });
        await(() -> clients.stream().allMatch(client -> client.closed.get()));
        if (speech != null) speech.close();
        if (previousMascotDirectory == null) System.clearProperty("closure.workbenchMascotDirectory");
        else System.setProperty("closure.workbenchMascotDirectory", previousMascotDirectory);
    }

    private void prepareSpeech() {
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic", temporary.resolve("unused.wav"), "Synthetic", "zh")),
                message -> {}, true);
        speech = new ChatSpeechController(new AssistantSpeechService() {
            @Override public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
                spoken.add(text);
                return new CompletableFuture<>();
            }
            @Override public void stop() { speechStops.incrementAndGet(); }
        }, profiles, true, message -> {});
    }

    private TextArea material(String id) { return (TextArea)view().lookup("#review-" + id); }
    private ListView<?> materials() { return (ListView<?>)view().lookup("#review-files"); }
    private Label reviewStatus() { return (Label)view().lookup("#review-status"); }
    private void range(String from, String to) {
        ((javafx.scene.control.TextField)view().lookup("#review-from")).setText(from);
        ((javafx.scene.control.TextField)view().lookup("#review-to")).setText(to);
    }
    private void assertFullyVisible(String id) {
        var label = (javafx.scene.control.Labeled)view().lookup("#" + id);
        assertTrue(label.getWidth() + 1 >= label.prefWidth(-1), id + " should not be truncated");
        var bounds = label.localToScene(label.getBoundsInLocal());
        assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= view().getWidth() + 1,
                id + " is outside the workbench");
    }

    private void readyReview() throws Exception {
        fx(() -> { button("workbench-project-review").fire(); return null; });
        await(() -> button("review-add") != null && !button("review-add").isDisabled());
    }

    private void openStructure() throws Exception {
        fx(() -> { button("review-structure").fire(); return null; });
        await(() -> material("structure-text") != null && !button("review-attach").isDisabled());
    }

    @Test void followUpsRetainTextAndOnlyTheCurrentForegroundReplyGetsOneVoiceRequest() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        swing(() -> {
            window = new WorkbenchWindow(() -> {
                var client = new ChatWindowLifecycleTest.Client();
                var service = new ChatService(client);
                clients.add(client);
                services.add(service);
                return service;
            }, speech);
            window.setVisible(true);
            return null;
        });
        window.whenReady().get(10, TimeUnit.SECONDS);
        var client = fx(clients::getFirst);
        send("先读第一句。");
        client.take().finish("第一句。");
        assertEquals("第一句。", spoken.poll(5, TimeUnit.SECONDS));
        int before = speechStops.get();
        send("追问。");
        assertEquals(before + 1, speechStops.get(), "Stop on submit before any reply arrives");
        var inFlight = client.take();
        send("接着问。");
        send("最后一条。");
        assertFalse(inFlight.cancelled().isDone());
        inFlight.finish("较早。");
        var queued = client.take();
        queued.finish("中间。");
        var current = client.take();
        assertTrue(current.request().getMessages().stream().anyMatch(m -> m.getContent().contains("较早。")));
        await(() -> shows("较早。") && shows("中间。"));
        assertTrue(spoken.isEmpty());
        current.finish("最新。");
        assertEquals("最新。", spoken.poll(5, TimeUnit.SECONDS));
        await(() -> services.getFirst().completedTurns().size() == 4);
        before = speechStops.get();
        fx(() -> { button("workbench-stop").fire(); return null; });
        assertEquals(before + 1, speechStops.get());

        send("切走再切回。");
        var switched = client.take();
        fx(() -> {
            button("workbench-new-session").fire();
            assertEquals(2, sessions().getItems().size());
            sessions().getSelectionModel().select(1);
            return null;
        });
        switched.finish("切换。");
        await(() -> shows("切换。"));
        assertTrue(spoken.isEmpty());

        send("正在等回复时隐藏。");
        var hidden = client.take();
        swing(() -> { window.setVisible(false); return null; });
        await(() -> !view().isVisible());
        swing(() -> { window.setVisible(true); return null; });
        await(() -> view().isVisible());
        hidden.finish("恢复。");
        await(() -> shows("恢复。"));
        assertTrue(spoken.isEmpty());

        send("旧问题。");
        var failed = client.take();
        send("新问题。");
        failed.listener().onError(new IOException("合成错误样例"));
        client.take().finish("仍可朗读。");
        assertEquals("仍可朗读。", spoken.poll(5, TimeUnit.SECONDS));
        await(() -> shows("仍可朗读。"));
        before = speechStops.get();
        swing(() -> { window.dispose(); return null; });
        int finalStops = before + 1;
        await(() -> speechStops.get() == finalStops);
        assertTrue(spoken.isEmpty());
        System.out.println("CLOSURE_FOLLOW_UP_PASS stopAtSend=true queueText=true latestOnly=true "
                + "switchBack=true hideBack=true failureRecovery=true disposed=true");
    }

    private Label suggestionLabel(String id) { return (Label)view().lookup("#review-" + id); }

    @Test void proposesOnlyForConfirmedSourcesAndShowsVerifiableFileDifferencesWithoutWriting() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        var project = Files.createDirectory(temporary.resolve("队列工具"));
        String code = "class Queue {\r\n    int head(List<Integer> xs) {\r\n"
                + "        return xs.getFirst();\r\n    }\r\n}\r\n";
        String usage = "int value = queue.head(null);\n";
        var first = Files.writeString(project.resolve("Queue.java"), code);
        var second = Files.writeString(project.resolve("Main.java"), usage);
        var created = new LinkedBlockingQueue<ChatWindowLifecycleTest.Client>();
        var registry = new app.memory.Conversations(temporary.resolve("sessions"), () -> {
            var client = new ChatWindowLifecycleTest.Client();
            created.add(client);
            return client;
        });
        try {
            swing(() -> {
                window = new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE);
                window.setSize(904, 590);
                window.setVisible(true);
                return null;
            });
            window.whenReady().get(10, TimeUnit.SECONDS);
            await(() -> editor() != null);
            var chat = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(chat);
            fx(() -> {
                view().setSourceChooser((directory, accept) -> accept.accept(List.of(first, second)));
                view().openProject(project);
                return null;
            });
            readyReview();
            fx(() -> { button("review-add").fire(); return null; });
            await(() -> materials().getItems().size() == 2);
            String payload = fx(() -> {
                materials().getSelectionModel().select(0);
                material("question").setText("空列表返回零，把调用示例也改成传入空列表。");
                range("2", "4");
                capture("proposal-select");
                assertFullyVisible("review-suggest");
                assertFullyVisible("review-check");
                button("review-suggest").fire();
                assertTrue(reviewStatus().getText().contains("不写文件"));
                assertTrue(created.isEmpty());
                button("review-edit").fire();
                assertTrue(created.isEmpty());
                button("review-suggest").fire();
                capture("proposal-consent");
                assertFullyVisible("review-send");
                String outgoing = material("payload").getText();
                assertFalse(outgoing.contains("class Queue"));
                assertFalse(outgoing.contains(project.toString()));
                assertFalse(material("payload").isEditable());
                var send = button("review-send");
                send.fire();
                send.fire();
                return outgoing;
            });
            var client = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(client);
            var call = client.take();
            assertEquals(payload, call.request().getMessages().getLast().getContent());
            assertTrue(call.request().getMessages().getFirst().getContent().contains("\"edits\""));
            call.listener().onToken("""
                    {"summary":"空列表返回零，调用处使用空列表代替空引用。","files":[
                      {"source":1,"edits":[{"first":3,"before":["        return xs.getFirst();"],
                        "after":["        if (xs.isEmpty()) return 0;","        return xs.getFirst();"],
                        "why":"先处理没有首元素的情况，其他列表沿用原逻辑。"}],
                       "tests":[{"step":"分别传入空列表和只含 7 的列表。","expect":"依次返回 0 和 7。"}]},
                      {"source":2,"edits":[{"first":1,"before":["int value = queue.head(null);"],
                        "after":["int value = queue.head(List.of());"],"why":"调用方提供一个有效的空列表。"}],
                       "tests":[{"step":"运行调用示例。","expect":"得到零，不再发生空引用异常。"}]}]}
                    """);
            call.listener().onComplete();
            await(() -> button("review-change-2") != null);
            fx(() -> {
                capture("proposal-files");
                assertFullyVisible("review-discard");
                assertFullyVisible("review-change-1");
                assertFullyVisible("review-change-2");
                assertEquals("        return xs.getFirst();", suggestionLabel("block-1-old-3").getText());
                assertEquals("        if (xs.isEmpty()) return 0;", suggestionLabel("block-1-new-3").getText());
                assertEquals("        return xs.getFirst();", suggestionLabel("block-1-new-4").getText());
                assertTrue(suggestionLabel("test-1").getText().contains("只含 7"));
                assertTrue(reviewStatus().getText().contains("尚未修改"));
                var whitespace = (javafx.scene.control.CheckBox)view().lookup("#review-whitespace");
                whitespace.fire();
                assertTrue(suggestionLabel("block-1-new-3").getText().startsWith("····"));
                whitespace.fire();
                button("review-change-2").fire();
                capture("proposal-tests");
                assertTrue(suggestionLabel("change-location").getText().contains("Main.java"));
                assertTrue(suggestionLabel("test-1").getText().contains("调用示例"));
                assertNull(suggestionLabel("block-1-old-3"));
                assertEquals("int value = queue.head(List.of());", suggestionLabel("block-1-new-1").getText());
                button("review-discard").fire();
                assertNull(view().lookup("#review-proposal"));
                assertEquals(2, materials().getItems().size());
                assertNull(button("review-send"));
                assertTrue(created.isEmpty());
                button("review-suggest").fire();
                button("review-send").fire();
                return null;
            });
            var other = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(other);
            var secondCall = other.take();
            secondCall.listener().onToken("{\"summary\":\"需要明确空值约定。\",\"files\":[]}");
            secondCall.listener().onComplete();
            await(() -> button("review-discard") != null && suggestionLabel("proposal-summary") != null);
            fx(() -> {
                assertTrue(suggestionLabel("proposal-summary").getText().contains("约定"));
                assertNull(button("review-change-1"));
                capture("proposal-no-change");
                button("review-discard").fire();
                button("review-suggest").fire();
                button("review-send").fire();
                return null;
            });
            var malformed = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(malformed);
            var bad = malformed.take();
            bad.listener().onToken("{\"files\":[],\"summary\":\"不应出现的内容\",\"command\":\"bad\"}");
            bad.listener().onComplete();
            await(() -> button("review-suggest") != null && !button("review-suggest").isDisabled());
            fx(() -> {
                assertTrue(reviewStatus().getText().contains("无法核对"));
                assertFalse(reviewStatus().getText().contains("不应出现的内容"));
                assertNull(view().lookup("#review-proposal"));
                assertEquals(2, materials().getItems().size());
                button("review-clear").fire();
                assertTrue(materials().getItems().isEmpty());
                return null;
            });
            assertEquals(code, Files.readString(first));
            assertEquals(usage, Files.readString(second));
            assertTrue(chat.calls.isEmpty());
            assertTrue(client.calls.isEmpty());
            assertTrue(created.isEmpty());
            assertTrue(spoken.isEmpty());
            assertTrue(registry.read(s -> s.transcript("daily", false).isEmpty()).get(5, TimeUnit.SECONDS));
            System.out.println("CLOSURE_PROPOSAL_PASS confirmed=true twoFiles=true tests=true rejected=true untouched=true");
        } finally {
            if (window != null) {
                swing(() -> { window.dispose(); return null; });
                fx(() -> null);
            }
            registry.close();
        }
    }

    private javafx.scene.control.CheckBox pick(String id) {
        return (javafx.scene.control.CheckBox)view().lookup("#review-" + id);
    }

    private void requestEdits(BlockingQueue<ChatWindowLifecycleTest.Client> created) throws Exception {
        fx(() -> { button("review-add").fire(); return null; });
        await(() -> materials().getItems().size() == 2);
        fx(() -> {
            material("question").setText("把第一处返回值改成二，示例也同步修改。");
            button("review-suggest").fire();
            button("review-send").fire();
            return null;
        });
        var client = created.poll(5, TimeUnit.SECONDS);
        assertNotNull(client);
        var call = client.take();
        call.listener().onToken("""
                {"summary":"调整返回值及示例。","files":[
                  {"source":1,"edits":[{"first":2,"before":["    int value = 1;"],
                    "after":["    int value = 2;"],"why":"更新默认返回值。"}],
                   "tests":[{"step":"读取返回值。","expect":"得到二。"}]},
                  {"source":2,"edits":[{"first":1,"before":["expected 1"],
                    "after":["expected 2"],"why":"更新文档示例。"}],
                   "tests":[{"step":"核对示例。","expect":"与输出一致。"}]}]}
                """);
        call.listener().onComplete();
        await(() -> pick("pick-2") != null);
        assertTrue(client.calls.isEmpty());
    }

    private void commitEdits(String resultId) throws Exception {
        fx(() -> {
            Button commit = button("review-commit");
            assertFalse(commit.isDisabled());
            commit.fire();
            commit.fire();
            assertTrue(button("review-clear").isDisabled());
            assertNotNull(button("review-stop-execution"));
            return null;
        });
        await(() -> button(resultId) != null && suggestionLabel("state-1") != null);
    }

    @Test void explicitPerFileWriteAndUndoRetainOnlyLocalHistoryAndProtectLaterChanges() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        var root = Files.createDirectory(temporary.resolve("工程样例"));
        var other = Files.createDirectory(temporary.resolve("另一个目录"));
        String before = "class Service {\r\n    int value = 1;\r\n}\r\n";
        var source = Files.writeString(root.resolve("Service.java"), before);
        var example = Files.writeString(root.resolve("Example.txt"), "expected 1\n");
        var created = new LinkedBlockingQueue<ChatWindowLifecycleTest.Client>();
        var registry = new app.memory.Conversations(temporary.resolve("sessions"), () -> {
            var client = new ChatWindowLifecycleTest.Client();
            created.add(client);
            return client;
        });
        try {
            swing(() -> {
                window = new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE);
                window.setSize(904, 590);
                window.setVisible(true);
                return null;
            });
            window.whenReady().get(10, TimeUnit.SECONDS);
            await(() -> editor() != null);
            var chat = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(chat);
            fx(() -> {
                view().setSourceChooser((directory, accept) -> accept.accept(List.of(source, example)));
                view().openProject(root);
                return null;
            });
            readyReview();
            requestEdits(created);
            var position = fx(() -> {
                assertTrue(button("review-prepare").isDisabled());
                assertFalse(pick("pick-1").isSelected());
                assertFalse(pick("pick-2").isSelected());
                button("review-change-2").fire();
                assertTrue(button("review-prepare").isDisabled());
                pick("pick-1").fire();
                capture("edits-selection");
                var next = button("review-prepare");
                assertFullyVisible("review-prepare");
                var bounds = next.localToScene(next.getBoundsInLocal());
                next.fire();
                return bounds;
            });
            await(() -> button("review-commit") != null);
            var stale = fx(() -> {
                capture("edits-preview");
                assertFullyVisible("review-commit");
                assertFullyVisible("review-revise-plan");
                var button = button("review-commit");
                assertFalse(position.intersects(button.localToScene(button.getBoundsInLocal())));
                String diff = material("exact-changes").getText();
                assertTrue(diff.contains(root.toRealPath().toString()));
                assertTrue(diff.contains("Service.java"));
                assertFalse(diff.contains("Example.txt"));
                assertTrue(diff.contains("− 2 │     int value = 1;"));
                assertTrue(diff.contains("+ 2 │     int value = 2;"));
                assertFalse(material("exact-changes").isEditable());
                pick("plan-spaces").fire();
                assertTrue(material("exact-changes").getText().contains("····int"));
                view().lookup("#review-page").fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "",
                        KeyCode.ESCAPE, false, false, false, false));
                assertTrue(pick("pick-1").isSelected());
                button.fire();
                assertNull(button("review-commit"));
                button("review-prepare").fire();
                return button;
            });
            await(() -> button("review-commit") != null);
            fx(() -> { stale.fire(); return null; });
            assertEquals(before, Files.readString(source));
            commitEdits("review-record-1");
            assertEquals(before.replace("1;", "2;"), Files.readString(source));
            assertEquals("expected 1\n", Files.readString(example));
            fx(() -> {
                capture("edits-success");
                assertEquals("已写入", suggestionLabel("state-1").getText());
                assertNull(suggestionLabel("state-2"));
                assertNull(button("review-record-2"));
                assertTrue(button("review-undo-preview").isDisabled());
                assertFullyVisible("review-undo-preview");
                button("review-history-back").fire();
                assertEquals(1, materials().getItems().size());
                assertTrue(material("source").getText().contains("expected 1"));
                assertFalse(material("question").getText().isEmpty());
                view().openProject(other);
                return null;
            });
            readyReview();
            fx(() -> {
                button("review-history").fire();
                assertNull(button("review-record-1"));
                view().openProject(root);
                return null;
            });
            readyReview();
            fx(() -> { button("review-history").fire(); return null; });
            await(() -> pick("revert-1") != null);
            fx(() -> {
                pick("revert-1").fire();
                button("review-undo-preview").fire();
                return null;
            });
            await(() -> button("review-commit") != null);
            fx(() -> {
                capture("edits-reverse");
                assertTrue(button("review-commit").getText().contains("撤销"));
                assertTrue(material("exact-changes").getText().contains("+ 2 │     int value = 1;"));
                button("review-revise-plan").fire();
                assertTrue(pick("revert-1").isSelected());
                button("review-undo-preview").fire();
                return null;
            });
            await(() -> button("review-commit") != null);
            assertEquals(before.replace("1;", "2;"), Files.readString(source));
            commitEdits("review-record-2");
            assertEquals(before, Files.readString(source));
            fx(() -> {
                assertEquals("已撤销", suggestionLabel("state-1").getText());
                button("review-record-1").fire();
                assertNull(pick("revert-1"));
                button("review-history-back").fire();
                return null;
            });
            requestEdits(created);
            fx(() -> {
                pick("pick-1").fire();
                pick("pick-2").fire();
                button("review-prepare").fire();
                return null;
            });
            await(() -> button("review-commit") != null);
            commitEdits("review-record-3");
            assertEquals("expected 2\n", Files.readString(example));
            Files.writeString(example, "subsequent edit\n");
            fx(() -> {
                pick("revert-1").fire();
                pick("revert-2").fire();
                button("review-undo-preview").fire();
                return null;
            });
            await(() -> suggestionLabel("changed") != null);
            fx(() -> {
                capture("edits-changed");
                assertTrue(button("review-commit").isDisabled());
                assertTrue(suggestionLabel("changed").getText().contains("2"));
                assertTrue(material("exact-changes").getText().contains("【需重新核对】 文件 2   Example.txt"));
                button("review-revise-plan").fire();
                pick("revert-2").fire();
                button("review-undo-preview").fire();
                return null;
            });
            await(() -> button("review-commit") != null);
            Files.writeString(source, "// later edit\n");
            commitEdits("review-record-4");
            fx(() -> {
                capture("edits-conflict");
                assertEquals("冲突", suggestionLabel("state-1").getText());
                button("review-forget").fire();
                button("review-keep-records").fire();
                return null;
            });
            await(() -> button("review-record-4") != null);
            fx(() -> {
                button("review-forget").fire();
                button("review-forget-confirm").fire();
                assertNull(button("review-forget"));
                assertNull(button("review-record-1"));
                button("review-history-back").fire();
                return null;
            });
            assertEquals("// later edit\n", Files.readString(source));
            assertEquals("subsequent edit\n", Files.readString(example));
            Files.writeString(source, before);
            Files.writeString(example, "expected 1\n");
            requestEdits(created);
            fx(() -> { pick("pick-2").fire(); button("review-prepare").fire(); return null; });
            await(() -> button("review-commit") != null);
            fx(() -> {
                var old = button("review-commit");
                view().openProject(other);
                old.fire();
                return null;
            });
            readyReview();
            fx(() -> { view().openProject(root); return null; });
            readyReview();
            fx(() -> { button("review-history").fire(); return null; });
            await(() -> button("review-history-back") != null);
            assertNull(fx(() -> button("review-forget")));
            assertEquals(before, Files.readString(source));
            assertEquals("expected 1\n", Files.readString(example));
            assertTrue(created.isEmpty());
            assertTrue(chat.calls.isEmpty());
            assertTrue(spoken.isEmpty());
            assertTrue(registry.read(s -> s.transcript("daily", false).isEmpty()).get(5, TimeUnit.SECONDS));
            System.out.println("CLOSURE_LOCAL_EDITS_PASS explicit=true subset=true stale=true conflict=true undo=true");
        } finally {
            if (window != null) {
                swing(() -> { window.dispose(); return null; });
                fx(() -> null);
            }
            registry.close();
        }
    }

    @Test void navigatesOnlySelectedImportsLocallyAndExplicitlyAttachesTheSameSummary() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        var project = Files.createDirectories(temporary.resolve("物资管理"));
        var app = Files.createDirectories(project.resolve("src/app"));
        var lib = Files.createDirectories(project.resolve("src/inventory"));
        var first = Files.writeString(app.resolve("Orders.java"), "package app;\nimport inventory.Stock;\n\n"
                + "public class Orders {\n    Stock stock;\n}\n");
        var second = Files.writeString(lib.resolve("Stock.java"), "package inventory;\n\npublic record Stock(int count) {}\n");
        var third = Files.writeString(Files.createDirectory(project.resolve("audit")).resolve("Orders.java"),
                "package audit;\nimport inventory.Stock;\npublic class Orders {}\n");
        Files.writeString(lib.resolve("Hidden.java"), "package inventory;\npublic class Hidden {}\n");
        var other = Files.createDirectory(temporary.resolve("其他项目"));
        var created = new LinkedBlockingQueue<ChatWindowLifecycleTest.Client>();
        var registry = new app.memory.Conversations(temporary.resolve("dialogs"), () -> {
            var client = new ChatWindowLifecycleTest.Client();
            created.add(client);
            return client;
        });
        try {
            swing(() -> {
                window = new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE);
                window.setSize(904, 590);
                window.setVisible(true);
                return null;
            });
            window.whenReady().get(10, TimeUnit.SECONDS);
            await(() -> editor() != null);
            var chat = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(chat);
            fx(() -> {
                view().setSourceChooser((directory, accept) -> accept.accept(List.of(first, second, third)));
                view().openProject(project);
                return null;
            });
            readyReview();
            fx(() -> { button("review-add").fire(); return null; });
            await(() -> materials().getItems().size() == 3);
            fx(() -> {
                material("question").setText("订单依赖的库存类型在哪里声明？");
                return null;
            });
            openStructure();
            String summary = fx(() -> {
                var text = material("structure-text");
                String full = text.getText();
                assertTrue(full.contains("材料 1 第 2 行 → 材料 2"));
                assertFalse(full.contains("Hidden"));
                assertFalse(full.contains(project.toString()));
                assertFalse(text.isEditable());
                capture("project-structure");
                double initialX = text.localToScene(0, 0).getX();
                var order = button("review-structure-link-1-from");
                var audit = button("review-structure-link-2-from");
                assertTrue(order.getText().contains("1 · Orders.java"));
                assertTrue(audit.getText().contains("3 · Orders.java"));
                audit.fire();
                assertTrue(((Label)view().lookup("#review-structure-location")).getText().contains("audit/Orders.java"));
                assertTrue(text.getText().contains("package audit;"));
                assertFullyVisible("review-attach");
                assertFullyVisible("review-phase");
                button("review-structure-link-1-from").fire();
                assertEquals("2 │ import inventory.Stock;", text.getSelectedText());
                button("review-structure-link-1-to").fire();
                assertTrue(text.getSelectedText().contains("public record Stock"));
                capture("project-structure-type");
                assertEquals(initialX, text.localToScene(0, 0).getX(), 1.0);
                button("review-structure-link-1-package").fire();
                assertEquals("1 │ package inventory;", text.getSelectedText());
                button("review-structure-file-1").fire();
                assertTrue(text.getText().contains("Stock stock"));
                button("review-overview").fire();
                assertEquals(full, text.getText());
                button("review-structure-back").fire();
                button("review-check").fire();
                assertFalse(material("payload").getText().contains("结构摘要"));
                button("review-edit").fire();
                return full;
            });
            assertTrue(created.isEmpty());
            openStructure();
            fx(() -> {
                button("review-attach").fire();
                materials().getSelectionModel().select(0);
                assertTrue(button("review-structure").getText().contains("已附"));
                capture("project-structure-attached");
                assertFullyVisible("review-structure");
                assertFullyVisible("review-check");
                range("2", "5");
                assertEquals("查看结构", button("review-structure").getText());
                button("review-check").fire();
                assertFalse(material("payload").getText().contains("结构摘要"));
                button("review-edit").fire();
                return null;
            });
            openStructure();
            fx(() -> {
                assertTrue(button("review-structure-link-1-from").getText().contains("3 · Orders.java"));
                assertNull(button("review-structure-link-2-from"));
                assertFalse(material("structure-text").getText().contains("材料 1 第 2 行"));
                assertTrue(material("structure-text").getText().contains("材料 3 第 2 行"));
                button("review-structure-back").fire();
                range("1", "6");
                return null;
            });
            openStructure();
            fx(() -> { button("review-attach").fire(); return null; });
            openStructure();
            fx(() -> {
                assertEquals("移除结构摘要", button("review-attach").getText());
                button("review-attach").fire();
                assertEquals("查看结构", button("review-structure").getText());
                return null;
            });
            openStructure();
            String outgoing = fx(() -> {
                button("review-attach").fire();
                button("review-check").fire();
                assertTrue(material("payload").getText().endsWith(summary));
                return material("payload").getText();
            });
            assertTrue(created.isEmpty());
            assertTrue(chat.calls.isEmpty());
            fx(() -> { button("review-send").fire(); return null; });
            var model = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(model);
            var call = model.take();
            assertEquals(outgoing, call.request().getMessages().getLast().getContent());
            call.listener().onToken("""
                    {"observations":[{"source":1,"line":2,"text":"订单导入了库存类型。"},
                    {"source":2,"line":3,"text":"库存记录在这里声明。"}],
                    "hypotheses":[],"checks":["核对编译时使用的模块。"]}
                    """);
            call.listener().onComplete();
            await(() -> button("review-ref-2") != null);
            fx(() -> {
                button("review-ref-2").fire();
                assertTrue(material("evidence").getSelectedText().contains("public record Stock"));
                button("review-edit").fire();
                view().applyCss(); view().layout();
                button("review-remove-1").fire();
                assertEquals("查看结构", button("review-structure").getText());
                return null;
            });
            openStructure();
            fx(() -> { button("review-attach").fire(); view().openProject(other); return null; });
            readyReview();
            assertEquals("查看结构", fx(() -> button("review-structure").getText()));
            assertTrue(fx(() -> materials().getItems().isEmpty()));
            assertTrue(created.isEmpty());
            assertTrue(spoken.isEmpty());
        } finally {
            if (window != null) {
                swing(() -> { window.dispose(); return null; });
                fx(() -> null);
            }
            registry.close();
        }
    }

    private ListView<?> patchChoices() { return (ListView<?>)view().lookup("#review-changes"); }

    private void openChanges() throws Exception {
        fx(() -> { button("review-diff").fire(); return null; });
        await(() -> patchChoices() != null && !patchChoices().isDisabled());
    }

    private void takeChange(int index, int total) throws Exception {
        fx(() -> {
            patchChoices().getSelectionModel().select(index);
            button("review-take").fire();
            return null;
        });
        await(() -> materials() != null && materials().getItems().size() == total);
    }

    @Test void choosesVersionAndExcerptThenNavigatesToOldAndNewLinesInFrozenDiff() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        var repo = Files.createDirectories(temporary.resolve("工程部"));
        var folder = Files.createDirectories(repo.resolve("demo"));
        git(repo, "init", "-q");
        git(repo, "config", "user.name", "Fixture");
        git(repo, "config", "user.email", "fixture@example.invalid");
        git(repo, "config", "commit.gpgSign", "false");
        Path queue = folder.resolve("Queue.java");
        String preamble = "package sample;\n\nimport java.util.List;\n\nclass Queue {\n    int head(List<Integer> xs) {\n";
        String end = "    }\n}\n";
        Files.writeString(queue, preamble + "        if (xs.isEmpty()) return 0;\n        return xs.get(0);\n" + end);
        Path caller = Files.writeString(folder.resolve("Caller.java"), "new Queue().head(List.of());\n");
        Path sibling = Files.writeString(repo.resolve("Queue.java"), "sibling\n");
        Path other = Files.writeString(folder.resolve("Unrelated.java"), "other\n");
        git(repo, "add", "."); git(repo, "commit", "-qm", "initial");
        Files.writeString(queue, preamble + "        return xs.getFirst();\n" + end);
        git(repo, "add", "demo/Queue.java");
        Files.writeString(queue, preamble + "        return xs.getLast();\n" + end);
        Files.writeString(sibling, "sibling change\n");
        Files.writeString(other, "unrelated change\n");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var created = new LinkedBlockingQueue<ChatWindowLifecycleTest.Client>();
        var registry = new app.memory.Conversations(temporary.resolve("dialogs"), () -> {
            var client = new ChatWindowLifecycleTest.Client();
            created.add(client);
            return client;
        });
        try {
            swing(() -> {
                window = new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE);
                window.setSize(904, 590);
                window.setVisible(true);
                return null;
            });
            window.whenReady().get(10, TimeUnit.SECONDS);
            await(() -> editor() != null);
            var chat = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(chat);
            fx(() -> {
                view().setSourceChooser((directory, accept) -> accept.accept(List.of(caller)));
                view().openProject(folder);
                return null;
            });
            await(() -> !button("workbench-refresh-summary").isDisabled());
            readyReview();
            fx(() -> {
                view().applyCss(); view().layout();
                assertFullyVisible("review-add"); assertFullyVisible("review-diff");
                button("review-add").fire();
                return null;
            });
            await(() -> materials().getItems().size() == 1);
            openChanges();
            fx(() -> {
                assertEquals(3, patchChoices().getItems().size());
                assertTrue(button("review-take").isDisabled());
                var search = (javafx.scene.control.TextField)view().lookup("#review-filter");
                patchChoices().getSelectionModel().select(2);
                search.setText("QUE");
                assertEquals(2, patchChoices().getItems().size());
                assertTrue(button("review-take").isDisabled());
                search.clear();
                button("review-refresh").fire();
                return null;
            });
            await(() -> patchChoices() != null && !patchChoices().isDisabled());
            fx(() -> {
                patchChoices().getSelectionModel().select(0);
                capture("project-diff-choose");
                assertFullyVisible("review-phase");
                assertFullyVisible("review-take");
                return null;
            });
            takeChange(0, 2);
            fx(() -> {
                range("4", "6");
                assertTrue(material("source").getText().contains("− 旧7"));
                assertTrue(material("source").getText().contains("+ 新7"));
                material("question").setText("只看已暂存的改动，为什么空列表现在会报错？");
                material("error").setText("NoSuchElementException\n    at Queue.head(Queue.java:7)");
                return null;
            });
            openChanges();
            takeChange(1, 3);
            String payload = fx(() -> {
                assertTrue(material("source").getText().contains("getLast"));
                view().applyCss(); view().layout();
                button("review-remove-2").fire();
                materials().getSelectionModel().select(1);
                capture("project-diff-excerpt");
                button("review-check").fire();
                capture("project-diff-preview");
                return material("payload").getText();
            });
            assertTrue(created.isEmpty());
            assertTrue(chat.calls.isEmpty());
            for (String hidden : List.of("getLast", "demo/", "class Queue", "Unrelated", "sibling", "diff --git"))
                assertFalse(payload.contains(hidden), hidden);
            assertTrue(payload.contains("Caller.java"));
            assertTrue(payload.contains("已暂存差异 · Queue.java"));
            assertTrue(payload.contains("NoSuchElementException"));
            fx(() -> { button("review-send").fire(); return null; });
            var model = created.poll(10, TimeUnit.SECONDS);
            assertNotNull(model);
            var call = model.take();
            assertEquals(payload, call.request().getMessages().getLast().getContent());
            Files.writeString(queue, "later change\n");
            String answer = """
                    {"observations":[{"source":2,"line":4,"text":"原有的空列表判断在这次改动中被删除。"},
                    {"source":2,"line":6,"text":"新版直接取第一个元素。"},
                    {"source":1,"line":1,"text":"调用方传入了空列表。"}],
                    "hypotheses":["空列表没有首元素，可能触发了这次异常。"],"checks":["用空列表核对接口的返回约定。"]}
                    """;
            call.listener().onToken(answer);
            call.listener().onComplete();
            await(() -> button("review-ref-3") != null);
            fx(() -> {
                assertTrue(button("review-ref-1").getText().endsWith("− 旧7"));
                assertTrue(material("evidence").getSelectedText().contains("isEmpty"));
                button("review-ref-2").fire();
                assertTrue(button("review-ref-2").getText().endsWith("+ 新7"));
                assertTrue(material("evidence").getSelectedText().contains("getFirst"));
                assertFalse(material("evidence").getText().contains("later change"));
                capture("project-diff-result");
                button("review-ref-3").fire();
                assertTrue(material("evidence").getSelectedText().contains("List.of()"));
                button("review-edit").fire();
                button("review-check").fire();
                button("review-send").fire();
                return null;
            });
            await(() -> reviewStatus().getText().contains("未发送"));
            assertTrue(created.isEmpty());
            assertTrue(chat.calls.isEmpty());
            assertTrue(spoken.isEmpty());
            assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
            assertEquals("later change\n", Files.readString(queue));
        } finally {
            if (window != null) {
                swing(() -> { window.dispose(); return null; });
                fx(() -> null);
            }
            registry.close();
        }
    }

    @Test void projectAnalysisUsesOnlyReviewedLinesAndDiscardsLateRepliesOnSwitch() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        prepareSpeech();
        var folder = Files.createDirectories(temporary.resolve("示例项目/src"));
        git(folder.getParent(), "init", "-q");
        var first = Files.writeString(folder.resolve("Queue.java"), "未选择的开头\nclass Queue {\n"
                + "    int head(List<Integer> xs) {\n        return xs.getFirst();\n    }\n}\n");
        var second = Files.writeString(folder.resolve("Checkout.java"), "var queue = new Queue();\nqueue.head(List.of());\n");
        var third = Files.writeString(folder.resolve("Debug.java"), "准备移除的内容");
        Files.writeString(folder.resolve("Ignored.java"), "未选择的其他文件");
        var other = Files.createDirectories(temporary.resolve("另一个项目/src"));
        var next = Files.writeString(other.resolve("Queue.java"), "另一个项目的文件");
        var picks = new java.util.concurrent.atomic.AtomicReference<>(List.of(first, second, third));
        var created = new LinkedBlockingQueue<ChatWindowLifecycleTest.Client>();
        var registry = new app.memory.Conversations(temporary.resolve("dialogs"), () -> {
            var client = new ChatWindowLifecycleTest.Client();
            created.add(client);
            return client;
        });
        try {
            registry.read(store -> {
                store.draft("daily", "原会话草稿");
                store.remember("", "旧偏好", "记忆不自动附带", "manual:fixture", 0);
                return null;
            }).get(5, TimeUnit.SECONDS);
            swing(() -> {
                window = new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE);
                window.setSize(904, 590);
                window.setVisible(true);
                return null;
            });
            window.whenReady().get(10, TimeUnit.SECONDS);
            await(() -> editor() != null && "原会话草稿".equals(editor().getText()));
            var chat = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(chat);
            fx(() -> {
                view().setSourceChooser((directory, accept) -> {
                    assertEquals(picks.get().getFirst().getParent(), directory);
                    accept.accept(picks.get());
                });
                view().openProject(folder);
                return null;
            });
            await(() -> !button("workbench-refresh-summary").isDisabled());
            readyReview();
            fx(() -> { button("review-add").fire(); return null; });
            await(() -> materials().getItems().size() == 3);
            fx(() -> {
                view().applyCss(); view().layout();
                button("review-remove-2").fire();
                assertEquals(2, materials().getItems().size());
                materials().getSelectionModel().select(0);
                material("question").setText("为什么在队列为空时失败？");
                material("error").setText("NoSuchElementException\n    at Queue.head(Queue.java:4)");
                range("4", "2");
                button("review-check").fire();
                assertNull(material("payload"));
                range("2", "5");
                assertFalse(material("source").getText().contains("开头"));
                capture("project-review-narrow");
                assertFullyVisible("review-heading");
                assertFullyVisible("review-phase");
                var check = button("review-check");
                var priorArea = check.localToScene(check.getBoundsInLocal());
                assertTrue(material("source").getWidth() > 370);
                assertTrue(material("source").getHeight() > 95);
                button("review-check").fire();
                assertTrue(material("payload").getText().contains("NoSuchElementException"));
                button("review-edit").fire();
                assertEquals(2, materials().getItems().size());
                button("review-check").fire();
                capture("project-confirm-narrow");
                assertFullyVisible("review-phase");
                var send = button("review-send");
                assertFalse(priorArea.intersects(send.localToScene(send.getBoundsInLocal())),
                        "Double click on review may never send the request");
                assertFalse(material("payload").isEditable());
                return null;
            });
            assertTrue(created.isEmpty());
            Files.writeString(first, Files.readString(first) + "又有编辑\n");
            fx(() -> { button("review-send").fire(); return null; });
            await(() -> reviewStatus().getText().contains("未发送"));
            assertTrue(created.isEmpty());
            fx(() -> {
                button("review-clear").fire();
                assertFalse(material("question").isUndoable());
                assertFalse(material("error").isUndoable());
                return null;
            });
            assertEquals(0, fx(() -> materials().getItems().size()));
            picks.set(List.of(first, second));
            fx(() -> { button("review-add").fire(); return null; });
            await(() -> materials().getItems().size() == 2);
            String payload = fx(() -> {
                materials().getSelectionModel().select(0);
                range("2", "5");
                material("question").setText("为什么在队列为空时失败？");
                material("error").setText("NoSuchElementException\n    at Queue.head(Queue.java:4)");
                button("review-check").fire();
                String text = material("payload").getText();
                button("review-send").fire();
                assertNull(button("review-send"));
                return text;
            });
            var model = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(model);
            var call = model.take();
            var messages = call.request().getMessages();
            assertEquals(2, messages.size());
            assertEquals(payload, messages.getLast().getContent());
            for (String absent : List.of("准备移除", "未选择", "记忆不自动附带", "原会话草稿", temporary.toString(), "又有编辑"))
                assertFalse(payload.contains(absent), absent);
            String answer = """
                    {"observations":[{"source":1,"line":4,"text":"这里直接取列表的第一个元素。"},
                    {"source":2,"line":2,"text":"调用方传入的是空列表。"}],
                    "hypotheses":["队列为空时没有首元素，可能触发这次异常。"],
                    "checks":["用空列表复现，再确认空队列应该返回什么。"]}
                    """;
            call.listener().onToken(answer);
            call.listener().onComplete();
            await(() -> button("review-ref-2") != null);
            fx(() -> {
                assertTrue(material("evidence").getSelectedText().contains("getFirst"));
                button("review-ref-2").fire();
                assertTrue(material("evidence").getSelectedText().contains("queue.head"));
                assertFalse(material("evidence").isEditable());
                capture("project-analysis-narrow");
                assertFullyVisible("review-phase");
                return null;
            });
            assertTrue(chat.calls.isEmpty());
            assertTrue(created.isEmpty());
            assertTrue(spoken.isEmpty());
            assertTrue(registry.read(s -> s.transcript("daily", false).isEmpty()).get(5, TimeUnit.SECONDS));
            assertEquals(1, registry.read(s -> s.memories("").size()).get(5, TimeUnit.SECONDS));
            fx(() -> {
                button("review-edit").fire();
                button("review-check").fire();
                button("review-send").fire();
                return null;
            });
            var delayed = created.poll(5, TimeUnit.SECONDS);
            assertNotNull(delayed);
            var stale = delayed.take();
            fx(() -> { view().openProject(other); return null; });
            stale.cancelled().get(5, TimeUnit.SECONDS);
            assertEquals("原会话草稿", fx(() -> editor().getText()));
            picks.set(List.of(next));
            readyReview();
            stale.listener().onToken(answer);
            stale.listener().onComplete();
            fx(() -> {
                assertEquals(0, materials().getItems().size());
                assertTrue(material("question").getText().isEmpty());
                assertTrue(material("error").getText().isEmpty());
                assertNull(button("review-ref-1"));
                button("review-add").fire();
                return null;
            });
            await(() -> material("source").getText().contains("另一个项目的文件"));
            swing(() -> { window.setVisible(false); return null; });
            await(() -> view().lookup("#review-page") == null);
            assertFalse(Files.readString(second).isBlank());
            assertEquals("另一个项目的文件", Files.readString(next));
        } finally {
            if (window != null) {
                swing(() -> { window.dispose(); return null; });
                fx(() -> null);
            }
            registry.close();
        }
    }

    @Test
    void workbenchRetainsSessionsAndPreviewsOnlySelectedProjectChanges() throws Exception {
        previousMascotDirectory = System.getProperty("closure.workbenchMascotDirectory");
        if (previousMascotDirectory == null) {
            Path mascot = Files.createDirectory(temporary.resolve("mascot"));
            BufferedImage sheet = new BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB);
            var graphics = sheet.createGraphics();
            try {
                graphics.setColor(java.awt.Color.MAGENTA);
                graphics.fillRect(0, 0, 20, 20);
                graphics.setColor(java.awt.Color.CYAN);
                graphics.fillRect(20, 0, 20, 20);
            } finally { graphics.dispose(); }
            ImageIO.write(sheet, "png", mascot.resolve("idle-test.png").toFile());
            Files.writeString(mascot.resolve("idle.properties"),
                    "image=idle-test.png\nwidth=20\nheight=20\ncolumns=2\nframes=2\nfps=12\n");
            System.setProperty("closure.workbenchMascotDirectory", mascot.toString());
        }
        Path project = Files.createDirectory(temporary.resolve("示例项目"));
        Path sources = Files.createDirectory(project.resolve("src"));
        String source = """
                package workspace;

                import java.nio.file.Path;

                record WorkspaceTask(String title, Path source) {
                    // Lambda 从这里预览项目文件。
                }
                """;
        Files.writeString(sources.resolve("WorkspaceTask.java"), source);
        Files.writeString(project.resolve("README.md"), "# 示例项目\n");
        Files.write(project.resolve("sample.bin"), new byte[] {0, 1, 2});
        Path unrelated = Files.writeString(temporary.resolve("outside.txt"), "outside the selected project");
        Files.createSymbolicLink(project.resolve("z-outside.txt"), unrelated);

        Files.writeString(sources.resolve("WorkspaceTask.java"),source.replace("Lambda 从这里预览项目文件。","初始内容。"));
        git(project,"init","-q");git(project,"config","user.name","Fixture");git(project,"config","user.email","fixture@example.invalid");git(project,"config","commit.gpgSign","false");
        git(project,"add","src","README.md","sample.bin");git(project,"commit","-qm","initial");
        Files.writeString(sources.resolve("WorkspaceTask.java"),source);Files.write(project.resolve("sample.bin"),new byte[]{0,3,4});

        prepareSpeech();

        swing(() -> {
            window = new WorkbenchWindow(() -> {
                var client = new ChatWindowLifecycleTest.Client();
                var service = new ChatService(client);
                clients.add(client);
                services.add(service);
                return service;
            }, speech, new CharacterActivityListener() {
                @Override public Runnable thinkingStarted() {
                    activeRequests.incrementAndGet();
                    return activeRequests::decrementAndGet;
                }
            });
            window.setVisible(true);
            assertTrue(window.isShowing());
            return null;
        });
        int initialWidth = swing(() -> window.getContentPane().getWidth());
        await(() -> Math.abs(view().getWidth() - initialWidth) <= 1);
        WorkbenchMascot mascot = fx(() -> (WorkbenchMascot) view().lookup("#workbench-mascot"));
        assertEquals("dsh-closure-pet", fx(() -> mascot.getProperties().get("source")));
        await(mascot::isPlaying);
        Rectangle2D firstFrame = fx(mascot::getViewport);
        await(() -> !firstFrame.equals(mascot.getViewport()));
        swing(() -> { window.setVisible(false); return null; });
        await(() -> !mascot.isPlaying());
        Rectangle2D pausedFrame = fx(mascot::getViewport);
        TimeUnit.MILLISECONDS.sleep(200);
        assertEquals(pausedFrame, fx(mascot::getViewport));
        swing(() -> { window.setVisible(true); return null; });
        await(mascot::isPlaying);
        fx(() -> {
            var brand = (Label) view().lookup(".workbench-brand");
            assertEquals("Closure Display", brand.getFont().getFamily());
            var section = (Label) view().lookup(".workbench-title");
            assertEquals(UiFonts.DEFAULT_FAMILY, section.getFont().getFamily());
            assertNotNull(view().lookup(".workbench-welcome"));
            assertButtonGraphic("workbench-new-session");
            assertButtonGraphic("workbench-project-entry");
            assertSame(WorkbenchTheme.DIRECTORY, ((ImageView) button("workbench-project-entry").getGraphic()).getImage());
            assertFalse(filesToggle().isSelected());
            assertNull(files());
            capture("workbench-welcome");
            ToggleButton sidebar = (ToggleButton) view().lookup("#workbench-toggle-navigation");
            double widthWithSidebar = conversationWidth();
            sidebar.fire();
            assertNull(sessions());
            assertTrue(conversationWidth() > widthWithSidebar);
            sidebar.fire();
            assertEquals(1, sessions().getItems().size());
            return null;
        });

        String firstPrompt = "Lambda 启动检查\n帮我核对桌宠入口和项目文件预览。";
        fx(() -> {
            TextArea input = editor();
            input.setText("Lambda 启动检查");
            input.end();
            pressEnter(input, true);
            assertEquals("Lambda 启动检查\n", input.getText());
            input.appendText("帮我核对桌宠入口和项目文件预览。");
            pressEnter(input, false);
            assertSame(input, editor());
            ChatView chat = (ChatView) view().lookup(".workbench-chat");
            assertSame(composer(), chat.getBottom());
            return null;
        });
        var first = fx(clients::getFirst).take();
        await(() -> activeRequests.get() == 1);
        assertEquals(firstPrompt, first.request().getMessages().getLast().getContent());

        fx(() -> {
            assertNull(view().lookup(".workbench-welcome"));
            ((Button) view().lookup("#workbench-new-session")).fire();
            assertEquals(2, sessions().getItems().size());
            assertNotNull(view().lookup(".workbench-welcome"));
            return null;
        });
        send("这条写给另一段会话。");
        var other = fx(clients::getLast).take();
        assertEquals(2, other.request().getMessages().size());
        fx(() -> {
            button("workbench-stop").fire();
            return null;
        });
        other.cancelled().get(5, TimeUnit.SECONDS);
        await(() -> activeRequests.get() == 1);
        assertFalse(first.cancelled().isDone());

        String answer = "先从桌宠右键菜单打开 Lambda，再选择示例项目。打开 src/WorkspaceTask.java，确认能看到中文注释。";
        first.finish(answer);
        await(() -> services.getFirst().completedTurns().size() == 1);
        await(() -> activeRequests.get() == 0);
        fx(() -> {
            assertFalse(shows(answer));
            assertTrue(spoken.isEmpty(),"An off-screen conversation must retain text without speaking");
            sessions().getSelectionModel().select(1);
            return null;
        });
        await(() -> shows(answer));

        fx(() -> {
            capture("workbench-focus");
            double focusedWidth = conversationWidth();
            filesToggle().fire();
            assertTrue(conversationWidth() < focusedWidth);
            assertNotNull(files());
            assertButtonGraphic("workbench-open-project");
            assertSame(WorkbenchTheme.ADD_PROJECT, ((ImageView) button("workbench-open-project").getGraphic()).getImage());
            var readOnly = (Label) view().lookup("#workbench-read-only");
            assertNotNull(readOnly.getGraphic());
            assertEquals("只读", readOnly.getText());
            view().openProject(project);
            return null;
        });
        await(() -> files().getItems().size() == 3);
        fx(() -> {
            assertEquals("示例项目", button("workbench-project-entry").getText());
            view().applyCss(); view().layout();
            assertSame(WorkbenchTheme.OPEN_DIRECTORY, ((ImageView) button("workbench-project-entry").getGraphic()).getImage());
            assertNotNull(files().lookup(".glyph-file"));
            selectChange("z-outside.txt");
            return null;
        });
        await(() -> preview().getText().contains("符号链接"));assertFalse(fx(()->preview().getText()).contains("outside the selected project"));
        fx(() -> {selectChange("sample.bin");return null;});await(()->preview().getText().contains("Binary files"));
        fx(() -> {selectChange("src/WorkspaceTask.java");return null;});
        await(() -> preview().getText().contains("+                    // Lambda 从这里预览项目文件。") || preview().getText().contains("Lambda 从这里预览项目文件。"));
        assertTrue(fx(()->preview().getText()).contains("-"));assertFalse(fx(()->preview().isEditable()));
        Files.writeString(sources.resolve("WorkspaceTask.java"),source.replace("Lambda 从这里预览项目文件。","刷新后的注释。"));
        fx(()->{button("workbench-refresh-summary").fire();return null;});await(()->preview().getText().contains("刷新后的注释。"));
        Path plain=Files.createDirectory(temporary.resolve("无 Git 项目"));
        fx(()->{view().openProject(plain);return null;});await(()->shows("此目录未使用 Git，暂无改动摘要。"));
        fx(()->{view().openProject(plain);view().openProject(project);return null;});await(()->files().getItems().size()==3);
        fx(()->{selectChange("src/WorkspaceTask.java");return null;});await(()->preview().getText().contains("刷新后的注释。"));
        fx(() -> {filesToggle().fire();assertNull(files());button("workbench-project-entry").fire();assertTrue(filesToggle().isSelected());return null;});
        await(()->files()!=null && files().getItems().size()==3 && preview().getText().contains("刷新后的注释。") && !button("workbench-refresh-summary").isDisabled());

        // Capture the ready summary before JFXPanel is temporarily hidden by the restore check.
        fx(() -> { capture("workbench-preview"); return null; });

        swing(() -> {
            window.setVisible(false);
            window.setVisible(true);
            assertTrue(window.isShowing());
            return null;
        });
        fx(() -> {
            assertEquals(2, sessions().getItems().size());
            assertTrue(shows(answer));
            assertTrue(preview().getText().contains("刷新后的注释。"));
            return null;
        });

        swing(() -> {
            window.setSize(window.getMinimumSize());
            return null;
        });
        await(() -> view().getWidth() <= window.getMinimumSize().width);
        fx(() -> {
            view().layout();
            for (String id : List.of("workbench-send", "workbench-stop", "workbench-open-project")) {
                Button action = button(id);
                assertTrue(action.getWidth() >= action.prefWidth(-1) - 1);
            }
            capture("workbench-narrow");
            return null;
        });

        // The first live frame can arrive after a project and its diff are already open.
        var frame = app.character.animation.sprite.SpriteModel.local().frame("idle", 0);
        swing(() -> { window.showPetFrame(frame); return null; });
        await(() -> view().lookup("#workbench-pet-dock") != null && preview() != null);
        fx(() -> {
            capture("workbench-docked-narrow");
            assertFullyVisible("workbench-summary-heading");
            assertFullyVisible("workbench-project-review");
            assertFullyVisible("workbench-refresh-summary");
            assertEquals("刷新项目摘要", button("workbench-refresh-summary").getAccessibleText());
            assertEquals(3, files().getItems().size());
            assertTrue(preview().getText().contains("刷新后的注释。"));
            assertFalse(preview().isEditable());
            assertTrue(files().getHeight() >= 54 && preview().getHeight() >= 52);
            var container = (javafx.scene.control.ScrollPane) view().lookup(".workbench-docked-summary");
            assertTrue(container.getContent().getLayoutBounds().getHeight() <= container.getViewportBounds().getHeight() + 1,
                    "At minimum size the list and preview should fit before a notice appears");
            var model = view().lookup("#workbench-mascot");
            var position = model.localToScene(model.getBoundsInLocal());
            view().showResetNotice("博士，项目改动已经更新。".repeat(20), javafx.util.Duration.seconds(15));
            capture("workbench-docked-notice");
            var summary = view().lookup(".workbench-docked-summary");
            var dock = view().lookup("#workbench-pet-dock");
            assertTrue(summary.localToScene(summary.getLayoutBounds()).getMaxY()
                    <= dock.localToScene(dock.getLayoutBounds()).getMinY());
            assertEquals(position, model.localToScene(model.getBoundsInLocal()));
            view().hidePetBubble();
            return null;
        });
        swing(() -> { window.setSize(1260, 780); return null; });
        await(() -> view().getWidth() >= 1259);
        fx(() -> {
            capture("workbench-docked-preview");
            var summary = view().lookup("#workbench-summary-pane");
            var column = view().lookup(".workbench-companion-column");
            double fraction = summary.getLayoutBounds().getHeight() / column.getLayoutBounds().getHeight();
            assertTrue(fraction >= .45 && fraction <= .56, "Populated summary should use about half the column");
            assertSame(summary, column.lookup("#workbench-summary-pane"));
            for (String selector : List.of("#workbench-summary-totals", ".workbench-added", ".workbench-removed")) {
                var label = (Label) summary.lookup(selector);
                assertEquals(label.getText(), ((javafx.scene.text.Text) label.lookup(".text")).getText(),
                        "The narrow column must show the change counts");
            }
            return null;
        });

        send("刚才先检查什么？");
        var next = fx(clients::getFirst).take();
        assertEquals(4, next.request().getMessages().size());
        assertEquals(answer, next.request().getMessages().get(2).getContent());
        next.finish("先确认 Lambda 能正常打开。");
        await(() -> services.getFirst().completedTurns().size() == 2);
        assertEquals("先确认 Lambda 能正常打开。", spoken.poll(5, TimeUnit.SECONDS));
        int previousStops = speechStops.get();
        swing(() -> { window.setVisible(false); return null; });
        await(() -> speechStops.get() > previousStops);
        System.out.println("CLOSURE_WORKBENCH_NATIVE_PASS speech=true mascot=true layout=true theme=true sessions=true multiline=true restore=true preview=true gitChanges=true refresh=true nonGit=true readOnly=true");
    }

    private void assertButtonGraphic(String id) {
        var graphic = assertInstanceOf(ImageView.class, button(id).getGraphic());
        assertFalse(graphic.getImage().isError());
        assertTrue(graphic.getImage().getWidth() > 0);
    }

    private void selectChange(String path) { files().getSelectionModel().select(files().getItems().stream().filter(c->c.path().equals(path)).findFirst().orElseThrow()); }
    private static void git(Path directory,String...args)throws Exception {
        var argv=new ArrayList<>(List.of("git","-c","core.hooksPath=/dev/null"));argv.addAll(List.of(args));var builder=new ProcessBuilder(argv).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL","/dev/null");var process=builder.start();String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.waitFor(),output);
    }
    private void capture(String name) throws IOException {

        view().applyCss();
        view().layout();
        Path screenshot = Path.of("target", name + ".png").toAbsolutePath();
        Files.createDirectories(screenshot.getParent());
        assertTrue(ImageIO.write(SwingFXUtils.fromFXImage(view().snapshot(null, null), null),
                "png", screenshot.toFile()));
        System.out.println("Workbench screenshot " + screenshot);
    }

    private WorkbenchView view() {
        JFXPanel panel = (JFXPanel) window.getContentPane();
        return (WorkbenchView) panel.getScene().getRoot();
    }

    private ListView<?> sessions() {
        return (ListView<?>) view().lookup("#workbench-sessions");
    }

    private ListView<ProjectChanges.Change> files() {
        return (ListView<ProjectChanges.Change>) view().lookup("#workbench-changes-list");
    }

    private TextArea preview() {
        return (TextArea) view().lookup("#workbench-change-preview");
    }

    private TextArea editor() {
        return (TextArea) view().lookup("#workbench-editor");
    }

    private Button button(String id) {
        return (Button) view().lookup("#" + id);
    }

    private ToggleButton filesToggle() {
        return (ToggleButton) view().lookup("#workbench-toggle-summary");
    }

    private double conversationWidth() {
        view().applyCss();
        view().layout();
        return ((Region) view().lookup(".workbench-conversation")).getWidth();
    }

    private ChatInputBar composer() {
        return (ChatInputBar) view().lookup(".workbench-composer");
    }

    private void send(String text) throws Exception {
        fx(() -> {
            editor().setText(text);
            button("workbench-send").fire();
            return null;
        });
    }

    private static void pressEnter(TextArea input, boolean shift) {
        input.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, shift, false, false, false));
    }

    private boolean shows(String text) {
        return view().lookupAll(".label").stream().anyMatch(node ->
                node instanceof Label label && text.equals(label.getText()) && label.isVisible());
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            TimeUnit.MILLISECONDS.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("Expected workbench state did not appear");
    }
}
