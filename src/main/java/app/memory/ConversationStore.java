package app.memory;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Application-owned private SQLite storage. All callers use background executors. */
public final class ConversationStore implements AutoCloseable {
    public record Session(String id, String title, String project, String draft, long updated) {
        @Override public String toString() { return title + (project.isEmpty() ? "" : " · " + Path.of(project).getFileName()); }
    }
    public record Exchange(long sequence, String id, String session, String user, String json,
                           String display, String speech, String emotion, String state, boolean eligible) {
        @Override public String toString() { return user.lines().findFirst().orElse(""); }
    }
    public record Memory(String id, String scope, String key, String value, String source, long updated, long expires, String kind) {
        public boolean learned() { return !kind.isEmpty(); }
        public boolean unbound() { return scope.equals(UNBOUND); }
        @Override public String toString() {
            return (AutomaticMemory.isWork(kind) ? kind + " · " + key.substring("工作 · ".length()) : key) + "：" + value;
        }
    }
    public record Summary(long through, String text) { }
    public record WorkItem(Memory memory, String sessionId, String sessionTitle, boolean corrected) {
        public String category() {
            return memory.kind().equals("项目") ? "项目约定" : memory.kind();
        }
    }
    public record WorkSource(Session session, String words) { }
    public static final class StorageException extends RuntimeException {
        StorageException() { super("无法读写本地会话数据，请检查目录权限、可用空间及是否已有可露正在运行。原数据未被替换。"); }
    }
    @FunctionalInterface private interface SqlTask<T> { T get() throws Exception; }
    private final Clock clock;
    private Connection db;
    private FileChannel lockChannel;
    private FileLock lock;
    private boolean closed;

