package app.ui.chat;

import app.service.ChatProjectMaterials;
import app.service.ChatProjectMaterials.Version;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProjectChangesTest {
    @TempDir Path temporary;
    Path project;
    final ProjectChanges service = new ProjectChanges();
    @BeforeEach void init() throws Exception {
        project = Files.createDirectory(temporary.resolve("示例 repo"));
        git("init", "-q"); git("config", "user.name", "Fixture"); git("config", "user.email", "fixture@example.invalid"); git("config", "commit.gpgSign", "false");
    }
    @AfterEach void close() { service.close(); }

    @Test void showsStagedWorkingRenameDeletionBinaryAndLiteralPathsWithoutWritingIndex() throws Exception {
        write("tracked.txt", "old\n"); write("delete.txt", "gone\n"); write("rename.txt", "keep\n");
        String literal = "literal [博士]\t$.txt"; write(literal, "before\n");
        Files.write(project.resolve("binary.bin"), new byte[]{0,1,2}); git("add", "."); git("commit", "-qm", "initial");
        write("tracked.txt", "stage\n"); git("add", "tracked.txt"); write("tracked.txt", "work\n");
        Files.delete(project.resolve("delete.txt")); git("mv", "rename.txt", "renamed.txt");
        Files.write(project.resolve("binary.bin"), new byte[]{0,3,4}); write(literal, "new\n"); write("fresh.txt", "fresh\n");
        byte[] index = Files.readAllBytes(project.resolve(".git/index"));
        var snapshot = service.read(project);
        assertEquals(6, snapshot.changes().size());
        var both = file(snapshot, "tracked.txt"); assertTrue(both.staged()); assertTrue(both.unstaged()); assertEquals(2,both.count().added()); assertEquals(2,both.count().removed());
        String patch = service.preview(snapshot,both); assertTrue(patch.contains("已暂存的改动")); assertTrue(patch.contains("+stage")); assertTrue(patch.contains("+work"));
        assertTrue(service.preview(snapshot,file(snapshot,"delete.txt")).contains("-gone"));
        var renamed=file(snapshot,"renamed.txt"); assertEquals("rename.txt",renamed.previousPath()); assertTrue(service.preview(snapshot,renamed).contains("rename from rename.txt"));
        assertTrue(service.preview(snapshot,file(snapshot,literal)).contains("+new"));
        assertTrue(file(snapshot,"binary.bin").count().binary()); assertFalse(file(snapshot,"binary.bin").knownLines());
        assertTrue(file(snapshot,"fresh.txt").untracked()); assertFalse(file(snapshot,"fresh.txt").knownLines()); assertTrue(service.preview(snapshot,file(snapshot,"fresh.txt")).contains("+fresh"));
        assertEquals(2,snapshot.unknown()); assertArrayEquals(index,Files.readAllBytes(project.resolve(".git/index")));
        assertEquals("work\n",Files.readString(project.resolve("tracked.txt")));
    }
    @Test void onlyLiteralEntriesUnderExplicitDirectoryAndVersionReachTheConfirmedReview() throws Exception {
        var sub = Files.createDirectories(project.resolve("app"));
        var sibling = Files.createDirectories(project.resolve("app-other"));
        String name = "-输入 [test].java";
        Files.writeString(sub.resolve(name), "one\nbefore\n");
        Files.writeString(sibling.resolve(name), "sibling\n");
        write("app/rename.txt", "rename me\n");
        write("app/.env", "hidden\n");
        write("app/credentials.json", "sensitive\n");
        Files.write(project.resolve("app/binary"), new byte[]{0, 1});
        git("add", "."); git("commit", "-qm", "initial");
        write("app/" + name, "one\nindex version\n");
        git("add", "--", "app/" + name);
        write("app/" + name, "one\nworking version\n");
        write("app-other/" + name, "outside\n");
        write("app/new.java", "untracked\n");
        write("app/.env", "changed hidden\n");
        write("app/credentials.json", "changed sensitive\n");
        Files.write(project.resolve("app/binary"), new byte[]{0, 2});
        git("mv", "app/rename.txt", "app/moved.txt");
        byte[] index = Files.readAllBytes(project.resolve(".git/index"));
        var materials = new ChatProjectMaterials(sub);
        var snapshot = service.read(sub);
        var choices = ProjectChanges.candidates(snapshot, materials);
        assertEquals(List.of(Version.STAGED, Version.WORKING), choices.stream().map(c -> c.change().version()).toList());
        assertEquals(List.of(name, name), choices.stream().map(c -> c.relative().toString()).toList());
        var stage = materials.selectPatch(choices.getFirst().change(), service::patch);
        var file = materials.selectPatch(choices.getLast().change(), service::patch);
        var review = materials.preview(List.of(stage.range(2, 3)), "错误", "解释");
        var second = materials.preview(List.of(file.range(3, 3)), "", "再对比");
        review.verify();
        second.verify();
        assertTrue(review.payload().contains("− 旧2] before"));
        assertTrue(review.payload().contains("+ 新2] index version"));
        assertTrue(second.payload().contains("+ 新2] working version"));
        for (var text : List.of("outside", "app/", "working version", "one", "diff --git", "initial"))
            assertFalse(review.payload().contains(text), text);
        assertFalse(second.payload().contains("index version"));
        assertArrayEquals(index, Files.readAllBytes(project.resolve(".git/index")));
        git("add", "--", "app/" + name);
        assertThrows(IOException.class, review::verify);
        assertThrows(IOException.class, second::verify);
        var latest = materials.preview(List.of(materials.selectPatch(choices.getFirst().change(), service::patch)), "", "复核");
        write("app/" + name, "more changes");
        assertThrows(IOException.class, latest::verify);
    }

    @Test void handlesNewAndDeletedFilesAndDoesNotPassAnOptionLookingNameToGitAsAFlag() throws Exception {
        write("old", "deleted\n"); git("add", "."); git("commit", "-qm", "initial");
        write("--output=unexpected", "first\nsecond"); git("add", "--", "--output=unexpected");
        Files.delete(project.resolve("old"));
        var materials = new ChatProjectMaterials(project);
        var choices = ProjectChanges.candidates(service.read(project), materials);
        assertEquals(2, choices.size());
        var added = materials.selectPatch(choices.getFirst().change(), service::patch);
        var deleted = materials.selectPatch(choices.getLast().change(), service::patch);
        assertTrue(added.reference(2).endsWith("+ 新2"));
        assertTrue(added.line(2).endsWith("末尾无换行⟩"));
        assertTrue(deleted.reference(1).endsWith("− 旧1"));
        materials.preview(List.of(added, deleted), "", "比较").verify();
        assertFalse(Files.exists(project.resolve("unexpected")));
        assertFalse(Files.exists(project.resolve("old")));
    }

    @Test void refusesConflictsBinarySymlinksCredentialsAndOversizedOutputEvenWithForgedSelection() throws Exception {
        var other = Files.writeString(temporary.resolve("other"), "private sample");
        Files.createSymbolicLink(project.resolve("link"), other);
        write("huge", "a".repeat(145_000));
        write("sensitive", "password=example");
        Files.write(project.resolve("binary"), new byte[]{0,3,1});
        git("add", "."); git("commit", "-qm", "initial");
        write("huge", "b".repeat(145_000));
        write("sensitive", "no secret now");
        Files.write(project.resolve("binary"), new byte[]{0,3,2});
        var materials = new ChatProjectMaterials(project);
        var root = project.toRealPath();
        for (var name : List.of("huge", "link", "sensitive", "binary")) {
            var request = new ChatProjectMaterials.Change(root, name, Version.WORKING, 'M');
            assertThrows(IOException.class, () -> materials.selectPatch(request, service::patch));
        }
        for (String status : List.of("AA", "DD", "UM", "UU", "DU", " R", "T ", "??")) {
            var fake = new ProjectChanges.Change("huge", null, status, ProjectChanges.Count.ZERO);
            var snapshot = new ProjectChanges.Snapshot(root, true, List.of(fake), "");
            assertTrue(ProjectChanges.candidates(snapshot, materials).isEmpty());
        }
    }

    @Test void supportsAnUnbornRepositoryAndReportsACleanOrNonGitDirectory() throws Exception {
        write("initial.txt","one\ntwo\n");git("add","initial.txt");
        var unborn=service.read(project);assertEquals(2,unborn.added());assertTrue(service.preview(unborn,file(unborn,"initial.txt")).contains("new file mode"));
        git("commit","-qm","first");assertTrue(service.read(project).changes().isEmpty());
        var plain=service.read(Files.createDirectory(temporary.resolve("plain")));assertFalse(plain.repository());assertTrue(plain.message().contains("未使用 Git"));
    }
    @Test void boundsNewTextAndDoesNotFollowASymlinkOrEscapingPath() throws Exception {
        write("large.txt","中".repeat(100_000));Path outside=Files.writeString(temporary.resolve("outside.txt"),"synthetic outside contents");
        Files.createSymbolicLink(project.resolve("link"),outside);
        var snapshot=service.read(project);String text=service.preview(snapshot,file(snapshot,"large.txt"));
        assertTrue(text.contains("预览已截取"));assertFalse(text.contains("�"));assertTrue(text.length()<ProjectChanges.PREVIEW_LIMIT+500);
        String link=service.preview(snapshot,file(snapshot,"link"));assertTrue(link.contains("符号链接"));assertFalse(link.contains("synthetic outside contents"));
        var escape=new ProjectChanges.Change("../outside.txt",null,"??",ProjectChanges.Count.ZERO);
        assertThrows(java.io.IOException.class,()->service.preview(new ProjectChanges.Snapshot(project,true,List.of(escape),""),escape));
    }
    @Test void previewDoesNotInvokeRepositoryDiffTextconvOrFsmonitorCommands() throws Exception {
        write("tracked.txt","before\n");write(".gitattributes","tracked.txt diff=fixture filter=fixture\n");git("add",".");git("commit","-qm","initial");
        Files.writeString(project.resolve(".git/fake-hook"),"#!/bin/sh\nprintf called > .git/called\n");
        git("config","diff.fixture.command","/bin/sh .git/fake-hook");git("config","diff.fixture.textconv","/bin/sh .git/fake-hook");git("config","core.fsmonitor","/bin/sh .git/fake-hook");
        git("config","filter.fixture.clean","/bin/sh .git/fake-hook");git("config","filter.fixture.process","/bin/sh .git/fake-hook");git("config","filter.fixture.required","true");
        write("tracked.txt","after\n");
        var snapshot = service.read(project);
        assertTrue(service.preview(snapshot, file(snapshot,"tracked.txt")).contains("+after"));
        var materials = new ChatProjectMaterials(project);
        var chosen = ProjectChanges.candidates(snapshot, materials).getFirst();
        var source = materials.selectPatch(chosen.change(), service::patch);
        assertTrue(source.line(2).contains("after"));
        materials.preview(List.of(source), "", "对比").verify();
        assertFalse(Files.exists(project.resolve(".git/called")));
    }
    @Test void binaryInvalidUtf8AndEmptyUntrackedFilesHaveClearPreviews() throws Exception {
        Files.write(project.resolve("binary"),new byte[]{0,1});Files.write(project.resolve("legacy"),new byte[]{(byte)0xff,(byte)0xfe});write("empty","");
        var snapshot=service.read(project);assertTrue(service.preview(snapshot,file(snapshot,"binary")).contains("二进制"));assertTrue(service.preview(snapshot,file(snapshot,"legacy")).contains("UTF-8"));assertTrue(service.preview(snapshot,file(snapshot,"empty")).contains("空文件"));
    }
    private void write(String name,String content)throws Exception {Files.writeString(project.resolve(name),content);}
    private static ProjectChanges.Change file(ProjectChanges.Snapshot snapshot,String path) {return snapshot.changes().stream().filter(c->c.path().equals(path)).findFirst().orElseThrow();}
    private void git(String... args)throws Exception {
        var argv=new ArrayList<>(List.of("git","-c","core.hooksPath=/dev/null"));argv.addAll(List.of(args));
        var builder=new ProcessBuilder(argv).directory(project.toFile()).redirectErrorStream(true);
        builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL","/dev/null");
        var process=builder.start();String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.waitFor(),output);
    }
}
