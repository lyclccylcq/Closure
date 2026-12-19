package app.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatProjectMaterialsTest {
    @TempDir Path temp;
    Path root;
    ChatProjectMaterials project;

    @BeforeEach void setup() throws Exception {
        root = Files.createDirectories(temp.resolve("工作/小项目"));
        project = new ChatProjectMaterials(root);
    }

    Path write(String file, String text) throws IOException {
        Path target = root.resolve(file);
        Files.createDirectories(target.getParent());
        return Files.writeString(target, text);
    }

    @Test void optionalStructureMustDescribeTheExactOrderedSelectionAndCannotOutliveIt() throws Exception {
        var path = write("pkg/A.java", "package pkg;\npublic class A {}\n// hidden\n");
        var first = project.select(path).range(1, 2);
        var second = project.select(write("B.java", "import pkg.A;\nclass B {}\n"));
        var sources = List.of(first, second);
        var report = project.structure(sources);
        var plain = project.preview(sources, "", "检查");
        var attached = project.preview(List.of(first.range(1, 2), second), "", "检查", report);
        assertEquals(plain.payload() + "\n\n" + report.summary(), attached.payload());
        assertFalse(plain.payload().contains("结构摘要"));
        assertFalse(attached.payload().contains("hidden"));
        assertEquals(attached.payload().getBytes(StandardCharsets.UTF_8).length, attached.size());
        assertThrows(IOException.class, () -> project.preview(List.of(first), "", "检查", report));
        assertThrows(IOException.class, () -> project.preview(List.of(first.range(2, 2), second), "", "检查", report));
        assertThrows(IOException.class, () -> project.preview(List.of(second, first), "", "检查", report));
        assertThrows(IOException.class, () -> project.preview(List.of(project.select(path).range(1, 2), second), "", "检查", report));
        assertThrows(IOException.class, () -> project.structure(List.of(first, first)));
        assertThrows(IOException.class, () -> project.structure(List.of()));
        assertThrows(IOException.class, () -> project.structure(List.of(new ChatProjectMaterials(root).select(path))));
        attached.verify();
        Files.writeString(path, "changed");
        assertThrows(IOException.class, attached::verify);
    }

    @Test void structureCountsAgainstTheSingleCombinedBudget() throws Exception {
        var sources = List.of(project.select(write("small", "x")));
        var report = project.structure(sources);
        String fill = "a".repeat(ChatProjectMaterials.MAX_BYTES - project.preview(sources, "", "a").size() + 1);
        assertEquals(ChatProjectMaterials.MAX_BYTES, project.preview(sources, "", fill).size());
        assertThrows(IOException.class, () -> project.preview(sources, "", fill, report));
    }

    @Test void fileStagedAndWorkingExcerptsKeepDistinctLabelsAndNeverSubstituteEachOther() throws Exception {
        Path path = write("A", "working copy");
        Path repo = root.toRealPath();
        var change = new ChatProjectMaterials.Change(repo, "A", ChatProjectMaterials.Version.STAGED, 'M');
        var unstaged = new ChatProjectMaterials.Change(repo, "A", ChatProjectMaterials.Version.WORKING, 'M');
        var diff = new java.util.concurrent.atomic.AtomicReference<>(
                ChatProjectPatchTest.diff("A", "@@ -15 +15 @@ hidden method\n-old\n+to commit\n"));
        var stage = project.selectPatch(change, entry -> diff.get()).range(2, 2);
        var working = project.selectPatch(unstaged, entry ->
                ChatProjectPatchTest.diff("A", "@@ -15 +15 @@\n-to commit\n+not committed\n"));
        var file = project.select(path);
        assertFalse(working.sameMaterial(stage));
        assertFalse(working.sameMaterial(file));
        assertTrue(working.sameMaterial(working.range(1, 1)));
        assertEquals("工作区差异 · A  ·  − 旧15", working.reference(1));
        assertEquals("已暂存差异 · A  ·  + 新15", stage.reference(2));
        assertThrows(IllegalArgumentException.class, () -> stage.reference(1));
        assertThrows(IOException.class, () -> project.preview(List.of(working, working.range(1, 1)), "", "检查"));
        var mixed = project.preview(List.of(file, stage, working), "示例错误", "看看");
        mixed.verify();
        assertTrue(mixed.payload().contains("材料 3 · 工作区差异 · A"));
        var reviewed = project.preview(List.of(stage), "", "只看已暂存");
        assertEquals("我的问题\n只看已暂存\n\n材料 1 · 已暂存差异 · A · 差异第 2–2 行\n2 │ [+ 新15] to commit", reviewed.payload());
        reviewed.verify();
        diff.set(diff.get().replace("old", "older"));
        assertThrows(IOException.class, reviewed::verify);
        assertFalse(reviewed.payload().contains("older"));
        diff.set(diff.get().replace("older", "old"));
        FileTime timestamp = Files.getLastModifiedTime(path);
        Files.writeString(path, "another copy");
        Files.setLastModifiedTime(path, timestamp);
        assertThrows(IOException.class, reviewed::verify);
    }

    @Test void disallowedDiffPathsNeverInvokeGitAndDeletionTracksMissingParents() throws Exception {
        Path repo = root.toRealPath();
        var version = ChatProjectMaterials.Version.WORKING;
        var target = write("plain", "source");
        Files.createSymbolicLink(root.resolve("link"), target);
        Files.createLink(root.resolve("alias"), target);
        Files.createSymbolicLink(root.resolve("outside"), temp);
        write("inner/.git", "synthetic marker");
        for (String name : List.of("", ".", ".env", "src/../other", "src/./a", "../else", "/outside",
                "items//A", "A\nB", "secrets.json", "link", "plain", "alias", "outside/file", "inner/gone")) {
            var entry = new ChatProjectMaterials.Change(repo, name, version, 'D');
            assertThrows(IOException.class, () -> project.selectPatch(entry, ignored -> fail("read " + name)), name);
        }
        var removed = new ChatProjectMaterials.Change(repo, "gone/removed", version, 'D');
        String deletion = "diff --git a/gone/removed b/gone/removed\ndeleted file mode 100644\nindex "
                + "b".repeat(40) + ".." + "0".repeat(40) + "\n--- a/gone/removed\n+++ /dev/null\n@@ -1 +0,0 @@\n-demo\n";
        var source = project.selectPatch(removed, x -> deletion);
        var review = project.preview(List.of(source), "", "为什么删除？");
        assertTrue(review.payload().contains("− 旧1"));
        review.verify();
        Files.createDirectories(root.resolve("gone"));
        assertThrows(IOException.class, review::verify);
    }

    @Test void exactUtf8BudgetAbsoluteLineNumbersAndRemovalPreserveOnlyTheChosenSlice() throws Exception {
        var left = project.select(write("源代码/A.java", "\uFEFF不发的第一行\r\n语句 🐳\r\n\r\nreturn;\r\n尾部\n"));
        var right = project.select(write("B.java", "另外一个文件\n"));
        write("未选择.java", "不在请求里");
        var selected = left.range(2, 4);
        assertEquals(5, selected.totalLines());
        assertEquals("2 │ 语句 🐳\n3 │ \n4 │ return;", selected.numbered());
        assertEquals("语句 🐳", selected.line(2));
        assertThrows(IllegalArgumentException.class, () -> selected.line(1));
        assertThrows(IOException.class, () -> left.range(0, 2));
        assertThrows(IOException.class, () -> selected.range(4, 3));
        assertThrows(IOException.class, () -> selected.range(1, 6));
        var review = project.preview(List.of(selected, right), root + "/B.java:1\n/Users/test-fixture/other", "为什么？");
        assertEquals("我的问题\n为什么？\n\n附上的报错\n./B.java:1\n~/other"
                + "\n\n材料 1 · 源代码/A.java · 第 2–4 行\n" + selected.numbered()
                + "\n\n材料 2 · B.java · 第 1–1 行\n1 │ 另外一个文件", review.payload());
        assertEquals(review.size(), review.payload().getBytes(StandardCharsets.UTF_8).length);
        assertEquals(selected.numbered().getBytes(StandardCharsets.UTF_8).length, selected.size());
        var smaller = project.preview(List.of(selected), "", "只看这里");
        for (String value : List.of("不发的第一行", "尾部", "另外一个文件", "未选择", root.toString(), "附上的报错"))
            assertFalse(smaller.payload().contains(value));
        assertThrows(UnsupportedOperationException.class, () -> review.sources().clear());
        review.verify();
        assertThrows(IOException.class, () -> project.preview(List.of(), "", "问题"));
        assertThrows(IOException.class, () -> project.preview(List.of(left), "", "   "));
        assertThrows(IOException.class, () -> project.preview(List.of(selected, left), "", "问题"));
        assertThrows(IOException.class, () -> project.preview(Collections.nCopies(7, left), "", "问题"));
    }

    @Test void refusesSiblingNestedRepositoryTraversalAndAnotherSelectionWithTheSameName() throws Exception {
        Path outside = Files.createDirectories(temp.resolve("其他/小项目"));
        Path file = Files.writeString(outside.resolve("source.java"), "别的项目");
        var other = new ChatProjectMaterials(outside).select(file);
        assertThrows(IOException.class, () -> project.preview(List.of(other), "", "问题"));
        assertThrows(IOException.class, () -> project.select(file));
        write("src/A.java", "文本");
        assertThrows(IOException.class, () -> project.select(root.resolve("src/../src/A.java")));
        assertThrows(IOException.class, () -> project.select(Path.of("src/A.java")));
        write("vendor/lib/.git", "gitdir: elsewhere");
        var sub = write("vendor/lib/file.txt", "其他仓库");
        assertThrows(IOException.class, () -> project.select(sub));
        assertThrows(IOException.class, () -> project.select(root.resolve("src")));
        Path hidden = Files.createDirectory(temp.resolve(".private"));
        assertThrows(IOException.class, () -> new ChatProjectMaterials(hidden));
        Path link = Files.createSymbolicLink(temp.resolve("alias"), root);
        assertThrows(IOException.class, () -> new ChatProjectMaterials(link));
    }

    @Test void neverFollowsFileLinksDirectoryLinksOrHardLinks() throws Exception {
        Path other = Files.createDirectories(temp.resolve("other"));
        Path file = Files.writeString(other.resolve("sample.txt"), "外面的材料");
        var link = Files.createSymbolicLink(root.resolve("link"), file);
        var folder = Files.createSymbolicLink(root.resolve("dir"), other);
        var hard = Files.createLink(root.resolve("duplicate.txt"), file);
        for (Path path : List.of(link, folder.resolve("sample.txt"), hard))
            assertThrows(IOException.class, () -> project.select(path));
        assertEquals("外面的材料", Files.readString(file));
        var inside = write("regular.txt", "项目内");
        var alias = Files.createSymbolicLink(root.resolve("alias"), inside);
        assertThrows(IOException.class, () -> project.select(alias));
    }

    @Test void rechecksDirectoryAndFileIdentityContentsAndLinksEvenOutsideTheRange() throws Exception {
        var original = write("abc/sample.txt", "之前\n固定行\n");
        var review = project.preview(List.of(project.select(original).range(2,2)), "", "情况？");
        FileTime old = Files.getLastModifiedTime(original);
        Files.writeString(original, "之后\n固定行\n");
        Files.setLastModifiedTime(original, old);
        assertThrows(IOException.class, review::verify);
        assertFalse(review.payload().contains("之后"));
        var next = project.preview(List.of(project.select(original)), "", "情况？");
        Files.move(original, root.resolve("backup.txt"));
        Files.writeString(original, "之后\n固定行\n");
        Files.setLastModifiedTime(original, old);
        assertThrows(IOException.class, next::verify);
        var snapshot = project.preview(List.of(project.select(original)), "", "情况？");
        Files.createLink(root.resolve("copy"), original);
        assertThrows(IOException.class, snapshot::verify);
        var third = project.preview(List.of(project.select(write("X", "下一条"))), "", "情况？");
        Files.move(root, temp.resolve("moved"));
        Files.createDirectories(root);
        write("X", "下一条");
        assertThrows(IOException.class, third::verify);
        assertThrows(IOException.class, () -> project.select(root.resolve("X")));
    }

    @Test void blocksRiskyNamesCommonCredentialFormatsAndInvisibleControlsAtEveryInput() throws Exception {
        for (String name : List.of(".env", ".github/workflows/ci.yml", ".git/config", "id_ed25519", "key.pem",
                "Service-Account.json", "staging-credentials.yml", "local-ai.properties", "env.local", "私人\u202E.txt")) {
            var path = write(name, "样例");
            assertThrows(IOException.class, () -> project.select(path), name);
        }
        var safe = project.select(write("safe.java", "示例"));
        for (String value : List.of("{\"api_key\": \"fixture-only\"}", "Bearer sample", "password=demo",
                "-----BEGIN RSA PRIVATE KEY-----", "Authorization: sample", "密钥：例子", "ghp_" + "x".repeat(24),
                "abc\u0000def", "方向\u202E倒转", "https://reader:sample@local.invalid", "x-api-key: demo")) {
            var path = write("src/Example.java", value);
            assertThrows(IOException.class, () -> project.select(path));
            assertThrows(IOException.class, () -> project.preview(List.of(safe), value, "检查"));
            assertThrows(IOException.class, () -> project.preview(List.of(safe), "", value));
        }
        var pathSource = project.select(write("aaa.java", "path = \"/Users/fixture/local\""));
        assertThrows(IOException.class, () -> project.preview(List.of(pathSource), "", "检查"));
    }

    @Test void boundedStrictDecodingAndNumberedRequestBudgetRejectPartialTransmission() throws Exception {
        assertThrows(IOException.class, () -> project.select(write("too.txt", "a".repeat(262145))));
        assertThrows(IOException.class, () -> project.select(write("lines.txt", "x\n".repeat(12001))));
        assertThrows(IOException.class, () -> project.select(write("blank.txt", "  ")));
        var invalid = Files.write(root.resolve("legacy"), new byte[] {(byte)0xff,(byte)0xfe});
        assertThrows(IOException.class, () -> project.select(invalid));
        var source = project.select(write("wide.txt", "中".repeat(7000) + "\n短行"));
        assertThrows(IOException.class, () -> project.preview(List.of(source), "", "检查"));
        var valid = source.range(2, 2);
        int rest = ChatProjectMaterials.MAX_BYTES - project.preview(List.of(valid), "", "q").size();
        assertEquals(ChatProjectMaterials.MAX_BYTES, project.preview(List.of(valid), "", "q".repeat(rest + 1)).size());
        assertThrows(IOException.class, () -> project.preview(List.of(valid), "", "q".repeat(rest + 2)));
        assertThrows(IOException.class, () -> project.preview(List.of(valid), "测".repeat(rest), "检查"));
    }
}
