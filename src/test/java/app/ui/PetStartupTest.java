package app.ui;

import org.junit.jupiter.api.Test;
import app.reminder.QuietHours;

import javax.swing.SwingUtilities;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PetStartupTest {
    @Test void awayPreferenceDefaultsOffAndOnlySavesABooleanWithoutTouchingOtherChoices(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var path = temp.resolve("app/desktop-away");
        var away = new PetStartup.AwaySetting(path);
        assertFalse(away.read());
        assertFalse(java.nio.file.Files.exists(path));
        var mute = new PetStartup.MuteSetting(path.resolveSibling("speech-muted"));
        var quiet = new PetStartup.QuietSetting(path.resolveSibling("desktop-quiet"));
        mute.save(true);
        quiet.save(QuietHours.Settings.defaults().withUntil(QuietHours.UNTIL_RESUMED));
        for (int i = 0; i < 10; i++) away.save(i % 2 == 1);
        CompletableFuture.allOf(away.pending(), mute.pending(), quiet.pending()).get(5, TimeUnit.SECONDS);
        assertTrue(new PetStartup.AwaySetting(path).read());
        assertEquals("true", java.nio.file.Files.readString(path));
        away.save(false).get(5, TimeUnit.SECONDS);
        assertFalse(new PetStartup.AwaySetting(path).read());
        java.nio.file.Files.writeString(path, "unknown");
        assertThrows(IllegalArgumentException.class, away::read);
        assertEquals("unknown", java.nio.file.Files.readString(path));
        assertTrue(mute.read());
        assertEquals(QuietHours.UNTIL_RESUMED, quiet.read().until());
    }

    @Test void muteSurvivesRestartAndRapidTogglesKeepTheLastChoice(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var path = temp.resolve("app/speech-muted");
        var mute = new PetStartup.MuteSetting(path);
        assertFalse(mute.read());
        mute.save(true).get(5, TimeUnit.SECONDS);
        assertTrue(new PetStartup.MuteSetting(path).read());
        for (int i = 0; i < 10; i++) mute.save(i % 2 == 0);
        mute.pending().get(5, TimeUnit.SECONDS);
        assertFalse(new PetStartup.MuteSetting(path).read());
        java.nio.file.Files.writeString(path, "unknown");
        assertThrows(IllegalArgumentException.class, mute::read);
    }

    @Test void quietAndMuteAreStoredSeparatelyAndCorruptionIsReportedWithoutOverwriting(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var path = temp.resolve("app/desktop-quiet");
        var quiet = new PetStartup.QuietSetting(path);
        var mute = new PetStartup.MuteSetting(path.resolveSibling("speech-muted"));
        assertEquals(QuietHours.Settings.defaults(),quiet.read());
        mute.save(true);
        for (int i = 1; i <= 10; i++) quiet.save(QuietHours.Settings.defaults().withUntil(i));
        var meeting = QuietHours.Settings.defaults().withUntil(QuietHours.UNTIL_RESUMED)
                .withChoice(QuietHours.Kind.DEADLINE,QuietHours.Delivery.NORMAL)
                .withChoice(QuietHours.Kind.EVENT,QuietHours.Delivery.SKIP);
        quiet.save(meeting);
        CompletableFuture.allOf(quiet.pending(),mute.pending()).get(5,TimeUnit.SECONDS);
        assertTrue(mute.read());
        assertEquals(meeting,new PetStartup.QuietSetting(path).read());
        assertEquals("v1 9223372036854775807 TEXT NORMAL SKIP",java.nio.file.Files.readString(path));
        for (String bad : java.util.List.of("v2 0 TEXT TEXT TEXT","v1 0 TEXT BAD TEXT","v1 -1 TEXT TEXT TEXT","broken")) {
            java.nio.file.Files.writeString(path,bad);
            assertThrows(IllegalArgumentException.class,quiet::read);
            assertEquals(bad,java.nio.file.Files.readString(path));
        }
        assertTrue(mute.read());
    }

    @Test void onlyFirstPaintStartsWorkAndClosedPetDiscardsALateResource() throws Exception {
        var startup = new PetStartup();
        var gate = new CompletableFuture<String>();
        var started = new CountDownLatch(1);
        var count = new AtomicInteger();
        var onEdt = new AtomicBoolean();
        var result = new CompletableFuture<String>();
        SwingUtilities.invokeAndWait(() -> startup.prepare(() -> {
            count.incrementAndGet();
            onEdt.set(SwingUtilities.isEventDispatchThread());
            started.countDown();
            return gate.orTimeout(10, TimeUnit.SECONDS).join();
        }, result::complete, value -> result.complete("closed " + value), () -> result.complete("error")));
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(startup.firstPaint().isDone());
            assertEquals(0, count.get());
            startup.painted();
            startup.painted();
        });
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(onEdt.get());
            SwingUtilities.invokeAndWait(startup::close);
        } finally {
            gate.complete("speech");
        }
        assertEquals("closed speech", result.get(5, TimeUnit.SECONDS));
        assertEquals(1, count.get());
    }

    @Test void disposeBeforePaintingNeverLaunchesServices() throws Exception {
        var startup = new PetStartup();
        var called = new AtomicBoolean();
        SwingUtilities.invokeAndWait(() -> {
            startup.afterPaint(() -> called.set(true));
            startup.close();
            startup.close();
            startup.painted();
        });
        SwingUtilities.invokeAndWait(() -> assertFalse(called.get()));
    }

    @Test void oneFailedServiceDoesNotPreventAnotherFromAttachingOnEdt() throws Exception {
        var startup = new PetStartup();
        var ok = new CompletableFuture<Boolean>();
        var failed = new CompletableFuture<Boolean>();
        SwingUtilities.invokeAndWait(() -> {
            startup.afterPaint(() -> {
                startup.prepare(() -> "loaded", value -> ok.complete(SwingUtilities.isEventDispatchThread()),
                        value -> ok.complete(false), () -> ok.complete(false));
                startup.prepare(() -> { throw new IllegalStateException("offline"); },
                        value -> failed.complete(false), value -> failed.complete(false),
                        () -> failed.complete(SwingUtilities.isEventDispatchThread()));
            });
            startup.painted();
        });
        assertTrue(ok.get(5, TimeUnit.SECONDS));
        assertTrue(failed.get(5, TimeUnit.SECONDS));
    }
}
