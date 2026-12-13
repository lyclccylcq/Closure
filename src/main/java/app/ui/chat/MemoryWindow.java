package app.ui.chat;

import app.memory.ConversationStore;
import app.memory.Conversations;
import app.ui.UiFonts;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Small local management page. Storage work and refreshes never run on the FX thread. */
final class MemoryWindow extends Stage {
    private final Conversations conversations;
    private final String project;
    private final Runnable sessionsChanged,temporary;
    private final Label status=new Label("正在读取本机会话…"),source=new Label("来源：手动添加");
    private final ListView<ConversationStore.Session> sessions=new ListView<>();
    private final ListView<ConversationStore.Memory> memories=new ListView<>();
    private final ListView<ConversationStore.Exchange> results=new ListView<>();
    private final TextField search=new TextField(),key=new TextField();
    private final TextArea value=new TextArea(),preview=new TextArea();
    private final CheckBox automatic=new CheckBox("自动记忆明确表达的称呼和回复偏好");
    private final Spinner<Integer> budget=new Spinner<>(12000,128000,32000,4000);
    private final ComboBox<String> scope=new ComboBox<>();
    private boolean closed,loading;
    private long revision,searchRevision;

    MemoryWindow(Conversations conversations,String project,Runnable sessionsChanged,Runnable temporary) {
        this.conversations=conversations;this.project=project;this.sessionsChanged=sessionsChanged;this.temporary=temporary;
        setTitle("Closure · 会话与记忆");setWidth(620);setHeight(720);
        TabPane tabs=new TabPane();tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        sessions.setId("memory-sessions");memories.setId("memory-list");results.setId("memory-search-results");
        preview.setEditable(false);preview.setWrapText(true);preview.setId("memory-history-preview");value.setWrapText(true);value.setPrefRowCount(3);
        key.setId("memory-key");value.setId("memory-value");key.setPromptText("记忆名称");value.setPromptText("想让可露记住的内容");
        scope.getItems().add("用户 · 全局");if(!project.isEmpty())scope.getItems().add("当前项目");scope.getSelectionModel().selectFirst();scope.setId("memory-scope");
        Button save=button("保存记忆","memory-save",()->{
            var selected=memories.getSelectionModel().getSelectedItem();String k=key.getText().strip(),v=value.getText().strip();
            String selectedScope=selected!=null?selected.scope():scope.getSelectionModel().getSelectedIndex()==1?project:"";
            changed(conversations.change(s->s.remember(selectedScope,k,v,selected==null?"manual:"+UUID.randomUUID():selected.source(),selected==null?0:selected.expires())),"记忆已保存。");
        });
        Button fresh=button("新增","memory-new",()->{memories.getSelectionModel().clearSelection();key.setDisable(false);scope.setDisable(false);key.clear();value.clear();source.setText("来源：手动添加");});
        Button forget=button("忘掉此条","memory-forget",()->{var selected=memories.getSelectionModel().getSelectedItem();if(selected!=null)changed(conversations.change(s->s.forget(selected.id())),"已经遗忘，后续上下文不会再召回相关内容。");});
        Button clear=button("清空全部记忆","memory-clear",()->{if(confirm("清空全部长期记忆？聊天原文会保留，依赖这些记忆的交接记录会移除。"))changed(conversations.change(ConversationStore::clearMemories),"长期记忆已清空。");});
        memories.getSelectionModel().selectedItemProperty().addListener((p,a,m)->{if(m==null)return;key.setText(m.key());key.setDisable(true);scope.getSelectionModel().select(m.scope().isEmpty()?0:1);scope.setDisable(true);value.setText(m.value());source.setText("来源："+(m.source().startsWith("manual:")?"手动设置":"聊天记录")+"\n更新："+localTime(m.updated())+(m.expires()==0?"":" · 有效至 "+localTime(m.expires())));});
        source.setWrapText(true);automatic.setId("memory-automatic");budget.setId("memory-budget");
        automatic.setOnAction(e->{if(!loading)changed(conversations.change(s->s.putSetting("auto-memory",Boolean.toString(automatic.isSelected()))),"自动记忆设置已保存。");});
        Button saveBudget=button("保存预算","memory-budget-save",()->changed(conversations.change(s->s.putSetting("context-window",budget.getValue().toString())),"上下文预算已保存，包含 4096 的回复预留。"));
        VBox memoryPage=new VBox(9,automatic,new Label("更正或遗忘会停止使用旧记忆的回复，并移除依赖它的交接记录。"),memories,scope,key,value,source,new HBox(8,fresh,save,forget,clear),new Label("上下文窗口预算（保守估算，非精确 token 数）"),new HBox(8,budget,saveBudget));
        memories.setPrefHeight(150);VBox.setVgrow(memories,Priority.ALWAYS);memoryPage.setPadding(new Insets(12));
        search.setId("memory-search");search.setPromptText("搜索选中会话所属范围的历史原文");search.setOnAction(e->search());
        Button find=button("搜索","memory-search-button",this::search);
        Button remove=button("删除会话","memory-delete-session",()->{var selected=sessions.getSelectionModel().getSelectedItem();if(selected!=null&&!selected.id().equals("daily")&&confirm("删除此会话及其原始聊天记录？关联的记忆和交接记录也会移除。"))changed(conversations.delete(selected.id()),"会话已删除。");});
        Button clearChat=button("清空记录","memory-clear-chat",()->{var selected=sessions.getSelectionModel().getSelectedItem();if(selected!=null&&confirm("清空选中会话的聊天记录、来源记忆和关联交接记录？"))changed(conversations.change(s->s.clearTranscript(selected.id())),"记录已清空。");});
        Button temp=button("临时聊天","memory-temporary",()->{temporary.run();close();});
        sessions.setPrefHeight(110);results.setPrefHeight(140);
        sessions.getSelectionModel().selectedItemProperty().addListener((p,a,b)->{if(b!=null){search.clear();search();}});
        results.getSelectionModel().selectedItemProperty().addListener((p,a,e)->{if(e!=null)preview.setText("用户："+e.user()+"\n\n可露："+(e.state().equals("completed")?e.display():state(e.state()))+"\n\n"+(e.state().equals("completed")?"已完成":state(e.state())));});
        VBox historyPage=new VBox(9,sessions,new HBox(8,search,find),results,preview,new HBox(8,remove,clearChat,temp));historyPage.setPadding(new Insets(12));VBox.setVgrow(preview,Priority.ALWAYS);HBox.setHgrow(search,Priority.ALWAYS);
        tabs.getTabs().addAll(new Tab("会话与历史",historyPage),new Tab("记忆与上下文",memoryPage));
        status.setId("memory-status");status.setWrapText(true);status.setPadding(new Insets(10));BorderPane page=new BorderPane(tabs);page.setBottom(status);page.getStyleClass().add("workbench");page.setStyle(UiFonts.fxStyle(""));page.getStylesheets().add(getClass().getResource("/ui/workbench.css").toExternalForm());
        setScene(new Scene(page));setOnHidden(e->{closed=true;revision++;searchRevision++;});refresh();
    }
    private static String localTime(long millis){return java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));}
    private Button button(String text,String id,Runnable action){Button button=new Button(text);button.setId(id);button.getStyleClass().add("workbench-action");button.setOnAction(e->action.run());return button;}
    private boolean confirm(String message){Alert alert=new Alert(Alert.AlertType.CONFIRMATION,message,ButtonType.OK,ButtonType.CANCEL);alert.initOwner(this);return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;}
    private void changed(CompletableFuture<?> future,String message){status.setText("正在保存…");future.whenComplete((v,error)->Platform.runLater(()->{if(closed)return;if(error!=null){status.setText(explain(error));return;}status.setText(message);sessionsChanged.run();refresh();}));}
    private void refresh(){
        long ticket=++revision;
        conversations.read(s->List.of(s.sessions(),s.memories(project),s.setting("auto-memory","false"),s.setting("context-window","32000"))).whenComplete((data,error)->Platform.runLater(()->{
            if(closed||ticket!=revision)return;if(error!=null){status.setText(explain(error));return;}
            String retained=sessions.getSelectionModel().getSelectedItem()==null?"daily":sessions.getSelectionModel().getSelectedItem().id();
            loading=true;sessions.getItems().setAll((List<ConversationStore.Session>)data.get(0));memories.getItems().setAll((List<ConversationStore.Memory>)data.get(1));automatic.setSelected(data.get(2).equals("true"));
            try{budget.getValueFactory().setValue(Integer.parseInt((String)data.get(3)));}catch(NumberFormatException ignored){}
            loading=false;
            if(memories.getSelectionModel().getSelectedItem()==null){key.setDisable(false);scope.setDisable(false);key.clear();value.clear();source.setText("来源：手动添加");}
            sessions.getItems().stream().filter(s->s.id().equals(retained)).findFirst().or(()->sessions.getItems().stream().findFirst()).ifPresent(s->sessions.getSelectionModel().select(s));
            if(status.getText().equals("正在读取本机会话…"))status.setText("会话和记忆均在本机；临时聊天不会保存或使用长期记忆。");
        }));
    }
    private void search(){
        var selected=sessions.getSelectionModel().getSelectedItem();if(selected==null)return;
        long ticket=++searchRevision;String query=search.getText().strip();
        conversations.read(s->query.isEmpty()?s.transcript(selected.id(),false):s.historySearch(selected.project(),query)).whenComplete((rows,error)->Platform.runLater(()->{if(closed||ticket!=searchRevision)return;if(error!=null){status.setText(explain(error));return;}results.getItems().setAll(rows);preview.clear();if(!rows.isEmpty())results.getSelectionModel().selectLast();}));
    }
    static String state(String state){return switch(state){case "cancelled"->"已停止回复";case "pending"->"等待回复…";case "interrupted"->"上次回复未完成";default->"回复失败，可重新发送";};}
    static String explain(Throwable error){while(error.getCause()!=null)error=error.getCause();return error instanceof ConversationStore.StorageException?error.getMessage():error instanceof IllegalArgumentException?error.getMessage():"操作未完成，请重新打开会话与记忆重试。";}
}
