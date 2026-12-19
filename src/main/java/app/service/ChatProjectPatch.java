package app.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static app.service.ChatProjectPolicy.*;

/** Strictly one ordinary text diff. Headers, function names and object IDs never enter the prompt. */
final class ChatProjectPatch {
    private static final String MODE = "100(?:644|755)";
    private static final String OBJECT = "([0-9a-f]{40}|[0-9a-f]{64})";
    private static final Pattern INDEX = Pattern.compile("index " + OBJECT + "\\.\\." + OBJECT + "(?: (" + MODE + "))?");
    private static final Pattern HUNK = Pattern.compile("@@ -(\\d{1,8})(?:,(\\d{1,8}))? \\+(\\d{1,8})(?:,(\\d{1,8}))? @@(?: .*)?");
    private static final String NO_NEWLINE = "\\ No newline at end of file";
    private static final int MAX_ROWS = 12_000;

    record Line(int oldLine, int newLine, String body, boolean noNewline) {
        String position() {
            if (oldLine == 0) return "+ 新" + newLine;
            if (newLine == 0) return "− 旧" + oldLine;
            return "旧" + oldLine + " → 新" + newLine;
        }

        String display() {
            return "[" + position() + "] " + body + (noNewline ? "  ⟨末尾无换行⟩" : "");
        }
    }

    private ChatProjectPatch() { }

    static List<Line> parse(String path, char kind, String diff) throws IOException {
        if (diff.isEmpty() || !diff.endsWith("\n") || bytes(diff) > 256 * 1024) throw unsupported();
        String[] rows = diff.replace("\r\n", "\n").split("\n", -1);
        int last = rows.length - 1;
        if (last < 6 || !rows[0].equals("diff --git a/" + path + " b/" + path)) throw unsupported();
        int i = 1;
        boolean added = kind == 'A', deleted = kind == 'D';
        if (added || deleted) {
            if (!rows[i++].matches((added ? "new" : "deleted") + " file mode " + MODE)) throw unsupported();
        } else if (kind != 'M') throw unsupported();
        var index = INDEX.matcher(rows[i++]);
        if (!index.matches() || index.group(1).length() != index.group(2).length()
                || index.group(1).matches("0+") != added || index.group(2).matches("0+") != deleted
                || (index.group(3) == null) != (added || deleted)) throw unsupported();
        String tab = path.contains(" ") ? "\t" : "";
        if (!rows[i++].equals("--- " + (added ? "/dev/null" : "a/" + path + tab))
                || !rows[i++].equals("+++ " + (deleted ? "/dev/null" : "b/" + path + tab))) throw unsupported();

        List<Line> lines = new ArrayList<>();
        int oldEnd = 0, newEnd = 0;
        boolean oldEof = false, newEof = false;
        while (i < last) {
            var hunk = HUNK.matcher(rows[i++]);
            if (!hunk.matches()) throw unsupported();
            int oldStart = Integer.parseInt(hunk.group(1)), newStart = Integer.parseInt(hunk.group(3));
            int left = hunk.group(2) == null ? 1 : Integer.parseInt(hunk.group(2));
            int right = hunk.group(4) == null ? 1 : Integer.parseInt(hunk.group(4));
            // For an empty side Git gives the line just before the range.
            int oldBefore = oldStart - (left == 0 ? 0 : 1), newBefore = newStart - (right == 0 ? 0 : 1);
            if (oldBefore < oldEnd || newBefore < newEnd || oldBefore - oldEnd != newBefore - newEnd
                    || added && (left != 0 || oldBefore != 0) || deleted && (right != 0 || newBefore != 0))
                throw unsupported();
            oldEnd = oldBefore;
            newEnd = newBefore;
            boolean changed = false;
            while (left > 0 || right > 0) {
                if (i >= last || rows[i].isEmpty() || lines.size() == MAX_ROWS) throw unsupported();
                String row = rows[i++];
                char sign = row.charAt(0);
                if (sign != '+' && sign != '-' && sign != ' ') throw unsupported();
                int oldLine = 0, newLine = 0;
                if (sign != '+') {
                    if (oldEof || --left < 0) throw unsupported();
                    oldLine = ++oldEnd;
                }
                if (sign != '-') {
                    if (newEof || --right < 0) throw unsupported();
                    newLine = ++newEnd;
                }
                boolean noNewline = i < last && rows[i].equals(NO_NEWLINE);
                if (noNewline) {
                    i++;
                    oldEof |= oldLine != 0;
                    newEof |= newLine != 0;
                }
                if (row.indexOf('\r') >= 0) throw unsupported();
                changed |= sign != ' ';
                lines.add(new Line(oldLine, newLine, row.substring(1), noNewline));
            }
            if (!changed) throw unsupported();
        }
        if (lines.isEmpty()) throw unsupported();
        // Check the original body without the added line labels, including multiline credentials.
        text(String.join("\n", lines.stream().filter(row -> row.oldLine() > 0).map(Line::body).toList()));
        text(String.join("\n", lines.stream().filter(row -> row.newLine() > 0).map(Line::body).toList()));
        return List.copyOf(lines);
    }

    private static IOException unsupported() {
        return new IOException("无法核对完整的单文件文本差异。请刷新，或单独选择普通文本文件。");
    }
}
