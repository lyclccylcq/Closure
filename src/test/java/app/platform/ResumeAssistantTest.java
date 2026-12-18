package app.platform;

import app.platform.ResumeAssistant.Action;
import app.platform.ResumeAssistant.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static app.platform.ResumeAssistant.perform;
import static org.junit.jupiter.api.Assertions.*;

class ResumeAssistantTest {
    @TempDir Path temp;
    private final List<List<String>> calls = new ArrayList<>();

    private Path bundle(String folder) throws IOException {
        Path app = temp.resolve(folder).resolve("简历更新助手.app");
        Path bin = Files.createDirectories(app.resolve("Contents/MacOS"));
        Files.createFile(app.resolve("Contents/Info.plist"));
        assertTrue(Files.createFile(bin.resolve("ResumeBatch")).toFile().setExecutable(true));
        return app;
    }

    private String run(List<String> args) {
        calls.add(args);
        if (args.getFirst().equals("/usr/bin/open")) return "";
        assertEquals("/usr/bin/plutil", args.getFirst());
        return switch (args.get(2)) {
            case "CFBundleIdentifier" -> "local.resumebatch.assistant";
            case "CFBundleExecutable" -> "ResumeBatch";
            default -> throw new AssertionError(args);
        };
    }

    @Test void inspectionDoesNotLaunchAndEachActionRechecksTheWholeBundle() throws Exception {
        Path app = bundle("含 空格");
        var paths = List.of(temp.resolve("missing"), app);
        assertEquals(Result.READY, perform(Action.INSPECT, true, paths, this::run));
        assertEquals(2, calls.size());
        assertTrue(calls.stream().allMatch(args -> args.getFirst().equals("/usr/bin/plutil")
                && args.getLast().equals(app.resolve("Contents/Info.plist").toString())));
        assertEquals(Result.OPENED, perform(Action.OPEN, true, paths, this::run));
        assertEquals(List.of("/usr/bin/open", app.toString()), calls.getLast());
        assertEquals(Result.REVEALED, perform(Action.REVEAL, true, paths, this::run));
        assertEquals(List.of("/usr/bin/open", "-R", app.toString()), calls.getLast());
        assertEquals(8, calls.size());
        Files.delete(app.resolve("Contents/MacOS/ResumeBatch"));
        assertEquals(Result.FAILED, perform(Action.OPEN, true, paths, this::run));
        assertEquals(8, calls.size());
    }

    @Test void neverOpensAnUnverifiedOrLinkedApplication() throws Exception {
        Path app = bundle("Desktop");
        Path link = Files.createSymbolicLink(temp.resolve("shortcut.app"), app);
        assertEquals(Result.UNSUPPORTED, perform(Action.OPEN, false, List.of(app), this::run));
        assertEquals(Result.MISSING, perform(Action.REVEAL, true, List.of(temp.resolve("absent")), this::run));
        assertEquals(Result.FAILED, perform(Action.OPEN, true, List.of(link), this::run));
        assertTrue(calls.isEmpty());
        for (String key : List.of("CFBundleIdentifier", "CFBundleExecutable")) {
            assertEquals(Result.FAILED, perform(Action.OPEN, true, List.of(app), args ->
                    args.get(2).equals(key) ? "other" : run(args)));
        }
        assertTrue(calls.stream().noneMatch(args -> args.getFirst().equals("/usr/bin/open")));
    }

    @Test void skipsBrokenCopyButDoesNotRetryAnOpenFailureOnAnotherApplication() throws Exception {
        var broken = Files.createDirectory(temp.resolve("broken.app"));
        var app = bundle("Applications");
        var paths = List.of(broken, app, bundle("fallback"));
        assertEquals(Result.READY, perform(Action.INSPECT, true, paths, this::run));
        calls.clear();
        assertEquals(Result.FAILED, perform(Action.OPEN, true, paths, args -> {
            String output = run(args);
            if (args.getFirst().equals("/usr/bin/open")) throw new IOException();
            return output;
        }));
        assertEquals(3, calls.size());
        assertEquals(List.of("/usr/bin/open", app.toString()), calls.getLast());
    }
}
