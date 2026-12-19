package app.memory;

import java.util.regex.Pattern;

/** Make a narrow distinction between referring to past work and naming an item to change. */
final class WorkTopic {
    private WorkTopic() { }

    private static final Pattern REFERENCE = Pattern.compile(
            "(?i)(?:上回|上次|那回|那次|之前|先前|以前|前几天|昨天|上周|原来|刚才|还记得).{0,48}"
            + "(?:问题|故障|毛病|报错|卡住|卡点|难题|待办|没做完的事|bug)");
    private static final Pattern QUESTION_OR_PLAN = Pattern.compile(
            "是否|有没有|能不能|怎么|为什么|如何|什么时候|准备|希望|打算|应该|可能|好像|似乎|以为|听说|据说|"
            + "没说|没确认|没有证据|只完成|只处理|一部分|一半|并没|不能说|不代表|没觉得|并非|不算|未必|还没法|"
            + "没准|是不是|谁说|了没$|了再|才怪|不意味着|要是|万一|[?？]|[吗呢么吧]$");
    // A perfective verb inside a condition or wish does not report a completed task.
    private static final Pattern CONDITIONAL = Pattern.compile(
            "^(?:等(?!待|价|级|分|距|号|式|比|差)|想把|想先|争取)|我(?:们)?(?:想|等|计划|要|希望)|了(?:就|才|再|的?话|以后|之后)|就(?:能|可以|好)");
    private static final Pattern FRAME = Pattern.compile(
            "^(?:我(?:们)?|但是|不过|然后|所以|另外|但|目前|最近|现在|当时|已经|终于|刚刚|把|"
            + "(?:上次|上回|之前|先前|过去|那次|昨天|前几天|上周|明天|下周|回头)的?|这个|那个|这项|那项|"
            + "遇到的|碰到的|提到的|提过的|说过的|说的|卡住的|提的|讨论过的|[：: ])++");
    private static final Pattern ACTION = Pattern.compile(
            "^(?:了|要|(?:再|先)(?=把|优化|处理|解决|修|做|改|看|查|检查|测试|重构|排查|复)|把|一下|继续|完成|解决|修复|修好|处理|搞定|优化(?:好|完)?|排查|复查|复测|检查|测试(?=一下|$)|"
            + "看看|查一下|改一下|做一下|重构|[：: ])++");
    private static final Pattern UNSPECIFIC = Pattern.compile(
            "(?i)(?:这|那|其|这个|那个|一|某|上个|之前的)?(?:个|件|条|项)?(?:问题|故障|毛病|报错|事情|事|任务|工作|项目|进展|进度|待办|难题|卡点|bug|部分|东西)?");

    static boolean refersToIssue(String text) {
        return text.length() <= 160 && REFERENCE.matcher(text).find();
    }

    static boolean referenceToTask(String text) {
        return refersToIssue(text) || text.matches(".*(?:提到的|提过的|说过的|说的|遇到的|讨论过的).*");
    }

    static boolean uncertain(String text, boolean completion) {
        return QUESTION_OR_PLAN.matcher(text).find() || (completion && CONDITIONAL.matcher(text).find());
    }

    /** Strip common framing, never make a positive match just from overlapping words. */
    static String name(String clause, Pattern status, boolean pending) {
        var marker = status.matcher(clause);
        if (!marker.find()) return "";
        String left = clean(clause.substring(0,marker.start()).replaceFirst("(?:我们?|终于|刚刚|目前|现在|总算)++$",""));
        String object = clause.substring(marker.end()).strip();
        // After “修好了”, 测试环境 is the subject. Do not strip 测试 as another verb.
        String right = clean(pending ? ACTION.matcher(object).replaceFirst("") : object.replaceFirst("^了",""));
        // Retain both qualifiers instead of closing all work on the same component.
        String topic = left.isEmpty() ? right : right.isEmpty() ? left : left + " " + right;
        if (topic.codePointCount(0,topic.length()) < 2 || topic.length() > 96
                || UNSPECIFIC.matcher(topic).matches() || topic.endsWith("…")) return "";
        return topic;
    }

    private static String clean(String text) {
        return FRAME.matcher(text.strip()).replaceFirst("").strip()
                .replaceFirst("的(?:这个|那个)?问题$","").strip();
    }
}
