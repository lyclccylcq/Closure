package app.ui.chat;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchFeedbackTest {
    @Test void thereIsNoStartupSoundAndRapidSelectionEventsAreCoalescedAndMuteIsIndependent() {
        var events=new ArrayList<String>();var now=new AtomicLong(1_000_000_000L);
        var cues=new WorkbenchFeedback(events::add,now::get);assertTrue(events.isEmpty());
        cues.click();cues.click();assertEquals(java.util.List.of("click"),events);
        now.addAndGet(200_000_000L);cues.click();assertEquals(2,events.size());
        cues.enabledProperty().set(false);cues.accountFinished();now.addAndGet(200_000_000L);cues.click();assertEquals(2,events.size());
        cues.enabledProperty().set(true);cues.accountFinished();assertEquals("coin",events.getLast());
        cues.close();cues.accountFinished();cues.click();assertEquals(3,events.size());
    }
}
