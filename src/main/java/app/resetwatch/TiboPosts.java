package app.resetwatch;

import app.util.JsonReader;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import static app.resetwatch.ResetFeed.*;

/** Only the original post determines the topic. Translations are optional display text. */
final class TiboPosts {
    private TiboPosts() { }

    private static Pattern words(String pattern) { return Pattern.compile(pattern, Pattern.CASE_INSENSITIVE); }
    private static final Pattern MODEL = words("\\b(?:gpt[- ]?\\d{1,2}(?:\\.\\d{1,2})?[a-z]?|o\\d{1,2}|codex[- ](?:mini|spark|\\d+))"
            + "(?:[- ](?:astra|codex|spark|pro|mini|nano|max)){0,2}\\b");
    private static final Pattern MODEL_TOPIC = words("\\b(?:new|latest|flagship|open[- ]weight) models?\\b|新模型|新一代模型");
    private static final Pattern LAUNCH = words("\\b(?:introducing|meet|launch(?:ing|ed)?|releas(?:e[ds]?|ing)|roll(?:ing|ed)? out|"
            + "ship(?:ping|ped)?|now (?:live|available|in|on)|is (?:out|live|here|available)|available (?:now|today|in|to))\\b|发布|推出|上线|正式开放|现已可用");
    private static final Pattern TECH = words("\\b(?:codex|chatgpt|api|cli|sdk|mcp|agents?|tools?|connectors?|plugins?|skills?|"
            + "contexts?|context window|tokens?|reasoning|inference|latency|throughput|speed|performance|caching|memory|"
            + "voice|video|audio|vision|multimodal|computer use|web search|subagents?|parallelism|sandbox|"
            + "desktop app|mobile app|persistent mode|auto[- ]review|code review|worktrees?|automations?)\\b|"
            + "上下文|推理|延迟|性能|速度|缓存|记忆|语音|音频|视频|多模态|智能体|代理|插件|工具调用|沙箱|持久模式|桌面端");
    private static final Pattern CHANGE = words("\\b(?:new (?:feature|mode|version|support)|now (?:supports?|can|includes?|works?|lets?|uses?|has|with)|"
            + "support for|add(?:ing|ed|s)|enabl(?:ed|ing)|upgrad(?:ed|ing)|updat(?:ed|ing|es?)|improv(?:ed|ing|ements?)|"
            + "fix(?:ed|es)|reduc(?:ed|ing)|increas(?:ed|ing)|faster|lower latency|expanded|doubled|deprecat(?:ed|ing)|"
            + "remov(?:ed|ing)|native (?:audio|video|image)|integrated|simplified|is live|is now)\\b|"
            + "新增|现已|支持了|开始支持|原生支持|原生的?|优化|升级|更新|集成|提升|改进|修复|降低|增加|扩展|弃用|下线|提速");
    private static final Pattern LIMITS = words("\\b(?:usage|rate limits?|weekly limits?|[0-9]+h limits?|quotas?|token limits?)\\b|用量|使用量|额度|限额|限制");
    private static final Pattern ADJUSTED = words("\\b(?:doubl(?:e|ed|ing)|tripl(?:e|ed|ing)|rais(?:ed|ing)|increas(?:ed|ing)|reduc(?:ed|ing)|"
            + "higher|lower|unlimited|boost(?:ed|ing)?|no (?:more |\\d+h )?limit|\\d+(?:\\.\\d+)?x)\\b|\\d+(?:\\.\\d+)?\\s*倍|翻倍|下调|提高|上调|取消限制");
    private static final Pattern SCOPE = words("\\b(?:paid|pro|plus|business|enterprise|free|weekly|daily|[0-9]+h|all|more)\\b|付费|每周|所有|限额");
    private static final Pattern UNCERTAIN = words("[?？]|\\b(?:rumou?rs?|maybe|perhaps|might|could|would|hopefully|wish|if|when|not|never|"
            + "isn't|aren't|won't|didn't|haven't|hasn't|don't|please|waiting for|looking forward to)\\b|可能|希望|听说|传闻|如果|(?:尚|并|还)?未(?:发布|上线|支持)|不会|没有发布");
    private static final Pattern RESET = words("\\bresets?\\b|重置");
    private static final Pattern PRODUCT_CHANGE = words("new (?:feature|mode|tool|api)\\b|新增功能|新功能|新模式");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?。！？])\\s+|(?<=[。！？])|\\n+");
    private static final Pattern LINKS = words("(?:https?://|www\\.)\\S+");
    private static final Pattern HANDLES = words("(?<!\\w)@[a-z0-9_]+\\s*");

    static String append(Map<String, Notice> notices, Object tweets, Instant now) {
        if (!(tweets instanceof List<?> rows) || rows.size() > 1000) return "暂时只能检查额度活动。";
        Set<String> ids = new HashSet<>();
        for (Notice event : notices.values()) if (event.kind() != Kind.PREVIEW) ids.add(event.postId());
        for (Object row : rows) {
            try {
                var tweet = JsonReader.object(row);
                String id = JsonReader.string(tweet.get("id"));
                URI url = URI.create(JsonReader.string(tweet.get("url")));
                if (!validPost(url) || !url.getRawPath().equals("/thsottiaux/status/" + id) || ids.contains(id)) continue;
                Instant at = Instant.parse(JsonReader.string(tweet.get("at")));
                if (at.isAfter(now) || at.isBefore(now.minus(TiboDigest.WINDOW))) continue;
                String text = clean(JsonReader.string(tweet.get("text")));
                if (text.isEmpty() || text.startsWith("RT ")) continue;
                Kind kind = classify(text);
                if (kind == null) continue;
                String translated = tweet.get("localized_text") instanceof String s ? clean(s) : "";
                String summary = excerpt(translated.isEmpty() ? text : translated, kind);
                if (summary.isEmpty()) continue;
                var notice = new Notice(id, kind, at, summary, url);
                notices.put(notice.key(), notice);
                ids.add(id);
            } catch (RuntimeException ignored) { /* Keep independent, valid announcements. */ }
        }
        return "";
    }

    private static String clean(String text) {
        if (text.length() > 16000) return "";
        String safe = text.replaceAll("[\\p{Cc}\\p{Cf}&&[^\\n]]", " ");
        return HANDLES.matcher(LINKS.matcher(safe).replaceAll(" ")).replaceAll("").replaceAll("[\\h]+", " ").strip();
    }

    private static Kind classify(String text) {
        Kind best = null;
        for (String sentence : SENTENCE.split(text)) {
            if (UNCERTAIN.matcher(sentence).find()) continue;
            boolean model = MODEL.matcher(sentence).find() || MODEL_TOPIC.matcher(sentence).find();
            boolean launch = LAUNCH.matcher(sentence).find();
            if (model && launch && !PRODUCT_CHANGE.matcher(sentence).find()) return Kind.MODEL;
            if (RESET.matcher(sentence).find()) continue;
            if (LIMITS.matcher(sentence).find() && ADJUSTED.matcher(sentence).find()
                    && (model || SCOPE.matcher(sentence).find() || CHANGE.matcher(sentence).find())) {
                if (best == null) best = Kind.USAGE;
            } else if ((model || TECH.matcher(sentence).find()) && (CHANGE.matcher(sentence).find() || launch)) {
                best = Kind.TECH;
            }
        }
        return best;
    }

    private static String excerpt(String text, Kind kind) {
        List<String> facts = new ArrayList<>();
        for (String part : SENTENCE.split(text)) {
            String sentence = part.strip();
            if (sentence.isEmpty() || RESET.matcher(sentence).find() || sentence.endsWith("?") || sentence.endsWith("？")) continue;
            boolean relevant = switch (kind) {
                case USAGE -> LIMITS.matcher(sentence).find() || ADJUSTED.matcher(sentence).find();
                case TECH -> TECH.matcher(sentence).find() || CHANGE.matcher(sentence).find();
                case MODEL -> MODEL.matcher(sentence).find() || MODEL_TOPIC.matcher(sentence).find()
                        || LAUNCH.matcher(sentence).find() || TECH.matcher(sentence).find();
                default -> false;
            };
            if (relevant) facts.add(sentence);
            if (facts.size() == 2) break;
        }
        String result = String.join(" ", facts);
        if (result.isEmpty() && !RESET.matcher(text).find()) result = text.replace('\n', ' ');
        String name = modelName(text);
        if (kind == Kind.TECH && !name.isEmpty() && !result.isEmpty() && !result.contains(name))
            result = name + " · " + result;
        return result.codePointCount(0, result.length()) <= 150 ? result
                : result.substring(0, result.offsetByCodePoints(0, 149)).stripTrailing() + "…";
    }

    private record Feature(Pattern pattern, String name) {
        Feature(String pattern, String name) { this(words(pattern), name); }
    }
    private static final List<Feature> FEATURES = List.of(
        new Feature("context window|上下文", "上下文窗口"),
        new Feature("tool call|工具调用", "工具调用"),
        new Feature("audio|video|multimodal|音频|视频|多模态", "多模态"),
        new Feature("reasoning|推理", "推理能力"),
        new Feature("speed|latency|faster|performance|性能|速度|提速|延迟", "性能"),
        new Feature("memory|记忆", "记忆功能"),
        new Feature("持久模式|persistent mode", "持久模式"),
        new Feature("\\bcli\\b|命令行", "命令行"),
        new Feature("\\bapi\\b", "API"));

    static String technicalTopic(String summary) {
        for (var feature : FEATURES)
            if (feature.pattern.matcher(summary).find()) return feature.name;
        return "";
    }

    /** Only allowlisted model name fragments can pass from a post to voice. */
    static String modelName(String summary) {
        var match = MODEL.matcher(summary);
        return match.find() ? match.group() : "";
    }
}
