package app.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A local macOS handoff. No document, server address or command comes from the UI. */
public final class ResumeAssistant {
    public enum Action { INSPECT, OPEN, REVEAL }
    public enum Result { READY, OPENED, REVEALED, MISSING, UNSUPPORTED, FAILED }

    private static final String APP = "简历更新助手.app";
    private static final String EXECUTABLE = "ResumeBatch";
    private static final String IDENTIFIER = "local.resumebatch.assistant";

    private ResumeAssistant() {}

    public static Result perform(Action action) {
        Path home = Path.of(System.getProperty("user.home"));
        return perform(action, System.getProperty("os.name").startsWith("Mac"), List.of(
                home.resolve("Desktop/简历").resolve(APP),
                home.resolve("Applications").resolve(APP),
                Path.of("/Applications").resolve(APP)), ResumeAssistant::run);
    }

    @FunctionalInterface
    interface Command {
        String execute(List<String> arguments) throws IOException, InterruptedException;
    }

    static Result perform(Action action, boolean mac, List<Path> candidates, Command command) {
        if (!mac) return Result.UNSUPPORTED;
        boolean invalid = false;
        try {
            for (Path bundle : candidates) {
                if (Files.notExists(bundle, NOFOLLOW_LINKS)) continue;
                try {
                    if (!matches(bundle, command)) {
                        invalid = true;
                        continue;
                    }
                } catch (IOException unavailable) {
                    invalid = true;
                    continue;
                }
                // Recheck the bundle for every action, even if inspection succeeded earlier.
                return switch (action) {
                    case INSPECT -> Result.READY;
                    case OPEN -> {
                        command.execute(List.of("/usr/bin/open", bundle.toString()));
                        yield Result.OPENED;
                    }
                    case REVEAL -> {
                        command.execute(List.of("/usr/bin/open", "-R", bundle.toString()));
                        yield Result.REVEALED;
                    }
                };
            }
            return invalid ? Result.FAILED : Result.MISSING;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Result.FAILED;
        } catch (IOException | SecurityException failure) {
            return Result.FAILED;
        }
    }

    private static boolean matches(Path bundle, Command command) throws IOException, InterruptedException {
        Path contents = bundle.resolve("Contents");
        Path plist = contents.resolve("Info.plist");
        Path bin = contents.resolve("MacOS");
        Path program = bin.resolve(EXECUTABLE);
        return Files.isDirectory(bundle, NOFOLLOW_LINKS)
                && Files.isDirectory(contents, NOFOLLOW_LINKS)
                && Files.isDirectory(bin, NOFOLLOW_LINKS)
                && Files.isRegularFile(program, NOFOLLOW_LINKS) && Files.isExecutable(program)
                && Files.isRegularFile(plist, NOFOLLOW_LINKS) && Files.size(plist) <= 1024 * 1024
                && IDENTIFIER.equals(property(plist, "CFBundleIdentifier", command))
                && EXECUTABLE.equals(property(plist, "CFBundleExecutable", command));
    }

    private static String property(Path plist, String key, Command command) throws IOException, InterruptedException {
        return command.execute(List.of("/usr/bin/plutil", "-extract", key, "raw", "-o", "-", "--", plist.toString()));
    }

    private static String run(List<String> arguments) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var output = process.getInputStream()) {
            if (!process.waitFor(4, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("macOS could not complete the requested action");
            return new String(output.readNBytes(256), StandardCharsets.UTF_8).strip();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
