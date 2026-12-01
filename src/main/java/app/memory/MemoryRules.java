package app.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Narrow whole-message commands. Quoted documents and assistant messages are never extracted. */
public final class MemoryRules {
    private static final Pattern SECRET=Pattern.compile("(?is).*(sk-[a-z0-9_-]{12,}|bearer\\s+\\S+|(?:api[_ -]?key|token|password|密钥|密码)\\s*[：:=]\\s*\\S+).*" );
    private MemoryRules() { }
    public static boolean secret(String value) { return SECRET.matcher(value).matches(); }
    public static String execute(ConversationStore store,String project,String input,String source) {
        String text=input.strip();
        if(text.startsWith("记住项目：")||text.startsWith("记住项目:")) {
            if(project.isEmpty())return "先打开项目并新建项目会话，我才能把这条约定记在对应项目里。";
            save(store,project,text.substring(5).strip(),source);return "记在这个项目里了，博士。可以在设置的会话与记忆中修改。";
        }
        if(text.startsWith("记住：")||text.startsWith("记住:")) {
            save(store,"",text.substring(3).strip(),source);return "记住了，博士。这条记忆已经保存在本机。";
        }
        if(text.startsWith("忘掉：")||text.startsWith("忘掉:")) {
            String term=text.substring(3).strip();if(term.isEmpty())return "告诉我要忘掉哪条记忆，博士。";
            List<ConversationStore.Memory> matches=store.memories(project).stream().filter(m->m.key().contains(term)||m.value().contains(term)).toList();
            for(var m:matches)store.forget(m.id());
            return matches.isEmpty()?"没有找到对应的有效记忆，博士。你可以在设置里查看。":"已经忘掉了，博士。相关原文和派生内容也不会再进入后续上下文。";
        }
        if(text.startsWith("更正记忆：")||text.startsWith("更正记忆:")) {
            String[] pair=text.substring(5).split("[=＝]",2);
            if(pair.length!=2||pair[0].isBlank()||pair[1].isBlank())return "用“更正记忆：名称=新内容”告诉我，博士；也可以在设置里直接编辑。";
            var matches=store.memories(project).stream().filter(m->m.key().equals(pair[0].strip())).toList();
            if(matches.size()!=1)return "这个名称没有唯一对应的记忆，请在设置中选择要更正的那一条，博士。";
            var old=matches.getFirst();store.remember(old.scope(),old.key(),pair[1].strip(),source,old.expires());return "更正好了，博士。之后按新的内容来。";
        }
        return null;
    }
    private static void save(ConversationStore store,String scope,String value,String source) {
        String[] pair=value.split("[=＝]",2);String key=pair.length==2?pair[0].strip():key(value);String content=pair.length==2?pair[1].strip():value;
        long expires=content.matches("(?s).*(今天|今晚|今日).*" )?ConversationStore.untilTonight(store.clock()):0;
        store.remember(scope,key,content,source,expires);
    }
    private static String key(String value) {
        if(value.matches("^(以后)?(请)?叫我.+"))return "称呼";
        if(value.matches("(?s).*(回复|回答|解释).*(简短|详细|简洁|中文|英文).*"))return "回复偏好";
        try{return "约定-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))).substring(0,8);}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
    public static void automatic(ConversationStore store,String input,String source) {
        if(!store.setting("auto-memory","false").equals("true"))return;
        String text=input.strip();
        if(text.length()>120||text.contains("\n")||text.matches("(?s).*[\"“”‘’`《》].*")||text.matches("(?s).*(假设|比如|引用|他说|她说|今天|今晚|暂时|密钥|密码|token|API).*"))return;
        if(text.matches("^(以后)?(请)?叫我[^，。！？!?]{1,24}[。！!]?$")
                ||text.matches("^我(?:希望|习惯|喜欢)(?:你)?(?:的)?(?:回复|回答|解释)[^。！？!?]{1,50}[。！!]?$") )
            store.remember("",key(text),text,source,0);
    }
}
