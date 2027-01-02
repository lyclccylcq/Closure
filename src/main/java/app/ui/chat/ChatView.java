package app.ui.chat;

import app.chat.model.AssistantReply;
import app.character.CharacterActivityListener;
import app.character.ChatActivity;
import app.chat.model.ChatMessage;
import app.chat.model.MessageRole;
import app.service.AssistantDisplayTextStreamExtractor;
import app.service.ChatService;
import app.service.ChatSpeechController;
import app.service.ChatSpeechTiming;
import app.service.ChatStreamListener;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.layout.Pane;
import javafx.util.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class ChatView extends BorderPane {
    private static final Duration REPLY_STREAM_INTERVAL=Duration.millis(95);

    private final ChatService chatService;
    private final ChatSpeechController.SpeechSession speechSession;
    private final VBox messageBox;
    private final ScrollPane scrollPane;
    private final ChatInputBar composer;
    private final ChatActivity characterActivity;
    private final Consumer<String> onUserMessage;
    private boolean speechActive;
    private final Set<ChatService.Request> pendingRequests=new HashSet<>();
    private final Set<StreamingContentRenderer> renderers=new HashSet<>();
    private volatile boolean disposed;
    private volatile long viewEpoch;
    private boolean docked;
    private Runnable releaseStore=()->{};
    private final Set<String> ownReferences=new HashSet<>(),shownReferences=new HashSet<>();
    private long restoreRevision,draftStamp;
    private boolean restoringDraft;
    private final java.util.Map<String,MessageBubble> storedBubbles=new java.util.HashMap<>();

    ChatView(ChatService chatService,Consumer<String> onUserMessage,ChatSpeechController speech,
             CharacterActivityListener activityListener){
        this.chatService=chatService;
        this.onUserMessage=onUserMessage;
        getStyleClass().addAll("workbench-chat-column","workbench-chat");
        speechSession=speech==null ? null : speech.createSession();
        characterActivity=new ChatActivity(activityListener);
        messageBox=new VBox(18);
        messageBox.setPadding(new Insets(14));
        messageBox.setFillWidth(true);
        scrollPane=new ScrollPane();
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        messageBox.heightProperty().addListener((observable,oldHeight,newHeight) -> scrollToLatestMessage());
        setCenter(scrollPane);
        composer=new ChatInputBar(this::handleUserMessage,this::cancelReplies);
        setBottom(composer);
        scrollPane.getStyleClass().add("workbench-messages");
        messageBox.setMinWidth(0);
        messageBox.getStyleClass().add("workbench-transcript");
        StackPane transcript=new StackPane(messageBox);
        transcript.setMinWidth(0);
        transcript.setAlignment(Pos.TOP_CENTER);
        scrollPane.setContent(transcript);
        BorderPane.setAlignment(composer,Pos.CENTER);

        if(chatService.persistent()){
            composer.draftListener(value->{if(restoringDraft)return;draftStamp=ChatService.draftStamp();chatService.saveDraft(value,draftStamp);});
            releaseStore=chatService.observe(exchange->Platform.runLater(()->{
                if(disposed)return;
                if(exchange==null)restoreStored(false);
                else if(!ownReferences.contains(exchange.id()))showStored(exchange);
            }));
            restoreStored(true);
        }else{
            var turns=chatService.completedTurns();
            if(turns.isEmpty()) showEmptyWorkbench();
            for(var turn:turns){
                addMessage(new ChatMessage(MessageRole.USER,turn.userText()));
                addMessage(new ChatMessage(MessageRole.CLOSURE,turn.reply().getDisplayText()));
            }
        }
    }

    private void restoreStored(boolean draft){
        long clearedThrough=chatService.draftsClearedThrough();
        long ticket=++restoreRevision;composer.setDisable(true);
        chatService.snapshot().whenComplete((snapshot,error)->Platform.runLater(()->{
            if(disposed||ticket!=restoreRevision)return;
            composer.setDisable(false);
            if(error!=null){addMessage(new ChatMessage(MessageRole.CLOSURE,MemoryWindow.explain(error)));return;}
            viewEpoch++;for(var renderer:List.copyOf(renderers))renderer.dispose();
            messageBox.getChildren().clear();shownReferences.clear();storedBubbles.clear();
            for(var exchange:snapshot.exchanges())showStored(exchange);
            if(draft || draftStamp < clearedThrough){
                if (!draft && speechSession != null) speechSession.stop();
                draftStamp = clearedThrough;
                restoringDraft=true;composer.text(snapshot.session().draft());restoringDraft=false;
            }
            if(snapshot.exchanges().isEmpty()){
                showEmptyWorkbench();
            }else{setCenter(scrollPane);showComposer();}
        }));
    }
    private void showStored(app.memory.ConversationStore.Exchange exchange){
        if(!shownReferences.add(exchange.id())){var bubble=storedBubbles.get(exchange.id());if(bubble!=null)bubble.setContent(exchange.state().equals("completed")?exchange.display():MemoryWindow.state(exchange.state()));return;}
        if(getCenter()!=scrollPane){setCenter(scrollPane);showComposer();}
        addMessage(new ChatMessage(MessageRole.USER,exchange.user()));
        storedBubbles.put(exchange.id(),addMessage(new ChatMessage(MessageRole.CLOSURE,exchange.state().equals("completed")?exchange.display():MemoryWindow.state(exchange.state()))));
    }

    private void showEmptyWorkbench(){
        setBottom(null);
        detach(composer);
        VBox start=new VBox(12,WorkbenchTheme.welcome(!docked),composer);
        start.setAlignment(Pos.CENTER);
        start.setMaxHeight(Region.USE_PREF_SIZE);
        start.setMaxWidth(docked ? Double.MAX_VALUE : 900);
        StackPane welcome=new StackPane(start);
        welcome.getStyleClass().add("workbench-welcome");
        setCenter(welcome);
    }

    void useDockedCompanion() {
        if (docked) return;
        docked = true;
        if (getCenter() != scrollPane) showEmptyWorkbench();
    }

    private void showComposer() {
        setBottom(null);
        detach(composer);
        setBottom(composer);
    }

    private static void detach(Node node) {
        if (node.getParent() instanceof Pane pane) pane.getChildren().remove(node);
    }

    private void handleUserMessage(String userText){
        if(disposed) return;
        var timing = ChatSpeechTiming.forChat(chatService.persistent());
        Consumer<AssistantReply> voice = speechSession != null && speechActive
                ? speechSession.beginReply(timing) : ignored -> {};
        if(getCenter()!=scrollPane){
            setCenter(scrollPane);
            showComposer();
            composer.focusInput();
        }
        onUserMessage.accept(userText);
        addMessage(new ChatMessage(MessageRole.USER,userText));
        MessageBubble bubble=addMessage(new ChatMessage(MessageRole.CLOSURE,"等待回复..."));
        streamReplyInto(bubble,userText,voice,timing);
    }

    private MessageBubble addMessage(ChatMessage message){
        MessageBubble bubble=new MessageBubble(message);
        messageBox.getChildren().add(bubble);
        scrollToLatestMessage();
        return bubble;
    }

    private void streamReplyInto(MessageBubble bubble,String userText,Consumer<AssistantReply> voice,ChatSpeechTiming timing){
        long epoch=viewEpoch;
        AtomicReference<ChatActivity.Request> activity=new AtomicReference<>();
        StringBuilder replyText=new StringBuilder();
        StreamingContentRenderer renderer=new StreamingContentRenderer(bubble,epoch,timing);
        ChatService.Request[] handle={null};
        try{
            handle[0]=chatService.streamReply(userText,new ChatStreamListener(){
                @Override public void onStarted(){
                    if(isCurrent(epoch)) activity.set(characterActivity.start());
                    Platform.runLater(() -> {
                        if(isCurrent(epoch)) bubble.setContent("接线中...");
                    });
                }

                @Override public void onToken(String token){
                    if(!isCurrent(epoch)) return;
                    replyText.append(token);
                    AssistantDisplayTextStreamExtractor.visibleText(replyText.toString())
                            .ifPresent(renderer::setTargetText);
                }

                @Override public void onComplete(AssistantReply reply){
                    renderer.timing.replyReady();
                    ChatActivity.Request request=activity.get();
                    if(request!=null){
                        if(isCurrent(epoch)) request.complete(reply.getDominantEmotion());
                        else request.close();
                    }
                    Platform.runLater(() -> {
                        pendingRequests.remove(handle[0]);
                        if(isCurrent(epoch)) renderer.finishWith(reply, voice);
                    });
                }

                @Override public void onError(Throwable error){
                    timing.abandon(!(error instanceof CancellationException));
                    ChatActivity.Request request=activity.get();
                    if(request!=null) request.close();
                    Platform.runLater(() -> {
                        pendingRequests.remove(handle[0]);
                        if(!isCurrent(epoch)) return;
                        String message=error instanceof CancellationException ? "已停止回复"
                                : "模型回复未完成：" + (error.getMessage()==null ? "连接失败" : error.getMessage());
                        renderer.showError(message);
                    });
                }
            });
            pendingRequests.add(handle[0]);
            ownReferences.add(handle[0].reference());
        }catch(RuntimeException failure){
            timing.abandon(true);
            ChatActivity.Request request=activity.get();
            if(request!=null) request.close();
            renderer.showError("模型连接失败");
        }
    }

    private boolean isCurrent(long epoch){
        return !disposed && epoch==viewEpoch;
    }

    private void cancelReplies(){
        if(speechSession!=null) speechSession.stop();
        chatService.cancelReplies(pendingRequests);
        pendingRequests.clear();
        for(var renderer:List.copyOf(renderers)) renderer.stopTyping();
    }

    void setSpeechActive(boolean active){
        speechActive=active;
        if(!active && speechSession!=null) speechSession.stop();
    }

    void scrollToLatestMessage(){
        Platform.runLater(() -> {
            if(disposed) return;
            scrollPane.layout();
            scrollPane.setVvalue(scrollPane.getVmax());
        });
    }

    void dispose(){
        if(disposed) return;
        disposed=true;
        setSpeechActive(false);
        releaseStore.run();
        characterActivity.close();
        Platform.runLater(() -> {
            cancelReplies();
            for(var renderer:List.copyOf(renderers)) renderer.dispose();
        });
    }

    private final class StreamingContentRenderer {
        private final ChatSpeechTiming timing;
        private final MessageBubble bubble;
        private final long epoch;
        private final Timeline timeline;
        private String targetText="";
        private String renderedText="";
        private int renderedCodePoints;
        private AssistantReply pendingFinalReply;
        private boolean stopped;

        private StreamingContentRenderer(MessageBubble bubble,long epoch,ChatSpeechTiming timing){
            this.timing=timing;
            this.bubble=bubble;
            this.epoch=epoch;
            timeline=new Timeline(new KeyFrame(REPLY_STREAM_INTERVAL,event -> renderNextCodePoint()));
            timeline.setCycleCount(Animation.INDEFINITE);
            renderers.add(this);
        }

        private void setTargetText(String text){
            if(!isCurrent(epoch) || text==null || text.isBlank()) return;
            Platform.runLater(() -> {
                if(isCurrent(epoch) && !stopped) setTargetTextOnFx(text);
            });
        }

        private void finishWith(AssistantReply reply, Consumer<AssistantReply> voice){
            if(!isCurrent(epoch)) return;
            if(stopped){
                bubble.setContent(reply.getDisplayText());
                dispose();
                return;
            }
            pendingFinalReply=reply;
            setTargetTextOnFx(reply.getDisplayText());
            if(speechActive) voice.accept(reply);
            completeIfFinalTextRendered();
        }

        private void showError(String message){
            dispose();
            pendingFinalReply=null;
            bubble.setContent(message);
            scrollToLatestMessage();
        }

        private void setTargetTextOnFx(String text){
            if(text.equals(targetText)) return;
            if(!text.startsWith(renderedText)){
                renderedText="";
                renderedCodePoints=0;
                bubble.setContent("");
            }
            targetText=text;
            if(timeline.getStatus()!=Animation.Status.RUNNING) timeline.play();
        }

        private void renderNextCodePoint(){
            if(!isCurrent(epoch)){
                dispose();
                return;
            }
            int targetCodePoints=targetText.codePointCount(0,targetText.length());
            if(renderedCodePoints>=targetCodePoints){
                timeline.stop();
                completeIfFinalTextRendered();
                return;
            }
            renderedCodePoints++;
            renderedText=targetText.substring(0,targetText.offsetByCodePoints(0,renderedCodePoints));
            bubble.setContent(renderedText);
            if (renderedCodePoints == 1) timing.firstText();
            scrollToLatestMessage();
            completeIfFinalTextRendered();
        }

        private void completeIfFinalTextRendered(){
            if(pendingFinalReply!=null && renderedText.equals(pendingFinalReply.getDisplayText())){
                pendingFinalReply=null;
                dispose();
            }
        }

        private void stopTyping(){
            timing.abandon(false);
            stopped=true;
            timeline.stop();
            if(pendingFinalReply!=null){
                bubble.setContent(pendingFinalReply.getDisplayText());
                pendingFinalReply=null;
                dispose();
            }
        }

        private void dispose(){
            timing.abandon(false);
            timeline.stop();
            renderers.remove(this);
        }
    }
}
