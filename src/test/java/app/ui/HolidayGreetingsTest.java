package app.ui;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HolidayGreetingsTest {
    @Test
    void onlyTheEightLocalCalendarDatesHaveGreetingsEvenInALeapYear() {
        var holidays = Map.of(
                MonthDay.of(1, 1), "元旦", MonthDay.of(5, 1), "劳动节",
                MonthDay.of(6, 1), "儿童节", MonthDay.of(10, 1), "国庆",
                MonthDay.of(10, 31), "万圣夜", MonthDay.of(12, 24), "平安夜",
                MonthDay.of(12, 25), "圣诞", MonthDay.of(12, 31), "跨年夜");
        var greetings = new HolidayGreetings();
        LocalDate start = LocalDate.of(2028, 1, 1);
        start.datesUntil(start.plusYears(1)).forEach(date -> {
            String holiday = holidays.get(MonthDay.from(date));
            if (holiday == null) {
                assertTrue(greetings.next(date).isEmpty(), date.toString());
                return;
            }
            String first = greetings.next(date).orElseThrow();
            String second = greetings.next(date).orElseThrow();
            assertTrue(first.contains(holiday) && second.contains(holiday), date.toString());
            assertNotEquals(first, second);
            if (holiday.equals("平安夜")) {
                String third = greetings.next(date).orElseThrow();
                assertTrue(third.contains(holiday));
                assertNotEquals(first, third);
                assertNotEquals(second, third);
            }
            assertEquals(first, greetings.next(date).orElseThrow());
        });
    }

    @Test
    void changingDateRestartsTheRotationIncludingAcrossYears() {
        var greetings = new HolidayGreetings();
        var eve = LocalDate.of(2026, 12, 24);
        var first = greetings.next(eve).orElseThrow();
        assertEquals(first, new HolidayGreetings().next(eve).orElseThrow());
        assertEquals(first, greetings.next(eve.plusYears(1)).orElseThrow());
        assertTrue(greetings.next(eve.plusDays(1)).orElseThrow().contains("圣诞"));
        assertTrue(greetings.next(eve.plusDays(2)).isEmpty());
        assertTrue(greetings.next(LocalDate.of(2026, 12, 31)).orElseThrow().contains("跨年夜"));
        assertTrue(greetings.next(LocalDate.of(2027, 1, 1)).orElseThrow().contains("元旦"));
    }
}
