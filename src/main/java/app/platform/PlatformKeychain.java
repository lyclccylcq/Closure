package app.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Each service has one local login. Only an encoded, ASCII-only record goes to security's stdin. */
final class PlatformKeychain implements PlatformSessions.Vault {
    private static final String SECURITY = "/usr/bin/security";
    private static final int NOT_FOUND = 44;
    private final String service;

    PlatformKeychain(String service) {
        if (!service.matches("com\\.closure\\.desktop\\.platform\\.[A-Za-z0-9.-]{1,100}"))
            throw new IllegalArgumentException();
        this.service = service;
    }

    @Override public String read() throws IOException {
        return execute(List.of(SECURITY, "find-generic-password", "-s", service, "-a", "current", "-w"), null, true);
    }

    @Override public void write(String record) throws IOException {
        if (!record.matches("[A-Za-z0-9_.-]+")) throw new IOException();
        String line = "add-generic-password -U -s " + service + " -a current -w " + record + "\n";
        // The interactive reader has a fixed line limit. Don't allow a partial update.
        if (line.length() > 1023) throw new IOException();
        execute(List.of(SECURITY, "-i"), line, false);
        // Interactive mode can return success even on failure.
        if (!record.equals(read())) throw new IOException();
    }

    @Override public void clear() throws IOException {
        execute(List.of(SECURITY, "delete-generic-password", "-s", service, "-a", "current"), null, false);
    }

    private static String execute(List<String> command, String input, boolean read) throws IOException {
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().retainAll(Set.of("HOME", "USER", "LOGNAME", "TMPDIR", "PATH", "LANG"));
        if (!read) builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        var process = builder.start();
        byte[] bytes = input == null ? new byte[0] : input.getBytes(StandardCharsets.US_ASCII);
        try {
            try (var pipe = process.getOutputStream()) { pipe.write(bytes); }
            if (!process.waitFor(12, TimeUnit.SECONDS)) throw new IOException();
            if (process.exitValue() == NOT_FOUND && input == null) return null;
            if (process.exitValue() != 0) throw new IOException();
            if (!read) return null;
            try (var pipe = process.getInputStream()) {
                byte[] value = pipe.readNBytes(1025);
                try {
                    if (value.length == 0 || value.length > 1024) throw new IOException();
                    return new String(value, StandardCharsets.US_ASCII).stripTrailing();
                } finally { Arrays.fill(value, (byte) 0); }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException();
        } finally {
            Arrays.fill(bytes, (byte) 0);
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
