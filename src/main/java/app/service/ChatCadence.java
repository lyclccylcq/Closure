package app.service;

import app.ai.AiChatMessage;
import app.ai.AiChatRole;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/** Use only the assistant turns already selected for this request. No excerpts enter the hint. */
final class ChatCadence {
    static final String HINT = "\n前两次接话相似。这轮从具体内容说起，正文和朗读都省去重复的称呼、开场或收尾。"
            + "用户指定的称呼、格式和复述要求仍然优先。";
    private static final int COST = HINT.getBytes(StandardCharsets.UTF_8).length;
    private static final Pattern START = Pattern.compile(
            "\\A([\\p{IsHan}]{1,9}|[A-Za-z]{2,12})[，,。！？!?～~]");
    // A newline is itself a delimiter. Do not rescan later blank lines from every earlier one.
    private static final Pattern END = Pattern.compile(
            "[，,。！？!?\\n]\\h{0,6}([\\p{IsHan}]{3,10})[。！？!?～~]?\\z");

    private ChatCadence() { }

    static void guide(List<AiChatMessage> selected, int remainingBytes) {
        if (remainingBytes < COST || selected.isEmpty() || selected.getFirst().getRole() != AiChatRole.SYSTEM) return;
        String latest = null;
        for (int i = selected.size() - 1; i > 0; i--) {
            var message = selected.get(i);
            if (message.getRole() != AiChatRole.ASSISTANT) continue;
            String text = message.getContent().strip();
            if (text.contains("~~~") || text.contains("```")) return;
            if (latest == null) {
                latest = text;
                continue;
            }
            if (same(START, text, latest) || same(END, text, latest)) {
                selected.set(0, AiChatMessage.system(selected.getFirst().getContent() + HINT));
            }
            return;
        }
    }

    private static boolean same(Pattern part, String first, String second) {
        var a = part.matcher(first);
        var b = part.matcher(second);
        return a.find() && b.find() && a.group(1).equalsIgnoreCase(b.group(1));
    }
}
