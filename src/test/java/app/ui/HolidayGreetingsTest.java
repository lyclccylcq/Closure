package app.ui;

import app.character.animation.AnimationType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.HashSet;
import java.util.Map;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.*;

class HolidayGreetingsTest {
    @Test
    void everyDayOfALeapYearMatchesTheCalendarIncludingTheLeapFifthMonth() {
        // Independent oracle: https://www.hko.gov.hk/tc/gts/time/calendar/pdf/files/2028.pdf
        var holidays = Map.ofEntries(
                entry(MonthDay.of(1, 1), "元旦"), entry(MonthDay.of(1, 4), "腊八"),
                entry(MonthDay.of(1, 25), "除夕"), entry(MonthDay.of(1, 26), "春节"),
                entry(MonthDay.of(2, 9), "元宵"), entry(MonthDay.of(2, 26), "龙抬头"),
                entry(MonthDay.of(4, 4), "清明"), entry(MonthDay.of(5, 28), "端午安康"),
                entry(MonthDay.of(8, 26), "七夕"), entry(MonthDay.of(10, 3), "中秋"),
                entry(MonthDay.of(10, 26), "重阳"), entry(MonthDay.of(10, 31), "万圣夜"),
                entry(MonthDay.of(12, 21), "冬至"), entry(MonthDay.of(12, 24), "平安夜"),
                entry(MonthDay.of(12, 25), "圣诞"), entry(MonthDay.of(12, 31), "跨年夜"));
        var greetings = new HolidayGreetings();
        LocalDate start = LocalDate.of(2028, 1, 1);
        start.datesUntil(start.plusYears(1)).forEach(date -> {
            String holiday = holidays.get(MonthDay.from(date));
            if (holiday == null) {
                assertTrue(greetings.next(date).isEmpty(), date.toString());
                return;
            }
            var texts = new HashSet<String>();
            var first = greetings.next(date).orElseThrow(() -> new AssertionError(date + " " + holiday));
            int count = holiday.equals("平安夜") ? 3 : 2;
            for (int i = 0; i < count; i++) {
                var greeting = i == 0 ? first : greetings.next(date).orElseThrow();
                assertTrue(greeting.text().contains(holiday), date + " " + greeting.text());
                assertTrue(texts.add(greeting.text()), date.toString());
                boolean quiet = holiday.equals("清明");
                assertEquals(quiet ? AnimationType.TAP : AnimationType.HAPPY, greeting.animation());
                if (quiet) assertFalse(greeting.text().contains("快乐"));
            }
            assertEquals(first, greetings.next(date).orElseThrow());
        });
    }

    @Test
    void newYearsEveCanBeTheThirtiethOrTheTwentyNinthAndTermsCanMove() {
        var greetings = new HolidayGreetings();
        for (var eve : new LocalDate[]{LocalDate.of(2024, 2, 9), LocalDate.of(2027, 2, 5)}) {
            assertTrue(greetings.next(eve.minusDays(1)).isEmpty());
            assertTrue(greetings.next(eve).orElseThrow().text().contains("除夕"));
            assertTrue(greetings.next(eve.plusDays(1)).orElseThrow().text().contains("春节"));
            assertTrue(greetings.next(eve.plusDays(2)).isEmpty());
            assertTrue(greetings.next(eve.plusDays(15)).orElseThrow().text().contains("元宵"));
        }
        assertTrue(greetings.next(LocalDate.of(2027, 4, 4)).isEmpty());
        assertTrue(greetings.next(LocalDate.of(2027, 4, 5)).orElseThrow().text().contains("清明"));
        assertTrue(greetings.next(LocalDate.of(2027, 12, 22)).orElseThrow().text().contains("冬至"));
        assertTrue(greetings.next(LocalDate.of(2028, 6, 27)).isEmpty(), "闰五月初五");
    }

    @Test
    void octoberFirstHasNoFixedGreetingButStillCelebratesMidAutumn() {
        var greetings = new HolidayGreetings();
        assertTrue(greetings.next(LocalDate.of(2028, 10, 1)).isEmpty());
        var date = LocalDate.of(2020, 10, 1);
        var first = greetings.next(date).orElseThrow();
        var second = greetings.next(date).orElseThrow();
        assertTrue(first.text().contains("中秋") && second.text().contains("中秋"));
        assertNotEquals(first.text(), second.text());
        assertEquals(first, greetings.next(date).orElseThrow());
    }

    @Test
    void labaAndNewYearsDayAlternateUntilBothSetsHavePlayed() {
        // https://www.hko.gov.hk/tc/gts/time/calendar/pdf/files/2012.pdf
        var date = LocalDate.of(2012, 1, 1);
        var greetings = new HolidayGreetings();
        var texts = new HashSet<String>();
        for (int i = 0; i < 4; i++) {
            String line = greetings.next(date).orElseThrow().text();
            assertTrue(line.contains(i % 2 == 0 ? "腊八" : "元旦"));
            assertTrue(texts.add(line));
        }
        assertEquals(new HolidayGreetings().next(date), greetings.next(date));
    }

    @Test
    void changingDateRestartsTheRotationIncludingAcrossYears() {
        var greetings = new HolidayGreetings();
        var eve = LocalDate.of(2026, 12, 24);
        var first = greetings.next(eve).orElseThrow();
        assertEquals(first, new HolidayGreetings().next(eve).orElseThrow());
        assertEquals(first, greetings.next(eve.plusYears(1)).orElseThrow());
        assertTrue(greetings.next(eve.plusDays(1)).orElseThrow().text().contains("圣诞"));
        assertTrue(greetings.next(eve.plusDays(2)).isEmpty());
        assertTrue(greetings.next(LocalDate.of(2026, 12, 31)).orElseThrow().text().contains("跨年夜"));
        assertTrue(greetings.next(LocalDate.of(2027, 1, 1)).orElseThrow().text().contains("元旦"));
    }
}