    public ConversationStore(Path directory) { this(directory, Clock.systemDefaultZone()); }
    public ConversationStore(Path directory, Clock clock) {
        this.clock = clock;
        try {
            Files.createDirectories(directory);
            try { Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------")); }
            catch (UnsupportedOperationException ignored) { }
            lockChannel = FileChannel.open(directory.resolve("conversations.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = lockChannel.tryLock(); if (lock == null) throw new IllegalStateException();
            Class.forName("org.sqlite.JDBC");
            db = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("conversations.sqlite"));
            try (Statement s = db.createStatement()) {
                s.execute("PRAGMA foreign_keys=ON"); s.execute("PRAGMA busy_timeout=2500"); s.execute("PRAGMA journal_mode=WAL");
                int version; try (ResultSet r=s.executeQuery("PRAGMA user_version")) { if(!r.next())throw new SQLException();version=r.getInt(1); }
                if (version > 1) throw new IllegalStateException("Newer schema");
                if (version == 0) transaction(() -> {
                    s.execute("CREATE TABLE sessions(id TEXT PRIMARY KEY,title TEXT NOT NULL,project TEXT NOT NULL,draft TEXT NOT NULL DEFAULT '',draft_time INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)");
                    s.execute("CREATE TABLE exchanges(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT NOT NULL UNIQUE,session TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,user TEXT NOT NULL,json TEXT NOT NULL DEFAULT '',display TEXT NOT NULL DEFAULT '',speech TEXT NOT NULL DEFAULT '',emotion TEXT NOT NULL DEFAULT 'NEUTRAL',state TEXT NOT NULL,eligible INTEGER NOT NULL DEFAULT 0)");
                    s.execute("CREATE INDEX session_order ON exchanges(session,seq)");
                    s.execute("CREATE TABLE memories(id TEXT PRIMARY KEY,scope TEXT NOT NULL,key TEXT NOT NULL,value TEXT NOT NULL,source TEXT NOT NULL,updated INTEGER NOT NULL,expires INTEGER NOT NULL DEFAULT 0,UNIQUE(scope,key))");
                    s.execute("CREATE TABLE uses(exchange TEXT NOT NULL REFERENCES exchanges(id) ON DELETE CASCADE,memory TEXT NOT NULL,PRIMARY KEY(exchange,memory))");
                    s.execute("CREATE TABLE summaries(session TEXT PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,through_seq INTEGER NOT NULL,text TEXT NOT NULL)");
                    s.execute("CREATE TABLE settings(key TEXT PRIMARY KEY,value TEXT NOT NULL)");
                    s.execute("INSERT INTO settings VALUES('memory-version','0')"); s.execute("PRAGMA user_version=1"); return null;
                });
                // Additive v1 extension. Older releases can still open this database.
                transaction(() -> {
                    s.execute("""
                            CREATE TABLE IF NOT EXISTS learned(
                                memory TEXT PRIMARY KEY REFERENCES memories(id) ON DELETE CASCADE,
                                kind TEXT NOT NULL, pinned INTEGER NOT NULL DEFAULT 0)
                            """);
                    s.execute("""
                            CREATE TABLE IF NOT EXISTS superseded(
                                exchange TEXT PRIMARY KEY REFERENCES exchanges(id) ON DELETE CASCADE)
                            """);
                    s.execute("""
                            CREATE TABLE IF NOT EXISTS handoffs(
                                source TEXT PRIMARY KEY NOT NULL REFERENCES exchanges(id) ON DELETE CASCADE,
                                progress TEXT NOT NULL, pending TEXT NOT NULL, next_step TEXT NOT NULL,
                                updated INTEGER NOT NULL)
                            """);
                    s.execute("""
                            CREATE TRIGGER IF NOT EXISTS invalidate_handoff AFTER UPDATE OF eligible ON exchanges
                            WHEN OLD.eligible=1 AND NEW.eligible=0
                            BEGIN DELETE FROM handoffs WHERE source=NEW.id; END
                            """);
                    return null;
                });
                s.executeUpdate("UPDATE exchanges SET state='interrupted',eligible=0 WHERE state='pending'");
            }
            ensure("daily", "日常通讯", "");
            try (var paths=Files.list(directory)) {
                for (Path p:paths.filter(Files::isRegularFile).toList()) {
                    try { Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------")); }
                    catch (UnsupportedOperationException ignored) { }
                }
            }
        } catch (Exception failure) { close(); throw new StorageException(); }
    }
    private <T> T read(SqlTask<T> task) {
        if (closed || db == null) throw new StorageException();
        try { return task.get(); } catch (IllegalArgumentException | java.util.concurrent.CancellationException error) { throw error; }
        catch (Exception error) { throw new StorageException(); }
    }
    private <T> T transaction(SqlTask<T> task) throws Exception {
        if(!db.getAutoCommit())return task.get();
        db.setAutoCommit(false);
        try { T result=task.get(); db.commit(); return result; }
        catch (Exception failure) { db.rollback(); throw failure; }
        finally { db.setAutoCommit(true); }
    }
    private int update(String sql,Object... values) throws SQLException {
        try (PreparedStatement p=db.prepareStatement(sql)) { bind(p,values); return p.executeUpdate(); }
    }
    private static void bind(PreparedStatement p,Object... values) throws SQLException { for(int i=0;i<values.length;i++) p.setObject(i+1,values[i]); }
    private long now() { return clock.millis(); }
    public Clock clock() { return clock; }
    public synchronized Session ensure(String id,String title,String project) {
        return read(() -> { update("INSERT OR IGNORE INTO sessions(id,title,project,updated) VALUES(?,?,?,?)",id,title,project,now()); return session(id); });
    }
    public synchronized Session create(String project) { return ensure(UUID.randomUUID().toString(),"新会话",project); }
    public synchronized Session session(String id) {
        return read(() -> { try (PreparedStatement p=db.prepareStatement("SELECT * FROM sessions WHERE id=?")) {
            bind(p,id); try(ResultSet r=p.executeQuery()) { if(!r.next()) throw new IllegalStateException(); return new Session(r.getString("id"),r.getString("title"),r.getString("project"),r.getString("draft"),r.getLong("updated")); }
        }});
    }
    public synchronized List<Session> sessions() {
        return read(() -> { List<Session> rows=new ArrayList<>(); try (Statement p=db.createStatement();ResultSet r=p.executeQuery("SELECT * FROM sessions ORDER BY updated DESC,id")) {
            while(r.next()) rows.add(new Session(r.getString("id"),r.getString("title"),r.getString("project"),r.getString("draft"),r.getLong("updated")));
        } return List.copyOf(rows); });
    }
    public synchronized void draft(String session,String text) { draft(session,text,System.currentTimeMillis()); }
    public synchronized void draft(String session,String text,long editedAt) { read(() -> update("UPDATE sessions SET draft=?,draft_time=? WHERE id=? AND draft_time<=?",MemoryRules.secret(text)?"":text,editedAt,session,editedAt)); }
    public synchronized String setting(String key,String fallback) {
        return read(() -> { try(PreparedStatement p=db.prepareStatement("SELECT value FROM settings WHERE key=?")) { bind(p,key);try(ResultSet r=p.executeQuery()) { return r.next()?r.getString(1):fallback; } } });
    }
    public synchronized void putSetting(String key,String value) { read(() -> update("INSERT INTO settings VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",key,value)); }
    synchronized void selectSession(String id) {
        read(() -> update("""
                INSERT INTO settings(key,value) SELECT 'active-session',id FROM sessions WHERE id=?
                ON CONFLICT(key) DO UPDATE SET value=excluded.value
                """, id));
    }
    public synchronized long version() { return Long.parseLong(setting("memory-version","0")); }
    private void invalidate() throws SQLException { update("UPDATE settings SET value=CAST(value AS INTEGER)+1 WHERE key='memory-version'");update("DELETE FROM summaries"); }
    public synchronized void begin(String session,String id,String user) {
        read(() -> transaction(() -> {
            update("INSERT INTO exchanges(id,session,user,state) VALUES(?,?,?,'pending')",id,session,MemoryRules.secret(user)?"[含凭据的消息未保存]":user);
            String title=MemoryRules.secret(user)?"含凭据的消息":shortText(user.strip().lines().findFirst().orElse("新会话"),30);
            update("UPDATE sessions SET title=CASE WHEN title='新会话' THEN ? ELSE title END,draft='',updated=? WHERE id=?",title,now(),session); return null;
        }));
    }
    public synchronized Exchange finish(String id,String json,String display,String speech,String emotion,long expectedVersion,boolean eligible,List<String> used) {
        return read(() -> transaction(() -> {
            if(version()!=expectedVersion) throw new java.util.concurrent.CancellationException("记忆已更新，本次旧上下文回复已停止。");
            boolean redacted=MemoryRules.secret(json)||MemoryRules.secret(display)||MemoryRules.secret(speech);
            String storedDisplay=redacted?"[含凭据的回复未保存]":display;
            int count=update("UPDATE exchanges SET json=?,display=?,speech=?,emotion=?,state='completed',eligible=? WHERE id=? AND state='pending'",redacted?"{}":json,storedDisplay,redacted?"":speech,emotion,redacted?0:(eligible?1:0),id);
            update("UPDATE exchanges SET eligible=0 WHERE id=? AND user='[含凭据的消息未保存]'",id);
            if(count!=1) throw new IllegalStateException();
            for(String memory:used) update("INSERT OR IGNORE INTO uses VALUES(?,?)",id,memory);
            try(PreparedStatement p=db.prepareStatement("SELECT * FROM exchanges WHERE id=?")){bind(p,id);try(ResultSet r=p.executeQuery()){if(!r.next())throw new SQLException();return exchange(r);}}
        }));
    }
    public synchronized void terminal(String id,String state) { read(() -> update("UPDATE exchanges SET state=?,eligible=0 WHERE id=? AND state='pending'",state,id)); }
    /** A queued command must still have its source. Hold the store lock until the command finishes. */
    public synchronized String executeCommand(String session, String input, String source) {
        return read(() -> {
            try (var p = db.prepareStatement("""
                    SELECT s.project FROM exchanges e JOIN sessions s ON s.id=e.session
                    WHERE e.id=? AND e.session=? AND e.state='pending'
                    """)) {
                bind(p, source, session);
                String project;
                try (var row = p.executeQuery()) {
                    if (!row.next()) throw new java.util.concurrent.CancellationException("原会话记录已移除");
                    project = row.getString(1);
                }
                return MemoryRules.execute(this, project, input, source);
            }
        });
    }
    private static Exchange exchange(ResultSet r) throws SQLException {
        return new Exchange(r.getLong("seq"),r.getString("id"),r.getString("session"),r.getString("user"),r.getString("json"),r.getString("display"),r.getString("speech"),r.getString("emotion"),r.getString("state"),r.getBoolean("eligible"));
    }
    public synchronized List<Exchange> transcript(String session,boolean eligible) {
        return read(() -> { List<Exchange> rows=new ArrayList<>();try(PreparedStatement p=db.prepareStatement("SELECT * FROM (SELECT * FROM exchanges WHERE session=?"+(eligible?" AND state='completed' AND eligible=1 AND id NOT IN (SELECT exchange FROM superseded)":"")+" ORDER BY seq DESC LIMIT 1000) ORDER BY seq")) {
            bind(p,session);try(ResultSet r=p.executeQuery()) { while(r.next()) rows.add(exchange(r)); }
        }return List.copyOf(rows); });
    }
    public synchronized List<Exchange> search(String project,String query,int limit) {
        return read(() -> { List<Exchange> rows=new ArrayList<>();try(PreparedStatement p=db.prepareStatement("SELECT e.* FROM exchanges e JOIN sessions s ON s.id=e.session WHERE s.project=? AND e.eligible=1 AND e.state='completed' AND e.id NOT IN (SELECT exchange FROM superseded) AND (instr(lower(e.user),lower(?))>0 OR instr(lower(e.display),lower(?))>0) ORDER BY e.seq DESC LIMIT ?")) {
            bind(p,project,query,query,Math.min(100,Math.max(1,limit)));try(ResultSet r=p.executeQuery()) { while(r.next()) rows.add(exchange(r)); }
        }return List.copyOf(rows); });
    }
    synchronized List<Exchange> recentInScope(String project) {
        return read(() -> {
            try (var p = db.prepareStatement("""
                    SELECT e.* FROM exchanges e JOIN sessions s ON s.id=e.session
                    WHERE s.project=? AND e.eligible=1 AND e.state='completed'
                    AND e.id NOT IN (SELECT exchange FROM superseded) ORDER BY e.seq DESC LIMIT 8
                    """)) {
                bind(p,project);
                var rows = new ArrayList<Exchange>();
                try (var r = p.executeQuery()) { while (r.next()) rows.add(exchange(r)); }
                return rows;
            }
        });
    }
    public synchronized List<Exchange> historySearch(String project,String query){
        return read(()->{List<Exchange> rows=new ArrayList<>();try(PreparedStatement p=db.prepareStatement("SELECT e.* FROM exchanges e JOIN sessions s ON s.id=e.session WHERE s.project=? AND (instr(lower(e.user),lower(?))>0 OR instr(lower(e.display),lower(?))>0) ORDER BY e.seq DESC LIMIT 100")){bind(p,project,query,query);try(ResultSet r=p.executeQuery()){while(r.next())rows.add(exchange(r));}}return List.copyOf(rows);});
    }
    public synchronized List<String> dependencies(java.util.Set<String> exchanges){
        if(exchanges.isEmpty())return List.of();
        return read(()->{List<String> ids=new ArrayList<>();String marks=String.join(",",java.util.Collections.nCopies(exchanges.size(),"?"));try(PreparedStatement p=db.prepareStatement("SELECT DISTINCT memory FROM uses WHERE exchange IN("+marks+")")){bind(p,exchanges.toArray());try(ResultSet r=p.executeQuery()){while(r.next())ids.add(r.getString(1));}}return List.copyOf(ids);});
    }
    // A namespace that cannot collide with an absolute project directory. Only personal facts are global.
    private static final String UNBOUND = "@unbound";
    public static String localScope(String project) { return project.isEmpty() ? UNBOUND : project; }
    private static final String MEMORY_QUERY = """
            SELECT m.*, coalesce(l.kind,'') AS kind FROM memories m
            LEFT JOIN learned l ON l.memory=m.id
            """;

    private List<Memory> queryMemories(String filter, Object... args) throws SQLException {
        var rows = new ArrayList<Memory>();
        try (var p = db.prepareStatement(MEMORY_QUERY + filter + " ORDER BY m.updated DESC,m.rowid DESC")) {
            bind(p,args);
            try (var r = p.executeQuery()) {
                while (r.next()) rows.add(memory(r));
            }
        }
        return List.copyOf(rows);
    }

    public synchronized List<Memory> memories(String project) {
        return read(() -> queryMemories(" WHERE (m.scope='' OR m.scope=?) AND (m.expires=0 OR m.expires>?)",
                localScope(project), now()));
    }

    private static Memory memory(ResultSet row) throws SQLException {
        return new Memory(row.getString("id"), row.getString("scope"), row.getString("key"),
                row.getString("value"), row.getString("source"), row.getLong("updated"),
                row.getLong("expires"), row.getString("kind"));
    }

    /** Resolve both ends from saved sessions. A preview directory or a matching folder name is insufficient. */
    public synchronized List<WorkItem> workItems(String ownerId) {
        return read(() -> {
            var items = new ArrayList<WorkItem>();
            try (var statement = db.prepareStatement("""
                    SELECT m.*, l.kind, l.pinned, e.session, origin.title FROM memories m
                    JOIN learned l ON l.memory=m.id
                    JOIN exchanges e ON e.id=m.source AND e.state='completed'
                    JOIN sessions origin ON origin.id=e.session
                    JOIN sessions owner ON owner.id=? AND owner.project=origin.project
                    WHERE m.scope=CASE WHEN owner.project='' THEN ? ELSE owner.project END
                      AND l.kind IN ('待办','进展','完成','项目') AND (m.expires=0 OR m.expires>?)
                    ORDER BY CASE l.kind WHEN '待办' THEN 0 WHEN '进展' THEN 1
                          WHEN '项目' THEN 2 ELSE 3 END, m.updated DESC, m.rowid DESC
                    """)) {
                bind(statement, ownerId, UNBOUND, now());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) items.add(new WorkItem(memory(rows), rows.getString("session"),
                            rows.getString("title"), rows.getBoolean("pinned")));
                }
            }
            return List.copyOf(items);
        });
    }

    /** Do not follow an old row after its source, text, scope, or lifecycle has changed. */
    public synchronized WorkSource workSource(String ownerId, WorkItem item) {
        if (!workItems(ownerId).contains(item)) return null;
        var turn = memorySource(item.memory());
        return turn == null ? null : new WorkSource(session(turn.session()), turn.user());
    }

    public synchronized Exchange memorySource(Memory memory) {
        return read(() -> {
            try (var p = db.prepareStatement("SELECT e.* FROM exchanges e JOIN memories m ON m.source=e.id WHERE m.id=? AND m.source=?")) {
                bind(p,memory.id(),memory.source());
                try (var r = p.executeQuery()) { return r.next() ? exchange(r) : null; }
            }
        });
    }

    /** One transaction for all grounded facts. A memory failure never rolls back the completed reply. */
    public synchronized void learn(Exchange turn, String hints) {
        if (!turn.eligible() || !turn.state().equals("completed") || !AutomaticMemory.enabled(this)) return;
        var facts = AutomaticMemory.extract(turn.user(),hints);
        if (facts.isEmpty()) return;
        read(() -> transaction(() -> {
            String project;
            try (var p = db.prepareStatement("""
                    SELECT s.project FROM exchanges e JOIN sessions s ON s.id=e.session
                    WHERE e.id=? AND e.seq=? AND e.user=? AND e.eligible=1 AND e.state='completed'
                    """)) {
                bind(p,turn.id(),turn.sequence(),turn.user());
                try (var r = p.executeQuery()) {
                    if (!r.next()) return null;
                    project = r.getString(1);
                }
            }
            for (var fact : facts) {
                String scope = fact.kind().equals("个人") ? project : localScope(project);
                learnFact(scope,turn,fact);
            }
            return null;
        }));
    }

    private void learnFact(String scope, Exchange turn, AutomaticMemory.Fact fact) throws SQLException {
        String key = fact.key();
        var current = queryMemories(" WHERE m.scope=? AND m.key=?",scope,key);
        if (current.isEmpty() && fact.work()) {
            // Older builds kept the issue suffix. Reuse one exact scoped spelling in place.
            current = queryMemories(" WHERE m.scope=? AND m.key IN (?,?,?) AND m.expires>?",
                    scope,key + "的问题",key + "的那个问题",key + "的这个问题",now());
            if (current.size() > 1) return;
            if (!current.isEmpty()) key = current.getFirst().key();
        }
        String id = UUID.randomUUID().toString();
        if (!current.isEmpty()) {
            var old = current.getFirst();
            // Explicitly entered or edited facts win. A delayed earlier turn cannot undo a later one.
            if (!old.learned()) return;
            if (old.value().equals(fact.value())) {
                update("INSERT OR IGNORE INTO uses(exchange,memory) VALUES(?,?)",turn.id(),old.id());
                return;
            }
            try (var p = db.prepareStatement("""
                    SELECT e.seq FROM learned l JOIN exchanges e ON e.id=?
                    WHERE l.memory=? AND l.pinned=0
                    """)) {
                bind(p,old.source(),old.id());
                try (var r = p.executeQuery()) {
                    if (!r.next()) return;
                    if (r.getLong(1) >= turn.sequence()) {
                        if (!turn.id().equals(old.source()))
                            update("INSERT OR IGNORE INTO superseded(exchange) VALUES(?)",turn.id());
                        return;
                    }
                }
            }
            retire(old,turn.id());
            id = old.id();
        }
        long time = now();
        long expires = fact.work() ? time + java.time.Duration.ofDays(14).toMillis() : 0;
        update("""
                INSERT INTO memories VALUES(?,?,?,?,?,?,?) ON CONFLICT(scope,key) DO UPDATE SET
                value=excluded.value,source=excluded.source,updated=excluded.updated,expires=excluded.expires
                """,id,scope,key,fact.value(),turn.id(),time,expires);
        update("INSERT INTO learned(memory,kind) VALUES(?,?) ON CONFLICT(memory) DO UPDATE SET kind=excluded.kind",id,fact.kind());
        update("INSERT OR IGNORE INTO uses(exchange,memory) VALUES(?,?)",turn.id(),id);
    }

    // Suppress obsolete context without invalidating the original transcript or its handwritten handoff.
    private void retire(Memory entry, String replacement) throws SQLException {
        update("""
                INSERT OR IGNORE INTO superseded(exchange)
                SELECT exchange FROM uses WHERE memory=? AND exchange<>?
                """,entry.id(),replacement);
        invalidate();
    }

    synchronized void expireMemories() {
        read(() -> transaction(() -> {
            for (var entry : queryMemories(" WHERE m.expires>0 AND m.expires<=?",now())) {
                if (!entry.learned()) { forget(entry.id()); continue; }
                retire(entry,"");
                update("DELETE FROM uses WHERE memory=?",entry.id());
                update("DELETE FROM memories WHERE id=?",entry.id());
            }
            return null;
        }));
    }

    private void exclude(Memory old) throws SQLException {
        update("UPDATE exchanges SET eligible=0 WHERE id=? OR id IN(SELECT exchange FROM uses WHERE memory=?) OR (session IN(SELECT id FROM sessions WHERE project=? OR ?='') AND (instr(user,?)>0 OR instr(display,?)>0))",old.source(),old.id(),old.unbound()?"":old.scope(),old.scope(),old.value(),old.value());
    }
    public synchronized Memory remember(String scope,String key,String value,String source,long expires) {
        if(key.isBlank()||value.isBlank()||key.length()>120||value.length()>2000||MemoryRules.secret(key+"="+value)) throw new IllegalArgumentException("记忆内容为空、过长或包含凭据，请检查后再保存。");
        return read(() -> transaction(() -> {
            Memory old=allMemories().stream().filter(m->m.scope().equals(scope)&&m.key().equals(key)).findFirst().orElse(null);
            if(old!=null) {
                exclude(old);
                update("UPDATE learned SET pinned=1 WHERE memory=?",old.id());
            }
            String id=old==null?UUID.randomUUID().toString():old.id();update("INSERT INTO memories VALUES(?,?,?,?,?,?,?) ON CONFLICT(scope,key) DO UPDATE SET value=excluded.value,source=excluded.source,updated=excluded.updated,expires=excluded.expires",id,scope,key,value,source,now(),expires);invalidate();return new Memory(id,scope,key,value,source,now(),expires,old==null?"":old.kind());
        }));
    }
    public synchronized void editMemory(Memory selected, String value) {
        editMemory(selected, value, selected.kind());
    }
    public synchronized void editMemory(Memory selected, String value, String kind) {
        boolean reclassify = !selected.kind().equals(kind);
        if (reclassify && (!AutomaticMemory.isWork(selected.kind()) || kind == null || !AutomaticMemory.isWork(kind)))
            throw new IllegalArgumentException("只能更改工作事项的进度状态。");
        read(() -> transaction(() -> {
            requireCurrent(selected);
            remember(selected.scope(), selected.key(), value, selected.source(), selected.expires());
            if (reclassify && update("UPDATE learned SET kind=? WHERE memory=?",kind,selected.id()) != 1)
                throw new IllegalArgumentException("工作记录已变更，请刷新后再编辑。");
            return null;
        }));
    }
    private void requireCurrent(Memory selected) {
        if (!read(() -> queryMemories(" WHERE m.id=? AND (m.expires=0 OR m.expires>?)", selected.id(), now())).contains(selected))
            throw new IllegalArgumentException("记忆已变更、过期或删除，请刷新后再操作。");
    }
    public synchronized void forget(Memory selected) {
        requireCurrent(selected);
        forget(selected.id());
    }
    public synchronized void forget(String id) {
        read(() -> transaction(() -> {
            var current = queryMemories(" WHERE m.id=?",id);
            if (current.isEmpty()) return null;
            var old = current.getFirst();
            exclude(old);update("DELETE FROM memories WHERE id=?",id);update("DELETE FROM uses WHERE memory=?",id);invalidate();return null;
        }));
    }
    public synchronized void clearMemories() { read(() -> transaction(() -> { for(Memory m:allMemories()) exclude(m);update("DELETE FROM memories");update("DELETE FROM uses");invalidate();return null; })); }
    public synchronized List<Memory> allMemories() { return read(() -> queryMemories("")); }
    // A fact belongs to its current source, even when it was selected by other conversations.
    private static final String SOURCED = """
            SELECT m.id FROM memories m JOIN exchanges e ON e.id=m.source WHERE e.session=?
            """;

    public synchronized void delete(String id) {
        if(id.equals("daily"))throw new IllegalArgumentException("日常通讯请使用清空记录，保留入口。");
        removeHistory(id, true, 0);
    }
    public synchronized void clearTranscript(String id) { clearTranscript(id, now()); }
    synchronized void clearTranscript(String id, long clearedAt) { removeHistory(id, false, clearedAt); }

    private void removeHistory(String id, boolean removeSession, long clearedAt) {
        read(() -> transaction(() -> {
            // Invalidate dependent replies and their handoffs, never unrelated turns with similar text.
            update("UPDATE exchanges SET eligible=0 WHERE id IN (SELECT exchange FROM uses WHERE memory IN ("
                    + SOURCED + "))", id);
            update("DELETE FROM uses WHERE memory IN (" + SOURCED + ")", id);
            update("DELETE FROM memories WHERE id IN (" + SOURCED + ")", id);
            // Foreign keys remove the target's turns, uses, learned metadata and handwritten handoffs.
            if (removeSession) {
                update("UPDATE settings SET value='daily' WHERE key='active-session' AND value=?", id);
                if (update("DELETE FROM sessions WHERE id=?", id) != 1)
                    throw new IllegalArgumentException("会话已不存在，请刷新列表。");
            } else {
                update("DELETE FROM exchanges WHERE session=?", id);
                if (update("""
                        UPDATE sessions SET draft='',draft_time=max(draft_time,?),
                            title=CASE WHEN id='daily' THEN '日常通讯' ELSE '新会话' END WHERE id=?
                        """, clearedAt, id) != 1)
                    throw new IllegalArgumentException("会话已不存在，请刷新列表。");
            }
            invalidate();
            return null;
        }));
    }
    public synchronized void archive(String id) { read(() -> transaction(() -> {
        Session old=session(id);List<Exchange> turns=transcript(id,false);
        if(!turns.isEmpty()) { String archive=UUID.randomUUID().toString();ensure(archive,shortText(turns.getFirst().user(),30),old.project());update("UPDATE exchanges SET session=? WHERE session=?",archive,id);update("UPDATE summaries SET session=? WHERE session=?",archive,id); }
        update("UPDATE sessions SET draft='' WHERE id=?",id);return null;
    })); }
    // Use the same eligibility boundary as recall, including expiry before the next chat request.
    private static final String HANDOFF_FROM = """
            FROM exchanges e JOIN sessions s ON s.id=e.session
            LEFT JOIN handoffs h ON h.source=e.id
            WHERE s.project=? AND e.eligible=1 AND e.state='completed'
              AND NOT EXISTS (SELECT 1 FROM uses u JOIN memories m ON m.id=u.memory
                WHERE u.exchange=e.id AND m.expires>0 AND m.expires<=?
                  AND NOT EXISTS (SELECT 1 FROM learned l WHERE l.memory=m.id))
            """;

    public synchronized Handoff.Board handoffs(String sessionId) {
        return read(() -> {
            String project = session(sessionId).project();
            long time = now();
            List<Handoff> history = new ArrayList<>();
            String select = """
                    SELECT e.id,e.session,s.title,substr(e.display,1,240) AS answer,
                           h.progress,h.pending,h.next_step,h.updated,
                    """;
            try (var query = db.prepareStatement(select + " substr(e.user,1,240) AS question " + HANDOFF_FROM
                    + " AND h.source IS NOT NULL ORDER BY h.updated DESC,e.seq DESC")) {
                bind(query, project, time);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) history.add(handoff(rows));
                }
            }
            Handoff latest;
            try (var query = db.prepareStatement(select + " e.user AS question " + HANDOFF_FROM
                    + " AND e.session=? ORDER BY e.seq DESC LIMIT 1")) {
                bind(query, project, time, sessionId);
                try (var rows = query.executeQuery()) {
                    latest = rows.next() ? handoff(rows) : null;
                }
            }
            var facts = memories(project).stream().filter(m -> m.scope().equals(project) || (project.isEmpty() && m.unbound())).limit(3).toList();
            return new Handoff.Board(project, latest, List.copyOf(history), facts);
        });
    }

    private static Handoff handoff(ResultSet row) throws SQLException {
        String question = row.getString("question");
        long updated = row.getLong("updated");
        var notes = updated == 0 ? Handoff.Notes.draft(question) :
                new Handoff.Notes(row.getString("progress"), row.getString("pending"), row.getString("next_step"));
        return new Handoff(row.getString("id"), row.getString("session"), row.getString("title"),
                shortText(question, 180), shortText(row.getString("answer"), 180), notes, updated);
    }

    private static IllegalArgumentException staleHandoff() {
        return new IllegalArgumentException("记录或来源已变化，请重新打开交接记录。");
    }

    /** Resolve against the live owner. Archiving moves exchanges to a new session in the same scope. */
    public synchronized Session handoffSource(String owner, Handoff entry) {
        return read(() -> {
            try (var query = db.prepareStatement("SELECT e.session,h.updated " + HANDOFF_FROM + " AND e.id=?")) {
                bind(query, session(owner).project(), now(), entry.source());
                try (var row = query.executeQuery()) {
                    if (!row.next() || row.getLong("updated") != entry.updated()) throw staleHandoff();
                    return session(row.getString("session"));
                }
            }
        });
    }

    public synchronized void saveHandoff(String owner, Handoff entry, Handoff.Notes notes) {
        read(() -> transaction(() -> {
            Session source = handoffSource(owner, entry);
            if (!entry.saved() && !source.id().equals(owner)) throw staleHandoff();
            long time = Math.max(now(), entry.updated() + 1);
            int count = entry.saved()
                    ? update("UPDATE handoffs SET progress=?,pending=?,next_step=?,updated=? WHERE source=? AND updated=?",
                            notes.progress(), notes.pending(), notes.next(), time, entry.source(), entry.updated())
                    : update("INSERT INTO handoffs(source,progress,pending,next_step,updated) VALUES(?,?,?,?,?) ON CONFLICT(source) DO NOTHING",
                            entry.source(), notes.progress(), notes.pending(), notes.next(), time);
            if (count != 1) throw staleHandoff();
            return null;
        }));
    }

    public synchronized void deleteHandoff(String owner, Handoff entry) {
        read(() -> transaction(() -> {
            handoffSource(owner, entry);
            if (update("DELETE FROM handoffs WHERE source=? AND updated=?", entry.source(), entry.updated()) != 1)
                throw staleHandoff();
            return null;
        }));
    }

    public synchronized Summary summary(String session,long through,String text) {
        return read(() -> { update("INSERT INTO summaries VALUES(?,?,?) ON CONFLICT(session) DO UPDATE SET through_seq=excluded.through_seq,text=excluded.text",session,through,text);return new Summary(through,text); });
    }
    public static String shortText(String text,int points) { return text.codePointCount(0,text.length())<=points?text:text.substring(0,text.offsetByCodePoints(0,points))+"…"; }
    public static long untilTonight(Clock clock) { return java.time.LocalDate.now(clock).plusDays(1).atStartOfDay(clock.getZone()).toInstant().toEpochMilli(); }
    @Override public synchronized void close() {
        if(closed)return;closed=true;
        try{if(db!=null)db.close();}catch(Exception ignored){}try{if(lock!=null)lock.release();}catch(Exception ignored){}try{if(lockChannel!=null)lockChannel.close();}catch(Exception ignored){}
    }
}
