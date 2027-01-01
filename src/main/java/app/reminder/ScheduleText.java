package app.reminder;

import java.util.ArrayList;
import java.util.List;

/** Shared by tabular imports and the existing event reminder file format. */
final class ScheduleText {
    private static final String STANDARD = "\t,;|";
    private static final String DELIMITERS = STANDARD + "，；";

    private ScheduleText() {}

    static String stripByteOrderMark(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }

        return text;
    }

    static List<String> split(String line) {
        char delimiter = delimiterFor(line);

        List<String> columns = new ArrayList<>();
        StringBuilder currentColumn = new StringBuilder();
        boolean inQuote = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (character == '"') {
                if (inQuote && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    currentColumn.append('"');
                    index++;
                } else {
                    inQuote = !inQuote;
                }
                continue;
            }

            if (character == delimiter && !inQuote) {
                columns.add(currentColumn.toString().trim());
                currentColumn.setLength(0);
                continue;
            }

            currentColumn.append(character);
        }

        columns.add(currentColumn.toString().trim());
        return columns;
    }

    private static char delimiterFor(String line) {
        int[] counts = new int[DELIMITERS.length()];
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                // A doubled quote toggles twice. Neither character can count as a separator.
                quoted = !quoted;
            } else if (!quoted) {
                int index = DELIMITERS.indexOf(ch);
                if (index >= 0) counts[index]++;
            }
        }

        // Standard separators win even when full-width punctuation occurs more often.
        // Keep the first candidate on ties, as in the legacy import format.
        int best = 0;
        for (int i = 1; i < counts.length; i++) {
            if (i == STANDARD.length() && counts[best] > 0) break;
            if (counts[i] > counts[best]) best = i;
        }
        return DELIMITERS.charAt(best);
    }
}
