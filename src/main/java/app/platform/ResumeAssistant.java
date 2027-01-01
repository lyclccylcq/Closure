package app.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Only the signed companion inside Closure. No file, URL or credential is passed to it. */
public final class ResumeAssistant {
    public enum Result { OPENED, MISSING, UNSUPPORTED, FAILED }

    private static final String IDENTIFIER = "local.closure.desktop.preview";
    private static final String RESUME_IDENTIFIER = "local.closure.desktop.preview.resume";
    private static final String HELPER = "ResumeAssistant.app";

    private ResumeAssistant() {}

    public static boolean supported() {
        return supported(System.getProperty("os.name"), System.getProperty("os.version"));
    }

    static boolean supported(String os, String version) {
        if (!os.startsWith("Mac")) return false;
        try {
            return Integer.parseInt(version.split("\\.", 2)[0]) >= 14;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    public static Result open() {
        if (!supported()) return Result.UNSUPPORTED;
        try {
            return open(application(System.getProperty("jpackage.app-path"),
                    Path.of(System.getProperty("user.home"))), ResumeAssistant::run);
        } catch (IllegalArgumentException | SecurityException invalid) {
            return Result.FAILED;
        }
    }

    // A moved or renamed .app always uses its own helper. The Java launcher uses our local install.
    static Path application(String launcher, Path home) {
        if (launcher == null) return home.resolve("Applications/可露希尔.app");
        Path path = Path.of(launcher).normalize();
        if (!path.isAbsolute() || !path.endsWith("Contents/MacOS/Closure") || path.getNameCount() < 4)
            throw new IllegalArgumentException("Unexpected macOS launcher");
        return path.getParent().getParent().getParent();
    }

    @FunctionalInterface
    interface Command {
        String execute(List<String> arguments) throws IOException, InterruptedException;
    }

    static Result open(Path application, Command command) {
        Path helpers = application.resolve("Contents/Helpers");
        Path bundle = helpers.resolve(HELPER);
        Path launcher = helpers.resolve("ResumeLauncher");
        try {
            if (Files.notExists(application, NOFOLLOW_LINKS)) return Result.MISSING;
            if (!matches(application, IDENTIFIER, "Closure", command)
                    || !Files.isDirectory(helpers, NOFOLLOW_LINKS)
                    || !Files.isRegularFile(launcher, NOFOLLOW_LINKS) || !Files.isExecutable(launcher)
                    || !matches(bundle, RESUME_IDENTIFIER, "ResumeBatch", command)
                    || !Files.isDirectory(bundle.resolve("Contents/Resources"), NOFOLLOW_LINKS)
                    || !Files.isRegularFile(bundle.resolve("Contents/Resources/Attachment.js"), NOFOLLOW_LINKS))
                return Result.FAILED;
            // Finder may add metadata after signing. Verify sealed code, resources and links on every click.
            command.execute(List.of("/usr/bin/codesign", "--verify", "--deep", "--strict=symlinks", application.toString()));
            command.execute(List.of(launcher.toString()));
            return Result.OPENED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Result.FAILED;
        } catch (IOException | SecurityException failure) {
            return Result.FAILED;
        }
    }

    private static boolean matches(Path bundle, String identifier, String executable, Command command)
            throws IOException, InterruptedException {
        Path contents = bundle.resolve("Contents");
        Path plist = contents.resolve("Info.plist");
        Path bin = contents.resolve("MacOS");
        Path program = bin.resolve(executable);
        return Files.isDirectory(bundle, NOFOLLOW_LINKS)
                && Files.isDirectory(contents, NOFOLLOW_LINKS)
                && Files.isDirectory(bin, NOFOLLOW_LINKS)
                && Files.isRegularFile(program, NOFOLLOW_LINKS) && Files.isExecutable(program)
                && Files.isRegularFile(plist, NOFOLLOW_LINKS) && Files.size(plist) <= 1024 * 1024
                && identifier.equals(property(plist, "CFBundleIdentifier", command))
                && executable.equals(property(plist, "CFBundleExecutable", command));
    }

    private static String property(Path plist, String key, Command command) throws IOException, InterruptedException {
        return command.execute(List.of("/usr/bin/plutil", "-extract", key, "raw", "-o", "-", "--", plist.toString()));
    }

    private static String run(List<String> arguments) throws IOException, InterruptedException {
        var builder = new ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.DISCARD);
        // The native window has its own login state. Keep Closure's API credentials out of children.
        builder.environment().keySet().retainAll(List.of("PATH", "HOME", "USER", "LOGNAME", "TMPDIR", "LANG"));
        Process process = builder.start();
        try (var output = process.getInputStream()) {
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("macOS could not complete the requested action");
            return new String(output.readNBytes(256), StandardCharsets.UTF_8).strip();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
