package app.service;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatProjectPatchTest {
    static String diff(String name, String hunk) {
        return "diff --git a/" + name + " b/" + name + "\nindex " + "a".repeat(40) + ".." + "b".repeat(40)
                + " 100644\n--- a/" + name + "\n+++ b/" + name + "\n" + hunk;
    }

    private static List<ChatProjectPatch.Line> parse(String patch) throws IOException {
        return ChatProjectPatch.parse("A", 'M', patch);
    }

    @Test void mapsGapsInsertionsAndFinalUnterminatedRemovalsWithoutSendingContextHeaders() throws Exception {
        var rows = parse(diff("A", "@@ -1,2 +1,3 @@ private header\n first\r\n+second\r\n shared\n"
                + "@@ -10,2 +11 @@\n same\n-last\n\\ No newline at end of file\n"));
        assertEquals(List.of("[旧1 → 新1] first", "[+ 新2] second", "[旧2 → 新3] shared",
                        "[旧10 → 新11] same", "[− 旧11] last  ⟨末尾无换行⟩"),
                rows.stream().map(ChatProjectPatch.Line::display).toList());
        assertThrows(UnsupportedOperationException.class, rows::clear);
        var zero = parse(diff("A","@@ -3,0 +4 @@\n+hello\n@@ -7 +7,0 @@\n-bye\n"));
        assertEquals("+ 新4", zero.getFirst().position());
        assertEquals("− 旧7", zero.getLast().position());
    }

    @Test void refusesMissingOverlappingUnexpectedOrExcessiveRecords() {
        String patch = diff("A", "@@ -1 +1 @@\n-old\n+new\n");
        for (String bad : List.of("", "warning\n" + patch, patch + patch, patch.stripTrailing(),
                patch.replace("b/A", "b/extra"), patch.replace("--- a/A", "--- a/B"),
                patch.replace("100644", "120000"), patch.replace("100644", "160000"),
                patch.replace("a".repeat(40), "0".repeat(40)), patch.replace("@@ -1", "@@ -2147483648"),
                patch.replace("@@ -1", "@@ -1,3"), patch.replace("+new", "?new"), patch.replace("-old\n", ""),
                diff("A", "@@ -1 +1 @@\n same\n"), diff("A", "@@ -1 +1 @@\n+a\n-b\nextra\n"),
                diff("A", "Binary files a/A and b/A differ\n"), patch + "@@ -1 +1 @@\n-a\n+b\n",
                patch + "@@ -2 +5 @@\n-a\n+b\n", patch + "\\ No newline at end of file\n@@ -2 +2 @@\n-a\n+b\n",
                patch.replace("-old", "-earlier\rhidden"), patch.replace("new", "x".repeat(262144)),
                diff("A", "@@ -0,0 +1,12001 @@\n" + "+a\n".repeat(12001)))) {
            assertThrows(IOException.class, () -> parse(bad));
        }
        assertThrows(IOException.class, () -> ChatProjectPatch.parse("A", 'A', patch));
        assertThrows(IOException.class, () -> ChatProjectPatch.parse("A", 'R', patch));
    }

    @Test void scansBothSidesForControlsAndSensitiveTextEvenBeforeAnExcerptIsPicked() {
        for (String bad : List.of("@@ -1 +1 @@\n-password=demo\n+fixed\n",
                "@@ -1 +1 @@\n-old\n+cookie: sample\n", "@@ -1,2 +1 @@\n secret =\n-sample\n",
                "@@ -1 +1 @@\n-old\n+abcd\u0000ef\n", "@@ -1 +1 @@\n-old\n+\u202efoo\n")) {
            assertThrows(IOException.class, () -> parse(diff("A", bad)));
        }
    }
}
