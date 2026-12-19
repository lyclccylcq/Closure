package app.githubbrief;

import app.githubbrief.GitHubFeed.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

class GitHubBriefTest {
    @TempDir Path temp;
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-16T15:59:50Z"), ZoneId.of("Asia/Shanghai"));
    private final Clock tomorrow = Clock.offset(clock, Duration.ofSeconds(20));
    private final AtomicInteger requests = new AtomicInteger();
    private final Edition edition = new Edition(Origin.TRENDING, List.of(
            new Project("team/One", "AI coding agent", "Java", 420),
            new Project("team/Two", "A CLI", "Go", 81),
            new Project("team/Three", "Game", "Rust", 66)));
    private final List<String> spoken = new CopyOnWriteArrayList<>();
    private Path path() { return temp.resolve("cache/brief.properties"); }
    private GitHubBrief create(Clock time) {
        return new GitHubBrief(path(), () -> { requests.incrementAndGet(); return edition; }, time);
    }
    private CompletableFuture<Void> say(String text, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return CompletableFuture.failedFuture(new CancellationException());
        spoken.add(text); return CompletableFuture.completedFuture(null);
    }
    @Test void quietStartupDoesNotFetchOrMarkDeliveredAndManualReplayStillWorks() throws Exception {
        try (var brief = create(clock)) {
            brief.start(CompletableFuture.completedFuture(null), () -> false, (text, allowed, automatic) -> {
                assertFalse(automatic);
                return say(text,allowed);
            });
            await(() -> brief.status().loaded());
            assertEquals(0,requests.get());
            assertTrue(spoken.isEmpty());
            assertNull(brief.status().delivered());
            brief.replay();
            await(() -> !spoken.isEmpty() && !brief.status().queued());
            assertEquals(1,requests.get());
            assertNull(brief.status().delivered());
        }
    }
    @Test void focusStartsWhileTheBriefIsWaitingForResetAndDoesNotQueueItForLater() throws Exception {
        var reset = new CompletableFuture<Void>();
        var ticket = new AtomicBoolean(true);
        try (var brief = create(clock)) {
            brief.start(reset, ticket::get, (text, allowed, automatic) -> say(text,allowed));
            await(() -> brief.status().queued());
            ticket.set(false);
            reset.complete(null);
            await(() -> !brief.status().queued());
            assertTrue(spoken.isEmpty());
            assertNull(brief.status().delivered());
            brief.replay();
            await(() -> spoken.size() == 1);
            assertEquals(1,requests.get());
        }
    }

    private static void await(BooleanSupplier check) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!check.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(check.getAsBoolean());
    }
    private static final CompletableFuture<Void> READY = CompletableFuture.completedFuture(null);

    @Test void waitsForResetThenAudioBeforeWritingDailyReceiptAndUsesLocalMidnight() throws Exception {
        var reset = new CompletableFuture<Void>();
        var audio = new CompletableFuture<Void>();
        try (var brief = create(clock)) {
            brief.start(reset, (text, allowed) -> { say(text, allowed); return audio; });
            brief.start(READY, this::say);
            await(() -> brief.status().queued());
            assertTrue(spoken.isEmpty()); assertEquals(1, requests.get());
            reset.complete(null); await(() -> spoken.size() == 1);
            assertNull(brief.status().delivered()); assertFalse(Files.readString(path()).contains("delivered="));
            audio.complete(null);
            await(() -> LocalDate.now(clock).equals(brief.status().delivered()));
        }
        try (var again = create(clock)) {
            again.start(READY, this::say);
            await(() -> again.status().loaded());
            assertEquals(edition, again.status().edition()); assertEquals(1, requests.get());
            assertEquals(List.of(edition.speech()), spoken);
            again.refresh(); await(() -> requests.get() == 2 && !again.status().busy());
            assertEquals(1, spoken.size());
            again.replay(); await(() -> spoken.size() == 2 && !again.status().queued());
        }
        try (var next = create(tomorrow)) {
            next.start(READY, this::say);
            await(() -> LocalDate.now(tomorrow).equals(next.status().delivered()));
            assertEquals(3, requests.get()); assertEquals(3, spoken.size());
        }
    }
    @Test void failedVoiceAndEarlyExitRemainRetryableEvenWhenFreshContentWasCached() throws Exception {
        try (var first = create(clock)) {
            first.start(READY, (text, allowed) -> CompletableFuture.failedFuture(new IOException("speech unavailable")));
            await(() -> first.status().message().contains("未播出"));
            assertNull(first.status().delivered());
        }
        var audio = new CompletableFuture<Void>();
        try (var second = create(clock)) {
            second.start(READY, (text, allowed) -> { say(text, allowed); return audio; });
            await(() -> spoken.size() == 1);
            assertTrue(second.status().queued());
        }
        audio.complete(null);
        try (var last = create(clock)) {
            last.start(READY, this::say);
            await(() -> last.status().delivered() != null);
            assertEquals(2, spoken.size()); assertEquals(1, requests.get());
        }
    }
    @Test void pausedSettingIsIndependentAndStillAllowsManualRefreshAndReplay() throws Exception {
        var reset = new CompletableFuture<Void>();
        try (var brief = create(clock)) {
            brief.start(reset, this::say);
            await(() -> brief.status().queued()); brief.setEnabled(false);
            await(() -> !brief.status().enabled());
            reset.complete(null); await(() -> !brief.status().queued());
            assertTrue(spoken.isEmpty());
        }
        try (var paused = create(tomorrow)) {
            paused.start(READY, this::say);
            await(() -> paused.status().loaded());
            assertFalse(paused.status().enabled()); assertEquals(1, requests.get());
            paused.refresh(); await(() -> requests.get() == 2 && !paused.status().busy());
            assertTrue(spoken.isEmpty());
            paused.replay(); await(() -> spoken.size() == 1 && !paused.status().queued());
            assertNull(paused.status().delivered()); assertFalse(paused.status().enabled());
        }
    }
    @Test void offlineDoesNotPassOffYesterdaysCacheAsTodaysEdition() throws Exception {
        try (var brief = create(clock)) {
            brief.start(READY, this::say); await(() -> brief.status().delivered() != null);
        }
        var attempts = new AtomicInteger();
        try (var offline = new GitHubBrief(path(), () -> { attempts.incrementAndGet(); throw new IOException(); }, tomorrow)) {
            offline.start(READY, this::say);
            await(() -> offline.status().message().contains("更新失败"));
            assertEquals(edition, offline.status().edition()); assertEquals(clock.instant(), offline.status().checkedAt());
            offline.replay(); await(() -> attempts.get() == 2 && !offline.status().busy());
            assertEquals(1, spoken.size()); assertEquals(LocalDate.now(clock), offline.status().delivered());
        }
        try (var retry = create(tomorrow)) {
            retry.start(READY, this::say); await(() -> spoken.size() == 2);
        }
    }
    @Test void closingDuringFetchCancelsAndNeverQueues() throws Exception {
        var entered = new CountDownLatch(1); var stopped = new CountDownLatch(1);
        var brief = new GitHubBrief(path(), () -> {
            entered.countDown();
            try { Thread.sleep(10000); } catch (InterruptedException ignored) { stopped.countDown(); }
            return edition;
        }, clock);
        brief.start(READY, this::say); assertTrue(entered.await(3, TimeUnit.SECONDS));
        brief.close(); assertTrue(stopped.await(3, TimeUnit.SECONDS));
        assertTrue(spoken.isEmpty()); assertFalse(Files.exists(path()));
    }
}
