package app.memory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Only the current speaker's own clauses are eligible. A hint can classify a clause, never supply its text. */
public final class AutomaticMemory {
    private AutomaticMemory() { }

    public static final String INSTRUCTIONS = """

            可选扩展字段 memoryHints 是一个字符串。仅从本轮用户亲口陈述的稳定事实、明确决定、共同经历、进度和待办中选择最多四条。没有就省略字段。
            每行用“类别|主题|原文”，多行用 JSON 转义换行。类别限个人、项目、经历、进展、待办、完成。主题取原文里连续的简短名词。同一事项沿用相同主题。原文逐字复制完整短句，按逗号、句号或换行分隔，保留否定和时间。示例格式为 待办|主题词|含主题词的完整用户分句
            跳过疑问、引文、示例、敏感内容、未经确认的推断和助手建议。不要在正文或朗读里提及扩展字段或承诺已存好。
            """;

    private static final Set<String> KINDS = Set.of("个人","项目","经历","进展","待办","完成");
    private static final Pattern UNSUITABLE = Pattern.compile(
            "(?i)[\"“”‘’\u0060《》「」]|假设|假如|如果|比如|例如|举例|举个例子|示例|引用|转述|他说|她说|原文|日志如下|不要记|别记|不用记|不必记|请忘掉|"
            + "密钥|密码|口令|验证码|身份证|银行卡|token|api[ _-]?key|bearer|https?://|\\b\\d{11,}\\b|\\S+@\\S+\\.\\S+|(?m:^\\s*[>＃#])");
    private static final Pattern CLAUSE = Pattern.compile("([^。！？!?，,；;\\r\\n]+)([。！？!?，,；;\\r\\n]|$)");
    private static final Pattern PREFERENCE = Pattern.compile(
            "^我(?:现在|已经|一直|平时|其实|最近)?(?:不再|不太|更|不)?(?:喜欢|习惯|偏好)(.{1,30}?)(?:了)?$");
    private static final Pattern PENDING = Pattern.compile("还没有|还没|尚未|还得|还需|还要|有待|待办|接下来|下一步|明天(?:先|再|要)|回头(?:再|要)|计划(?:先|再|把|做)|没处理完");
    private static final Pattern DONE = Pattern.compile("已(?:经)?(?:完成|解决|修复|修好|处理好|处理|搞定|合并|上线|优化好|通过|做完|改完)|修好了|完成了|做完了|搞定了|解决了|修复了|处理好了|不用再|取消了|不再需要");
    private static final Pattern DECISION = Pattern.compile("决定|确定了|定下来了|定稿|约定|统一用|统一使用|改用|改为|沿用|默认用|以后都用|就用|选用|采用");
    private static final Pattern PROGRESS = Pattern.compile("我(?:们)?最近在|(?:正在|还在)(?:做|改|写|重构|调试|测试|开发|处理|排查|解决|修复|优化)|进展|目前在|做到第|卡在|已完成");
    private static final Pattern EXPERIENCE = Pattern.compile("我们(?:上次|之前|一起|曾经)|上次我们|我(?:以前|曾经|上次|之前).*(?:过|了)");
    private static final Pattern SUBJECT_END = Pattern.compile("还没|尚未|还得|还需|还要|有待|已经|基本|已|终于|完成了|确定了|决定|统一|采用|改用|改为|就用|选用|修好了|解决了|做好了|做完了|搞定了|不再需要|不用再|取消了|[：:]");
    private static final Pattern PREFIX = Pattern.compile("^(?:但是|不过|然后|所以|另外|但|我(?:们)?|这个项目|项目里|目前|最近|现在|正在|已经|以后|明天|接下来|下一步|回头|计划|还要|还得|还需要|先|再|要|把|完成了|完成|解决了|修复了|优化|检查|复查|复测|排查|测试|看看|查一下|查|改一下|做一下|用|[：: ])+");

    public static boolean enabled(ConversationStore store) {
        return "true".equals(store.setting("auto-memory","true"));
    }

    public static boolean suitable(String input) {
        return !input.isBlank() && input.length() <= 1600 && !MemoryRules.secret(input)
                && !UNSUITABLE.matcher(input).find();
    }

    record Fact(String kind, String key, String value) {
        boolean work() { return isWork(kind); }
    }

    static boolean isWork(String kind) {
        return kind.equals("进展") || kind.equals("待办") || kind.equals("完成");
    }

