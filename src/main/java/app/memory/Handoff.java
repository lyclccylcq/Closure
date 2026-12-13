package app.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A local bookmark. The source and scope come from the conversation, never from editable notes. */
public record Handoff(String source, String session, String title, String question, String answer,
                      Notes notes, long updated) {
    public boolean saved() { return updated > 0; }

    public record Board(String project, Handoff latest, List<Handoff> history,
                        List<ConversationStore.Memory> memories) { }

    public record Notes(String progress, String pending, String next) {
        private static final Pattern FIELD = Pattern.compile(
                "^(本次进展|进展|已完成|待办|尚未处理|下一步|下次建议)\\s*[:：]\\s*(.+)$");
        public static final int LIMIT = 1000;

        public Notes {
            progress = checked(progress);
            pending = checked(pending);
            next = checked(next);
        }

        private static String checked(String field) {
            String text = field.strip();
            if (text.codePointCount(0, text.length()) > LIMIT)
                throw new IllegalArgumentException("交接记录每栏最多 " + LIMIT + " 字。");
            if (MemoryRules.secret(text))
                throw new IllegalArgumentException("内容可能包含凭据，请移除后再保存。");
            return text;
        }

        /** Only explicitly labelled lines in the user's message can prefill editable fields. */
        static Notes draft(String input) {
            List<String> progress = new ArrayList<>(), pending = new ArrayList<>(), next = new ArrayList<>();
            for (String line : input.lines().toList()) {
                var match = FIELD.matcher(line.strip());
                if (!match.matches()) continue;
                switch (match.group(1)) {
                    case "本次进展", "进展", "已完成" -> progress.add(match.group(2));
                    case "待办", "尚未处理" -> pending.add(match.group(2));
                    case "下一步", "下次建议" -> next.add(match.group(2));
                }
            }
            return new Notes(excerpt(progress), excerpt(pending), excerpt(next));
        }

        private static String excerpt(List<String> lines) {
            String text = String.join("\n", lines);
            if (MemoryRules.secret(text)) return "";
            return text.codePointCount(0, text.length()) <= LIMIT
                    ? text : ConversationStore.shortText(text, LIMIT - 1);
        }
    }
}
