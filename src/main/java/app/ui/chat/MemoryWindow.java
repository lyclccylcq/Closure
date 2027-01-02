package app.ui.chat;

import app.memory.AutomaticMemory;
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
    private final TabPane tabs = new TabPane();
    private final Label status=new Label("正在读取本机会话…"),source=new Label("来源：手动添加");
    private final ListView<ConversationStore.Session> sessions=new ListView<>();
    private final ListView<ConversationStore.Memory> memories=new ListView<>();
    private final ListView<ConversationStore.Exchange> results=new ListView<>();
    private final TextField search=new TextField(),key=new TextField();
    private final TextArea value=new TextArea(),preview=new TextArea();
    private final CheckBox automatic=new CheckBox("自动记忆新对话中的偏好、约定、经历和进度");
    private final Spinner<Integer> budget=new Spinner<>(12000,128000,32000,4000);
    private final ComboBox<String> scope=new ComboBox<>();
    private final ComboBox<String> progress = new ComboBox<>();
    private boolean closed,loading;
    private long revision,searchRevision;
    private ConversationStore.Memory initialSelection;

    MemoryWindow(Conversations conversations,String project,Runnable sessionsChanged,Runnable temporary,Runnable handoffs,
                 ConversationStore.Memory initialSelection) {
        this.conversations=conversations;this.project=project;this.sessionsChanged=sessionsChanged;this.temporary=temporary;
        this.initialSelection=initialSelection;
        setTitle("Closure · 会话与记忆");setWidth(620);setHeight(720);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        sessions.setId("memory-sessions");memories.setId("memory-list");results.setId("memory-search-results");
        preview.setEditable(false);preview.setWrapText(true);preview.setId("memory-history-preview");value.setWrapText(true);value.setPrefRowCount(3);
        key.setId("memory-key");value.setId("memory-value");key.setPromptText("记忆名称");value.setPromptText("想让可露记住的内容");
        scope.getItems().addAll("用户 · 全局",project.isEmpty()?"普通会话":"当前项目");scope.getSelectionModel().selectFirst();scope.setId("memory-scope");
        progress.getItems().addAll("待办", "进展", "完成");
        progress.setId("memory-progress");
        progress.setAccessibleText("工作状态");
        progress.setTooltip(new Tooltip("请核对工作状态和文字，再一起保存"));
        progress.setVisible(false);
        progress.managedProperty().bind(progress.visibleProperty());
        for(var list:List.of(memories,sessions,results))list.getStyleClass().add("workbench-session-list");
        preview.getStyleClass().add("handoff-field");
        memories.setPlaceholder(new Label("还没有记忆。正常聊天就好。"));
        value.getStyleClass().add("handoff-field");
        Button original=button("查看原话","memory-original",this::showOriginal);
        original.setDisable(true);
        Button save=button("保存记忆","memory-save",()->{
            var selected=memories.getSelectionModel().getSelectedItem();String k=key.getText().strip(),v=value.getText().strip();
            String kind = progress.isVisible() ? progress.getValue() : selected == null ? "" : selected.kind();
            String selectedScope=selected!=null?selected.scope():scope.getSelectionModel().getSelectedIndex()==1?ConversationStore.localScope(project):"";
            changed(conversations.change(s -> {
                if (selected == null) s.remember(selectedScope,k,v,"manual:"+UUID.randomUUID(),0);
                else s.editMemory(selected, v, kind);
            }), "记忆已保存。");
        });
        Button fresh=button("新增","memory-new",()->{memories.getSelectionModel().clearSelection();key.setDisable(false);scope.setDisable(false);key.clear();value.clear();source.setText("来源：手动添加");});
        Button forget=button("忘掉此条","memory-forget",()->{var selected=memories.getSelectionModel().getSelectedItem();if(selected!=null)changed(conversations.change(s->s.forget(selected)),"已经遗忘，后续上下文不会再召回相关内容。");});
        Button clear=button("清空全部记忆","memory-clear",()->{if(confirm("清空全部长期记忆？聊天原文会保留，依赖这些记忆的交接记录会移除。"))changed(conversations.change(ConversationStore::clearMemories),"长期记忆已清空。");});
        memories.getSelectionModel().selectedItemProperty().addListener((p,a,m)->{
            original.setDisable(m==null || m.source().startsWith("manual:"));
            progress.setVisible(m != null && progress.getItems().contains(m.kind()));
            if (progress.isVisible()) progress.setValue(m.kind());
            if(m==null)return;
            key.setText(m.key());
            key.setDisable(true);
            scope.getSelectionModel().select(m.scope().isEmpty() ? 0 : 1);
            scope.setDisable(true);
            value.setText(m.value());
            String label=m.unbound()?"普通会话":m.scope().isEmpty()?"个人":"当前项目";
            String origin=m.learned()?m.kind():m.source().startsWith("manual:")?"手动添加":"对话指令";
            source.setText(label+"  /  "+origin+"  ·  "+localTime(m.updated())+(m.expires()==0?"":"  ·  有效至 "+localTime(m.expires())));
        });
        source.setWrapText(true);source.setMaxWidth(Double.MAX_VALUE);HBox.setHgrow(source,Priority.ALWAYS);automatic.setDisable(true);automatic.setId("memory-automatic");budget.setId("memory-budget");
        automatic.setOnAction(e->{
            if(loading)return;
            boolean on=automatic.isSelected();
            automatic.setDisable(true);
            conversations.read(s -> { s.putSetting("auto-memory",Boolean.toString(on)); return on; })
                    .whenComplete((result,error) -> Platform.runLater(() -> {
                        if(closed)return;
                        automatic.setDisable(false);
                        automatic.setSelected(error==null?on:!on);
                        status.setText(error!=null?explain(error):on?"已开启自动记忆，从新对话开始。":"已暂停自动记忆，保留已有记录和普通聊天历史。");
                    }));
        });
        Button saveBudget=button("保存预算","memory-budget-save",()->changed(conversations.change(s->s.putSetting("context-window",budget.getValue().toString())),"上下文预算已保存，包含 4096 的回复预留。"));
        VBox memoryPage=new VBox(9,automatic,new Label("工作进度和待办保留 14 天。更正或遗忘会移除依赖旧记忆的交接记录。"),memories,new HBox(8,scope,key,progress),value,new HBox(8,source,original),new HBox(8,fresh,save,forget,clear),new Label("上下文窗口预算（保守估算，非精确 token 数）"),new HBox(8,budget,saveBudget));
        HBox.setHgrow(key,Priority.ALWAYS);memories.setPrefHeight(150);VBox.setVgrow(memories,Priority.ALWAYS);memoryPage.setPadding(new Insets(12));
        search.setId("memory-search");search.setPromptText("搜索选中会话所属范围的历史原文");search.setOnAction(e->search());
        Button find=button("搜索","memory-search-button",this::search);
        Button remove=button("删除会话","memory-delete-session",()->{
            var selected=sessions.getSelectionModel().getSelectedItem();
            if (selected!=null && !selected.id().equals("daily") && confirm("删除「"+selected.title()+"」？"+SessionRemoval.DELETE_WARNING))
                changed(conversations.delete(selected.id()),"会话已删除。");
        });
        remove.setDisable(true);
        Button clearChat=button("清空记录","memory-clear-chat",()->{
            var selected=sessions.getSelectionModel().getSelectedItem();
            if (selected!=null && confirm("清空「"+selected.title()+"」？"+SessionRemoval.CLEAR_WARNING))
                changed(conversations.clearTranscript(selected.id()),"记录已清空。");
        });
        clearChat.disableProperty().bind(sessions.getSelectionModel().selectedItemProperty().isNull());
        Button temp=button("临时聊天","memory-temporary",()->{temporary.run();close();});
        sessions.setPrefHeight(110);results.setPrefHeight(140);
        sessions.getSelectionModel().selectedItemProperty().addListener((p,a,b)->{
            remove.setDisable(b==null || b.id().equals("daily"));
            if(b!=null&&!loading){search.clear();search();}
        });
        results.getSelectionModel().selectedItemProperty().addListener((p,a,e)->{if(e!=null)preview.setText("用户："+e.user()+"\n\n可露："+(e.state().equals("completed")?e.display():state(e.state()))+"\n\n"+(e.state().equals("completed")?"本轮已回复":state(e.state())));});
        Button notes=button("交接记录","memory-handoffs",()->{if(handoffs!=null)handoffs.run();});
        notes.setGraphic(WorkbenchTheme.glyph("handoff"));
        notes.setDisable(handoffs==null);
        notes.setTooltip(new Tooltip("查看或补充当前会话所属范围的手写笔记。日常对话无需手动交接。"));
        Region fill=new Region();HBox.setHgrow(fill,Priority.ALWAYS);
        VBox historyPage=new VBox(9,sessions,new HBox(8,search,find),results,preview,new HBox(8,remove,clearChat,temp,fill,notes));historyPage.setPadding(new Insets(12));VBox.setVgrow(preview,Priority.ALWAYS);HBox.setHgrow(search,Priority.ALWAYS);
        tabs.getTabs().addAll(new Tab("会话与历史",historyPage),new Tab("记忆与上下文",memoryPage));
        if (initialSelection != null) tabs.getSelectionModel().select(1);
        status.setId("memory-status");status.setWrapText(true);status.setPadding(new Insets(10));BorderPane page=new BorderPane(tabs);page.setBottom(status);page.getStyleClass().add("workbench");page.setStyle(UiFonts.fxStyle(""));page.getStylesheets().add(getClass().getResource("/ui/workbench.css").toExternalForm());
        setScene(new Scene(page));setOnHidden(e->{closed=true;revision++;searchRevision++;});refresh();
    }
    private static String localTime(long millis){return java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));}
    private Button button(String text,String id,Runnable action){Button button=new Button(text);button.setId(id);button.getStyleClass().add("workbench-action");button.setOnAction(e->action.run());return button;}
    private boolean confirm(String message){Alert alert=new Alert(Alert.AlertType.CONFIRMATION,message,ButtonType.OK,ButtonType.CANCEL);alert.initOwner(this);return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;}
    private void changed(CompletableFuture<?> future,String message){
        status.setText("正在保存…");
        future.whenComplete((v,error)->Platform.runLater(()->{
            if (error==null) sessionsChanged.run();
            if (closed) return;
            if(error!=null){status.setText(explain(error));return;}
            status.setText(message);
            historyChanged();
        }));
    }
    void historyChanged() {
        ++searchRevision;
        results.getItems().clear();
        preview.clear();
        memories.getItems().clear();
        key.clear();
        value.clear();
        source.setText("来源：手动添加");
        refresh();
    }
    private void refresh(){
        long ticket=++revision;
        conversations.read(s->List.of(s.sessions(),s.memories(project),AutomaticMemory.enabled(s),s.setting("context-window","32000"))).whenComplete((data,error)->Platform.runLater(()->{
            if(closed||ticket!=revision)return;if(error!=null){status.setText(explain(error));return;}
            String retained=sessions.getSelectionModel().getSelectedItem()==null?"daily":sessions.getSelectionModel().getSelectedItem().id();
            loading=true;sessions.getItems().setAll((List<ConversationStore.Session>)data.get(0));memories.getItems().setAll((List<ConversationStore.Memory>)data.get(1));automatic.setSelected(Boolean.TRUE.equals(data.get(2)));automatic.setDisable(false);
            try{budget.getValueFactory().setValue(Integer.parseInt((String)data.get(3)));}catch(NumberFormatException ignored){}
            if(memories.getSelectionModel().getSelectedItem()==null){key.setDisable(false);scope.setDisable(false);key.clear();value.clear();source.setText("来源：手动添加");}
            sessions.getItems().stream().filter(s->s.id().equals(retained)).findFirst().or(()->sessions.getItems().stream().findFirst()).ifPresent(s->sessions.getSelectionModel().select(s));
            loading=false;
            if (initialSelection != null) {
                int index = memories.getItems().indexOf(initialSelection);
                initialSelection = null;
                if (index < 0) status.setText("这条工作记录已变更，请重新核对。");
                else {
                    memories.getSelectionModel().select(index);
                    memories.scrollTo(index);
                    value.requestFocus();
                    status.setText("修改后点「保存记忆」。原对话会保留，工作记录会标明已更正。");
                }
            }
            search.clear();
            search();
            if(status.getText().equals("正在读取本机会话…"))status.setText("会话和记忆保存在本机，聊天时会选取相关内容发给模型。临时聊天不读写记忆。");
        }));
    }
    private void showOriginal(){
        var memory=memories.getSelectionModel().getSelectedItem();
        if(memory==null)return;
        conversations.read(s->s.memorySource(memory)).whenComplete((row,error)->Platform.runLater(()->{
            if(closed || memory!=memories.getSelectionModel().getSelectedItem())return;
            if(error!=null || row==null){status.setText(error==null?"来源已变动，请重新打开会话与记忆。":explain(error));return;}
            var chat=sessions.getItems().stream().filter(s->s.id().equals(row.session())).findFirst();
            if(chat.isEmpty()){status.setText("会话已归档，请重新打开会话与记忆。");return;}
            tabs.getSelectionModel().selectFirst();
            sessions.getSelectionModel().select(chat.get());
            sessions.scrollTo(chat.get());
            ++searchRevision;
            search.clear();
            results.getItems().setAll(List.of(row));
            results.getSelectionModel().selectFirst();
            status.setText("当前仅显示这条记忆的来源。点「搜索」查看会话历史。");
        }));
    }
    private void search(){
        var selected=sessions.getSelectionModel().getSelectedItem();if(selected==null)return;
        long ticket=++searchRevision;String query=search.getText().strip();
        if(status.getText().startsWith("当前仅显示"))status.setText("正在查看会话历史。");
        conversations.read(s->query.isEmpty()?s.transcript(selected.id(),false):s.historySearch(selected.project(),query)).whenComplete((rows,error)->Platform.runLater(()->{if(closed||ticket!=searchRevision)return;if(error!=null){status.setText(explain(error));return;}results.getItems().setAll(rows);preview.clear();if(!rows.isEmpty())results.getSelectionModel().selectLast();}));
    }
    static String state(String state){return switch(state){case "cancelled"->"已停止回复";case "pending"->"等待回复…";case "interrupted"->"上次回复未完成";default->"回复失败，可重新发送";};}
    static String explain(Throwable error){while(error.getCause()!=null)error=error.getCause();return error instanceof ConversationStore.StorageException?error.getMessage():error instanceof IllegalArgumentException?error.getMessage():"操作未完成，请重新打开会话与记忆重试。";}
}
