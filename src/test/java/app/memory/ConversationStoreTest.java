package app.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ConversationStoreTest {
    @TempDir Path temp;
    @Test void deleteRemovesOnlySourceFactsAndDependentContextAcrossReopen() throws Exception {
        String removed, peer;
        try (var s = new ConversationStore(temp)) {
            removed = s.create("/demo").id();
            peer = s.create("/demo").id();
            s.selectSession(removed);
            turn(s, removed, "fact", "我喜欢星河汽水", "好的", List.of());
            var original = s.transcript(removed,true).getFirst();
            s.learn(original, "个人|饮品|我喜欢星河汽水");
            var learned = s.allMemories().getFirst();
            assertTrue(learned.learned());
            s.editMemory(learned, "星河汽水");
            var edited = s.allMemories().getFirst();
            s.remember("", "全局称呼", "小云", "fact", 0);
            s.remember("/demo","独立约定","小云","manual:one",0);
            turn(s, removed, "last", "接下来整理年表", "明白", List.of());
            var own = s.handoffs(removed).latest();
            s.saveHandoff(removed,own,own.notes());
            s.draft(removed, "未提交草稿");
            s.summary(removed,1,"星河汽水");
            turn(s, peer, "independent","找小云核对", "完成", List.of());
            var independent = s.handoffs(peer).latest();
            s.saveHandoff(peer,independent,independent.notes());
            s.remember("/demo", "其他来源", "周四开会", "independent", 0);
            turn(s, peer, "derived", "上次聊到哪了", "星河汽水", List.of(learned.id()));
            var derived = s.handoffs(peer).latest();
            s.saveHandoff(peer,derived,derived.notes());
            s.draft(peer,"保留的草稿");
            s.begin(removed,"queued","记住：过期指令");
            s.delete(removed);
            assertThrows(IllegalArgumentException.class,()->s.editMemory(edited,"不能重建"));
            assertThrows(java.util.concurrent.CancellationException.class,
                    ()->s.executeCommand(removed, "记住：过期指令", "queued"));
            s.learn(original, "个人|饮品|我喜欢星河汽水");
            s.selectSession(removed);
        }
        try (var s = new ConversationStore(temp)) {
            assertEquals("daily",s.setting("active-session",""));
            assertTrue(s.sessions().stream().noneMatch(row -> row.id().equals(removed)));
            assertTrue(s.historySearch("/demo","整理年表").isEmpty());
            assertEquals("保留的草稿",s.session(peer).draft());
            assertEquals(2,s.transcript(peer,false).size());
            assertEquals(List.of("independent"),s.transcript(peer,true).stream().map(ConversationStore.Exchange::id).toList());
            assertEquals(List.of("independent"),s.handoffs(peer).history().stream().map(Handoff::source).toList());
            assertEquals(List.of("其他来源","独立约定"),s.allMemories().stream().map(ConversationStore.Memory::key).sorted().toList());
            assertTrue(s.dependencies(java.util.Set.of("derived")).isEmpty());
            assertTrue(ContextBuilder.build(s,peer,"测试","上次聊到哪了").messages().stream()
                    .noneMatch(m -> m.getContent().contains("星河汽水")));
        }
        try (var c=DriverManager.getConnection("jdbc:sqlite:"+temp.resolve("conversations.sqlite"));
             var statement=c.createStatement()) {
            for (String table:List.of("learned","summaries","uses"))
                try (var r=statement.executeQuery("SELECT COUNT(*) FROM "+table)) {
                    assertTrue(r.next());
                    assertEquals(0,r.getInt(1),table);
                }
        }
    }

    @Test void failureAtLastDeleteRollsBackMemoriesDependenciesAndSelection() throws Exception {
        try (var s = new ConversationStore(temp)) {
            String id = s.create("").id();
            s.selectSession(id);
            turn(s,id,"record","我的约定","确认",List.of());
            var fact=s.remember("","偏好","雨天","record",0);
            turn(s,"daily","other","今天","带伞",List.of(fact.id()));
            var note=s.handoffs("daily").latest();
            s.saveHandoff("daily",note,note.notes());
            try (var c=DriverManager.getConnection("jdbc:sqlite:"+temp.resolve("conversations.sqlite"));
                 var statement=c.createStatement()) {
                statement.execute("CREATE TRIGGER fail_delete BEFORE DELETE ON sessions BEGIN SELECT RAISE(ABORT,'test'); END");
            }
            long version=s.version();
            assertThrows(ConversationStore.StorageException.class,()->s.delete(id));
            assertEquals(version,s.version());
            assertEquals(id,s.setting("active-session",""));
            assertEquals(List.of(fact),s.allMemories());
            assertEquals(List.of(fact.id()),s.dependencies(java.util.Set.of("other")));
            assertEquals(1,s.transcript(id,true).size());
            assertEquals(1,s.handoffs("daily").history().size());
            assertThrows(IllegalArgumentException.class,()->s.delete("daily"));
        }
    }
    static void turn(ConversationStore s,String session,String id,String user,String display,List<String> uses){s.begin(session,id,user);s.finish(id,"{}",display,display,"NEUTRAL",s.version(),true,uses);}
    @Test void reopeningRestoresSessionsDraftsStatusesAndArchiveWithoutChangingScope(){
        String project;
        try(var s=new ConversationStore(temp)){
            project=s.create("/synthetic/project-a").id();turn(s,"daily","one","合成对话","收到",List.of());
            s.begin(project,"pending","未完成输入");s.draft(project,"恢复草稿");s.putSetting("active-session",project);
            s.remember("","回复偏好","简短回答","one",0);assertThrows(ConversationStore.StorageException.class,()->new ConversationStore(temp));
        }
        try(var s=new ConversationStore(temp)){
            assertEquals(project,s.setting("active-session",""));assertEquals("恢复草稿",s.session(project).draft());
            assertEquals("interrupted",s.transcript(project,false).getFirst().state());assertTrue(s.transcript(project,true).isEmpty());
            assertEquals(1,s.memories("").size());s.archive("daily");assertTrue(s.transcript("daily",false).isEmpty());
            assertTrue(s.sessions().stream().anyMatch(v->!v.id().equals("daily")&&v.project().isEmpty()));
            assertEquals(1,s.search("","合成",5).size());assertTrue(s.search("/synthetic/project-a","合成",5).isEmpty());
        }
    }
    @Test void correctionAndForgetInvalidateSourceDependentHistoryAndSummary(){
        try(var s=new ConversationStore(temp)){
            turn(s,"daily","fact","以后叫我小林","好的，小林",List.of());
            var m=s.remember("","称呼","小林","fact",0);
            turn(s,"daily","derived","下午好","小林，下午好",List.of(m.id()));s.summary("daily",1,"小林");
            var updated=s.remember("","称呼","阿林","manual",0);
            assertEquals(m.id(),updated.id());assertEquals("阿林",s.memories("").getFirst().value());
            assertTrue(s.transcript("daily",true).isEmpty());assertEquals(2,s.transcript("daily",false).size());
            turn(s,"daily","new-derived","继续聊","阿林，接着聊",List.of(updated.id()));s.forget(m.id());
            assertTrue(s.memories("").isEmpty());assertTrue(s.search("","阿林",10).isEmpty());assertEquals(1,s.historySearch("","阿林").size());
        }
    }
    @Test void cancelledFailedDuplicateAndOldMemoryVersionCannotCommit(){
        try(var s=new ConversationStore(temp)){
            s.begin("daily","cancelled","取消输入");s.terminal("cancelled","cancelled");
            assertThrows(ConversationStore.StorageException.class,()->s.finish("cancelled","{}","不应提交","","NEUTRAL",s.version(),true,List.of()));
            s.begin("daily","changed","合成输入");long old=s.version();s.remember("","偏好","新的偏好","manual",0);
            assertThrows(java.util.concurrent.CancellationException.class,()->s.finish("changed","{}","旧记忆下的回复","","NEUTRAL",old,true,List.of()));
            assertThrows(ConversationStore.StorageException.class,()->s.begin("daily","changed","重复输入"));assertTrue(s.transcript("daily",true).isEmpty());
        }
    }
    @Test void namesValuesAndProjectScopesAreLiteralAndIndependent(){
        try(var s=new ConversationStore(temp)){
            s.remember("/a","接口","port=9001 ' ; DROP TABLE sessions; --","manual-a",0);
            s.remember("/b","接口","port=9002","manual-b",0);s.remember("","称呼","博士","manual-global",0);
            assertEquals(2,s.memories("/a").size());assertTrue(s.memories("/a").stream().noneMatch(m->m.value().contains("9002")));assertFalse(s.sessions().isEmpty());
            assertThrows(IllegalArgumentException.class,()->s.remember("","secret","sk-synthetic12345678900","manual",0));
            s.clearMemories();assertTrue(s.allMemories().isEmpty());
        }
    }
    @Test void newerSchemaAndUnwritablePathFailWithoutReplacingData()throws Exception{
        try(var s=new ConversationStore(temp)){turn(s,"daily","keep","原始记录","保留",List.of());}
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+temp.resolve("conversations.sqlite"));var p=c.createStatement()){p.execute("PRAGMA user_version=99");}
        assertThrows(ConversationStore.StorageException.class,()->new ConversationStore(temp));
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+temp.resolve("conversations.sqlite"));var p=c.createStatement();var r=p.executeQuery("SELECT user FROM exchanges WHERE id='keep'")){assertTrue(r.next());assertEquals("原始记录",r.getString(1));}
        Path file=Files.writeString(temp.resolve("not-directory"),"keep");assertThrows(ConversationStore.StorageException.class,()->new ConversationStore(file));assertEquals("keep",Files.readString(file));
    }
    @Test void differentJvmsRecoverTheSameSyntheticDatabase()throws Exception{
        for(String phase:List.of("write","read")){
            String tests=Path.of(MemoryRestartProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
            var command=List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"--module-path",System.getProperty("jdk.module.path"),"--add-modules","com.example.closure","--patch-module","com.example.closure="+tests,"--add-reads","com.example.closure=ALL-UNNAMED","-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),"-m","com.example.closure/app.memory.MemoryRestartProbe",temp.toString(),phase);
            Process child=new ProcessBuilder(command).redirectErrorStream(true).start();assertTrue(child.waitFor(20,java.util.concurrent.TimeUnit.SECONDS));String output=new String(child.getInputStream().readAllBytes());assertEquals(0,child.exitValue(),output);assertTrue(output.contains("MEMORY_PROCESS_PASS"),output);
        }
    }
    @Test void credentialShapedChatContentIsNotStoredOrRecalled(){
        try(var store=new ConversationStore(temp)){
            turn(store,"daily","redacted","api key=sk-synthetic123456789000","sk-synthetic123456789000",List.of());
            var saved=store.transcript("daily",false).getFirst();assertFalse(saved.user().contains("sk-"));assertFalse(saved.json().contains("sk-"));assertFalse(saved.display().contains("sk-"));assertTrue(store.transcript("daily",true).isEmpty());
        }
    }

    @Test void credentialShapedDraftAndSessionTitleAreRedactedToo(){
        try(var store=new ConversationStore(temp)){
            var session=store.create("");String secret="api key=sk-synthetic123456789000";
            store.draft(session.id(),secret);store.begin(session.id(),"credential-title",secret);
            assertFalse(store.session(session.id()).title().contains("sk-"));assertTrue(store.session(session.id()).draft().isEmpty());
        }
    }

}
