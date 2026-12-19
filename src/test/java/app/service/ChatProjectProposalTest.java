package app.service;

import app.service.ChatProjectMaterials.Review;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatProjectProposalTest {
    private static final String EDIT = """
            {"first":2,"before":["  return a;"],"after":["  if (a == null) return 0;","  return a;"],"why":"先判断空值。"}
            """.strip();
    private static final String NEXT = """
            {"first":3,"before":["  // obsolete"],"after":[],"why":"删除旧注释。"}
            """.strip();
    private static final String FILE = """
            {"source":1,"edits":[%s],"tests":[{"step":"传入空值","expect":"得到零"}]}
            """.formatted(EDIT).strip();
    private static final String PROPOSAL = """
            {"summary":"处理空值","files":[%s]}
            """.formatted(FILE).strip();

    @TempDir Path root;
    Path first;
    ChatProjectMaterials materials;
    Review review;

    @BeforeEach void prepare() throws Exception {
        first = Files.writeString(root.resolve("A.java"), "preamble\n  return a;\n  // obsolete\nprivate note");
        var second = Files.writeString(root.resolve("B.java"), "call(1);\n");
        materials = new ChatProjectMaterials(root);
        review = materials.previewProposal(List.of(materials.select(first).range(2, 3), materials.select(second)),
                "报错信息", "想改成空值时返回零，同时调整调用。", null);
    }

    @Test void sortsFilesAndRealLineRangesAndKeepsComparisonsImmutableAndLocal() throws Exception {
        var other = """
                {"source":2,"edits":[{"first":1,"before":["call(1);"],"after":["call(null);"],"why":"覆盖空值。"}],
                 "tests":[{"step":"运行调用用例","expect":"没有异常"}]}
                """;
        String result = PROPOSAL.replace(FILE, other + "," + FILE.replace(EDIT, NEXT + "," + EDIT));
        var proposal = ChatProjectProposal.parse(review, result);
        assertSame(review, proposal.review());
        assertEquals("处理空值", proposal.summary());
        assertEquals(List.of("A.java", "B.java"), proposal.files().stream()
                .map(ChatProjectProposal.FileChange::name).toList());
        var file = proposal.files().getFirst();
        assertEquals(2, file.edits().getFirst().first());
        assertEquals(3, file.edits().getLast().last());
        assertEquals(List.of("  return a;"), file.edits().getFirst().before());
        assertEquals(2, file.edits().getFirst().after().size());
        assertTrue(file.edits().getLast().after().isEmpty());
        assertEquals("得到零", file.tests().getFirst().expect());
        assertEquals("没有异常", proposal.files().getLast().tests().getFirst().expect());
        assertThrows(UnsupportedOperationException.class, () -> file.edits().clear());
        assertThrows(UnsupportedOperationException.class, () -> file.edits().getFirst().after().clear());
        assertThrows(UnsupportedOperationException.class, () -> proposal.files().clear());
        assertFalse(review.payload().contains("private note"));
        assertEquals("preamble\n  return a;\n  // obsolete\nprivate note", Files.readString(first));
    }

    @Test void insufficientEvidenceDoesNotNeedInventedEdits() throws Exception {
        var empty = ChatProjectProposal.parse(review, "{\"summary\":\"请补充函数声明。\",\"files\":[]}");
        assertTrue(empty.files().isEmpty());
        assertEquals("请补充函数声明。", empty.summary());
        var ordinary = materials.preview(review.sources(), "", "只分析");
        assertThrows(IllegalArgumentException.class, () -> ChatProjectProposal.parse(ordinary, PROPOSAL));
    }

    private void reject(String body) {
        assertNotEquals(PROPOSAL, body);
        var problem = assertThrows(Exception.class, () -> ChatProjectProposal.parse(review, body));
        assertTrue(problem instanceof IllegalArgumentException || problem instanceof IOException
                || problem instanceof ArithmeticException, problem.toString());
    }

    @Test void rejectsPathsCommandsDuplicatesMissingChecksInvalidRowsAndPartialResponses() {
        for (var body : List.of(PROPOSAL + "注", PROPOSAL.substring(0, PROPOSAL.length() - 1),
                PROPOSAL.replace("\"summary\"", "\"command\":\"build\",\"summary\""),
                PROPOSAL.replace("\"source\":1", "\"path\":\"other.txt\",\"source\":1"),
                PROPOSAL.replace("\"source\":1", "\"source\":1,\"source\":1"),
                PROPOSAL.replace("\"first\":2", "\"first\":1"),
                PROPOSAL.replace("\"first\":2", "\"first\":2.5"),
                PROPOSAL.replace("\"source\":1", "\"source\":\"1\""),
                PROPOSAL.replace("\"source\":1", "\"source\":3"),
                PROPOSAL.replace("\"source\":1", "\"source\":2147483648"),
                PROPOSAL.replace(FILE, FILE + "," + FILE),
                PROPOSAL.replace(EDIT, EDIT + "," + EDIT),
                PROPOSAL.replace("  return a;", " return a;"),
                PROPOSAL.replace("\"  return a;\"", "\"  return a;\",\"  // obsolete\",\"private note\""),
                PROPOSAL.replace("  if (a == null) return 0;\",\"", ""),
                PROPOSAL.replace("处理空值", " "),
                PROPOSAL.replace("得到零", " "),
                PROPOSAL.replace("{\"step\":\"传入空值\",\"expect\":\"得到零\"}", ""),
                PROPOSAL.replace("\"expect\":", "\"command\":"),
                PROPOSAL.replace(EDIT, ""))) reject(body);
    }

    @Test void rejectsChangedMeaningHiddenByOverlapsOrEmptyOutput() {
        var firstBoth = EDIT.replace("\"before\":[\"  return a;\"]",
                "\"before\":[\"  return a;\",\"  // obsolete\"]");
        reject(PROPOSAL.replace(EDIT, NEXT + "," + firstBoth));
        var moveLine = EDIT.replace("\"  if (a == null) return 0;\",\"  return a;\"",
                "\"  return a;\",\"  // obsolete\"");
        reject(PROPOSAL.replace(EDIT, moveLine + "," + NEXT));
        reject(PROPOSAL.replace("\"source\":1", "\"source\":2")
                .replace(EDIT, "{\"first\":1,\"before\":[\"call(1);\"],\"after\":[],\"why\":\"全部清空\"}"));
    }

    @Test void rejectsHiddenCharactersSensitiveReplacementsAndOutOfBudgetLines() throws Exception {
        for (String suspect : List.of("a\\nb", "ab\\r", "text\\u0000", "\\uD800", "x\\u202e",
                "password=demo", "cookie: example", "x".repeat(2049), "\",\"".repeat(42))) {
            reject(PROPOSAL.replace("  if (a == null) return 0;", suspect));
        }
        reject(PROPOSAL.replace("得到零", "key\\nextra"));
        reject(PROPOSAL.replace("先判断空值。", "api_key=demo"));
        reject(PROPOSAL.replace("  if (a == null) return 0;", "secret =\",\"demo"));
        // A new key on the last selected line must not join a value outside the approved range.
        reject(PROPOSAL.replace(EDIT, NEXT.replace("\"after\":[]", "\"after\":[\"password=\"]")));
        assertTrue(Files.readString(first).endsWith("private note"));
    }

    @Test void gitDifferencesCanInformButNeverReceiveAnEdit() throws Exception {
        var change = new ChatProjectMaterials.Change(root.toRealPath(), "A.java",
                ChatProjectMaterials.Version.STAGED, 'M');
        var patch = materials.selectPatch(change, unused ->
                ChatProjectPatchTest.diff("A.java", "@@ -1 +1 @@\n-older\n+newer\n"));
        assertThrows(IOException.class,
                () -> materials.previewProposal(List.of(patch), "", "检查本轮改动", null));
        var both = materials.previewProposal(List.of(patch, review.sources().getFirst()), "", "核对", null);
        assertThrows(IllegalArgumentException.class, () -> ChatProjectProposal.parse(both, PROPOSAL));
        var valid = ChatProjectProposal.parse(both, PROPOSAL.replace("\"source\":1", "\"source\":2"));
        assertEquals(2, valid.files().getFirst().source());
    }
}
