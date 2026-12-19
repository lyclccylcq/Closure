package app.reminder;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class AwayRemindersTest {
    @Test void cacheIsBoundedExpiresWithoutSpeechAndIsOnlyConsumedByAnExplicitRead() {
        var now = new AtomicLong(1_800_000_000_000L);
        var clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(instant(),zone); }
            public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        var items = new AwayReminders(clock);
        assertEquals("",items.take());
        items.add(clock.instant(), "");
        for (int i=1;i<=22;i++) items.add(clock.instant(), "临时事项"+i);
        items.add(clock.instant().minusSeconds(500), "另一个来源的旧提醒");
        assertEquals(20,items.size());
        assertEquals("临时事项3",items.take());
        assertEquals(19,items.size());
        now.addAndGet(Duration.ofHours(24).toMillis()-1);
        String text = "🕐".repeat(180);
        items.add(clock.instant(), text+"剩余部分");
        assertEquals(20,items.size());
        now.incrementAndGet();
        items.add(clock.instant().minus(Duration.ofDays(1)), "刚刚过期");
        items.add(clock.instant().minusSeconds(2), "另一个来源的提醒");
        assertEquals(2,items.size());
        assertEquals("另一个来源的提醒",items.take());
        assertEquals(text+"…",items.take());
        items.add(clock.instant(), "临时事项");
        assertEquals(0,new AwayReminders(clock).size());
        items.clear();
        assertEquals(0,items.size());
    }
}