    static List<Fact> extract(String input, String hints) {
        if (!suitable(input)) return List.of();
        var suggestions = new LinkedHashMap<String,String[]>();
        if (hints.length() <= 1600) {
            for (String line : hints.lines().limit(4).toList()) {
                String[] parts = line.strip().split("\\|", -1);
                if (parts.length != 3 || !KINDS.contains(parts[0]) || !parts[1].matches("[\\p{L}\\p{N}_ .+-]{1,24}")
                        || parts[1].isBlank() || !parts[2].contains(parts[1])) continue;
                suggestions.put(parts[2],parts);
            }
        }
        var facts = new LinkedHashMap<String,Fact>();
        var clauses = CLAUSE.matcher(input);
        while (clauses.find() && facts.size() < 4) {
            String clause = clauses.group(1).strip();
            if (clauses.group(2).matches("[？?]") || clause.length() < 3 || clause.length() > 160
                    || clause.matches(".*(?:吗|么|呢|吧|可能|或许|要不要|打个比方|不确定|据说|假装|好像|是不是).*")
                    || clause.matches("^(?:请(?!叫我|称呼我)|帮我|你|能否|能不能|怎么|如何|为什么|听说|建议|假定|接着上次|继续昨天).*")
                    || clause.matches(".*(?:做到哪|停在哪|聊到哪|哪些|多少|哪里|还有谁|我是谁|进度如何).*")) continue;
            Fact fact = classify(clause, suggestions.get(clause));
            if (fact != null) facts.put(fact.key(),fact);
        }
        return List.copyOf(facts.values());
    }

    private static Fact classify(String clause, String[] hint) {
        boolean fleeting = clause.matches(".*(?:今天|今晚|今日|暂时|这次|这回|本次|仅限|临时).*");
        String kind;
        if (clause.matches("^(?:以后)?(?:请)?(?:叫我|称呼我)[\\p{L}\\p{N}_ .-]{1,24}$") && !fleeting)
            return new Fact("个人","称呼",clause);
        if (clause.matches("^(?:我(?:希望|习惯|喜欢)|以后).*(?:回复|回答|解释|说话|用中文|用英文).*$") && !fleeting)
            return new Fact("个人","回复偏好",clause);
        var preference = PREFERENCE.matcher(clause);
        if (!fleeting && preference.matches())
            return new Fact("个人","个人 · " + preference.group(1),clause);
        boolean pending = PENDING.matcher(clause).find(), done = DONE.matcher(clause).find();
        var progressMarker = PROGRESS.matcher(clause);
        boolean progress = progressMarker.find();
        if (progress && !pending && !done && clause.startsWith("的",progressMarker.end())) return null;
        if (WorkTopic.refersToIssue(clause) && !pending && !done && !progress) return null;
        if (pending) kind = "待办";
        else if (clause.matches(".*(?:没有|没能|未曾|并未|并不|还不|不想|不要|不确定).*")) return null;
        else if (EXPERIENCE.matcher(clause).find() && !WorkTopic.referenceToTask(clause)) kind = "经历";
        else if (done) kind = "完成";
        else if (DECISION.matcher(clause).find()) kind = "项目";
        else if (progress) kind = "进展";
        else if (clause.matches("^我(?:平时|一般|一直|通常|习惯|喜欢|偏好|每天|每周|正在读|就读|的专业).*")) kind = "个人";
        else if (hint != null) {
            kind = hint[0];
            if (kind.equals("完成") || (kind.equals("个人") && !clause.startsWith("我"))) return null;
        } else return null;
        if (fleeting && !isWork(kind)) return null;
        if (isWork(kind)) {
            if (WorkTopic.uncertain(clause, kind.equals("完成"))) return null;
            Pattern status = switch (kind) {
                case "待办" -> PENDING;
                case "完成" -> DONE;
                default -> PROGRESS;
            };
            if (status.matcher(clause).find()) {
                String name = WorkTopic.name(clause,status,pending);
                return name.isEmpty() ? null : new Fact(kind,"工作 · " + name,clause);
            }
        }
        String topic = subject(clause);
        if (hint != null && (topic.equals(clause) || kind.equals("个人") || kind.equals("经历"))) topic = hint[1].strip();
        if (topic.isEmpty()) topic = ConversationStore.shortText(clause,20);
        String prefix = isWork(kind) ? "工作" : kind;
        return new Fact(kind, prefix + " · " + topic, clause);
    }

    private static String subject(String clause) {
        String text = PREFIX.matcher(clause).replaceFirst("");
        var end = SUBJECT_END.matcher(text);
        if (end.find() && end.start() > 0) text = text.substring(0,end.start());
        return ConversationStore.shortText(text.strip(),24);
    }
}
