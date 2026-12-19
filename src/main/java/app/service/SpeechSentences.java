package app.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A short first sentence followed by a few larger groups. Only split at clear boundaries. */
final class SpeechSentences {
    // English periods require a word and a following capital. Leave decimal points alone.
    private static final Pattern END = Pattern.compile(
            "[。！？!?]+[”’」』】）\"')]*|(?<=[a-z]{3})\\.(?=\\s+[A-Z])|\\R+");
    private static final int MAX_PARTS = 4;
    private SpeechSentences() { }

    static List<String> plan(String text) {
        int size = text.codePointCount(0, text.length());
        if (size < 48 || size > 2_000) return List.of(text);
        var ends = END.matcher(text);
        var parts = new ArrayList<String>();
        int from = 0;
        while (parts.size() < MAX_PARTS - 1 && ends.find()) {
            int to = ends.end();
            int length = text.codePointCount(from, to);
            if (length < (parts.isEmpty() ? 12 : 32)) continue;
            if (length > 120 || text.codePointCount(to, text.length()) < 8) break;
            String part = text.substring(from, to);
            if (!part.codePoints().anyMatch(Character::isLetterOrDigit)) continue;
            if (text.substring(to).codePoints().noneMatch(Character::isLetterOrDigit)) break;
            parts.add(part);
            from = to;
        }
        parts.add(text.substring(from));
        return List.copyOf(parts);
    }
}
