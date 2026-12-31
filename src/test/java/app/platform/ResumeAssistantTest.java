package app.platform;

import app.platform.ResumeAssistant.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static app.platform.ResumeAssistant.*;
import static org.junit.jupiter.api.Assertions.*;

class ResumeAssistantTest {
    @TempDir Path temp;
    private final List<List<String>> calls = new ArrayList<>();

    private Path bundle(Path path, String executable) throws IOException {
        Path bin = Files.createDirectories(path.resolve("Contents/MacOS"));
        Files.createFile(path.resolve("Contents/Info.plist"));
        assertTrue(Files.createFile(bin.resolve(executable)).toFile().setExecutable(true));
        return path;
    }

    private Path applicationBundle() throws IOException {
        Path host = bundle(temp.resolve("非默认 路径/Closure 改名.app"), "Closure");
        Path assistant = bundle(helper(host), "ResumeBatch");
        assertTrue(Files.createFile(launcher(host)).toFile().setExecutable(true));
        Files.createFile(Files.createDirectories(assistant.resolve("Contents/Resources")).resolve("Attachment.js"));
        return host;
    }

    private Path launcher(Path host) {
        return host.resolve("Contents/Helpers/ResumeLauncher");
    }

    private Path helper(Path host) {
        return host.resolve("Contents/Helpers/ResumeAssistant.app");
    }

    private String run(List<String> args) {
        calls.add(args);
        if (args.getFirst().endsWith("/ResumeLauncher") || args.getFirst().equals("/usr/bin/codesign")) return "";
        assertEquals("/usr/bin/plutil", args.getFirst());
        boolean nested = args.getLast().endsWith("ResumeAssistant.app/Contents/Info.plist");
        return switch (args.get(2)) {
            case "CFBundleIdentifier" -> "local.closure.desktop.preview" + (nested ? ".resume" : "");
            case "CFBundleExecutable" -> nested ? "ResumeBatch" : "Closure";
            default -> throw new AssertionError(args);
        };
    }

    @Test void resolvesTheRunningPackageAndNeverSearchesForAStandaloneAssistant() throws Exception {
        Path host = applicationBundle();
        assertTrue(supported("Mac OS X", "14.0"));
        assertFalse(supported("Mac OS X", "13.7.3"));
        assertFalse(supported("Linux", "14.1"));
        assertFalse(supported("Mac OS X", "unknown"));
        assertEquals(host, application(host.resolve("Contents/MacOS/Closure").toString(), temp));
        for (String launcher : List.of("", "Contents/MacOS/Closure", "/Contents/MacOS/Closure", "/usr/bin/java"))
            assertThrows(IllegalArgumentException.class, () -> application(launcher, temp));
        bundle(temp.resolve("Desktop/简历/简历更新助手.app"), "ResumeBatch");
        Path local = application(null, temp);
        assertEquals(temp.resolve("Applications/可露希尔.app"), local);
        assertEquals(Result.MISSING, open(local, this::run));
        assertTrue(calls.isEmpty());
    }

    @Test void verifiesBothBundlesOnEachClickAndRunsOnlyTheNestedLauncherWithoutArguments() throws Exception {
        Path host = applicationBundle();
        assertEquals(Result.OPENED, open(host, this::run));
        assertEquals(6, calls.size());
        assertEquals(List.of("/usr/bin/codesign", "--verify", "--deep", "--strict=symlinks", host.toString()), calls.get(4));
        assertEquals(List.of(launcher(host).toString()), calls.getLast());
        calls.clear();
        Files.delete(helper(host).resolve("Contents/Resources/Attachment.js"));
        assertEquals(Result.FAILED, open(host, this::run));
        assertEquals(4, calls.size());
        assertNoLaunch();
    }

    @Test void rejectsLinksAndUnverifiedCodeAtEitherLevel() throws Exception {
        Path host = applicationBundle();
        for (Path file : List.of(host, host.resolve("Contents/Helpers"), launcher(host), helper(host),
                helper(host).resolve("Contents/MacOS/ResumeBatch"),
                helper(host).resolve("Contents/Resources/Attachment.js"))) {
            Path original = Files.move(file, temp.resolve("original"));
            Files.createSymbolicLink(file, original);
            assertEquals(Result.FAILED, open(host, this::run));
            Files.delete(file);
            Files.move(original, file);
        }
        for (int invalid = 1; invalid <= 5; invalid++) {
            calls.clear();
            int badCall = invalid;
            assertEquals(Result.FAILED, open(host, args -> {
                String output = run(args);
                if (calls.size() == badCall) {
                    if (args.getFirst().equals("/usr/bin/codesign")) throw new IOException();
                    return "other";
                }
                return output;
            }));
            assertNoLaunch();
        }
    }

    @Test void openFailureIsNotRetriedAndInterruptIsPreserved() throws Exception {
        Path host = applicationBundle();
        assertEquals(Result.FAILED, open(host, args -> {
            String output = run(args);
            if (args.getFirst().endsWith("/ResumeLauncher")) throw new IOException();
            return output;
        }));
        assertEquals(1, calls.stream().filter(args -> args.getFirst().endsWith("/ResumeLauncher")).count());
        calls.clear();
        assertEquals(Result.FAILED, open(host, args -> { throw new InterruptedException(); }));
        assertTrue(Thread.interrupted());
        assertNoLaunch();
    }

    private void assertNoLaunch() {
        assertTrue(calls.stream().noneMatch(args -> args.getFirst().endsWith("/ResumeLauncher")));
    }
}
