package app.ui.chat;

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
        write("tracked.txt","after\n");var snapshot=service.read(project);assertTrue(service.preview(snapshot,file(snapshot,"tracked.txt")).contains("+after"));assertFalse(Files.exists(project.resolve(".git/called")));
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
