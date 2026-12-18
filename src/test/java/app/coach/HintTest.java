package app.coach;

import app.ai.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HintTest {
    private final Hint.Material input = new Hint.Material("demo", "检查空值", "first\nsecond", true);
    private static final String OK = "{\"topic\":\"EDGE\",\"line\":2}";

    @Test void fourLocalHintsAndStrictLocations() {
        Hint good = input.classify(OK);
        assertFalse(good.local());
        assertFalse(good.text(1).contains("第 2 行"));
        assertTrue(good.text(3).contains("第 2 行"));
        assertThrows(IllegalArgumentException.class, () -> good.text(5));
        for (String bad : new String[]{OK + " answer", OK.replace("2", "3"), OK.replace("EDGE", "other"),
                OK.replace("2", "-1"), OK.replace("2", "1.5"), OK.replace("2", "0,\"code\":\"return 1\""),
                OK.replace("2", "2,\"line\":0"), "print('hello')"}) {
            assertThrows(RuntimeException.class, () -> input.classify(bad));
        }
        for (Hint.Topic topic : Hint.Topic.values()) {
            var card = new Hint(topic, 0, false);
            for (int i = 1; i <= Hint.LEVELS; i++) {
                assertFalse(card.text(i).isBlank());
                assertTrue(card.text(i).length() < 100);
            }
        }
        var idea = new Hint.Material("demo", "想法", "private", false);
        assertFalse(idea.request().getMessages().get(1).getContent().contains("private"));
        assertThrows(RuntimeException.class, () -> idea.classify(OK));
        assertEquals(2, input.request().getMessages().size());
        assertFalse(input.toString().contains("first"));
    }

    @Test void noUnsolicitedOrLateResponseEvenWithUncancellableClient() throws Exception {
        var listeners = new LinkedBlockingQueue<AiStreamListener>();
        var replies = new LinkedBlockingQueue<Hint>();
        var ui = new LinkedBlockingQueue<Runnable>();
        AtomicInteger loads = new AtomicInteger();
        try (var session = new HintSession(ui::add, () -> {
            loads.incrementAndGet();
            return (request, listener) -> listeners.add(listener);
        })) {
            assertEquals(0, loads.get());
            session.confirm(input, replies::add);
            var delayed = listeners.poll(3, TimeUnit.SECONDS);
            delayed.onToken(OK);
            assertTrue(ui.isEmpty());
            delayed.onComplete();
            session.cancel();
            ui.poll(3, TimeUnit.SECONDS).run();
            assertTrue(replies.isEmpty());

            session.confirm(input, replies::add);
            var invalid = listeners.poll(3, TimeUnit.SECONDS);
            invalid.onToken("return confidential;");
            invalid.onComplete();
            ui.poll(3, TimeUnit.SECONDS).run();
            assertTrue(replies.remove().local());

            session.confirm(input, replies::add);
            var valid = listeners.poll(3, TimeUnit.SECONDS);
            valid.onToken(OK.substring(0, 4));
            valid.onToken(OK.substring(4));
            valid.onComplete();
            ui.poll(3, TimeUnit.SECONDS).run();
            assertEquals(input.classify(OK), replies.remove());
            assertEquals(3, loads.get());
        }
    }

    @Test void missingModelFallsBackWithoutAIClaims() throws Exception {
        var result = new LinkedBlockingQueue<Hint>();
        try (var session = new HintSession(Runnable::run, () -> { throw new IllegalStateException(); })) {
            session.confirm(input, result::add);
            assertEquals(input.general(), result.poll(3, TimeUnit.SECONDS));
        }
    }
}
