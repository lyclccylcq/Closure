package app.reminder;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScheduleTextTest {
    @Test
    void quotesProtectSeparatorsAndKeepEscapesAndTrailingColumns() {
        assertEquals(List.of("a", "b,\"c\";d", "", ""), ScheduleText.split("a|\"b,\"\"c\"\";d\"||"));
        assertEquals(List.of("a", "b,c,d", "e"), ScheduleText.split("a\t\"b,c,d\"\te"));
        assertEquals(List.of(""), ScheduleText.split(""));
    }

    @Test
    void standardDelimitersTakePriorityAndTiesFollowTheImportOrder() {
        assertEquals(List.of("a，b，c", "d"), ScheduleText.split("a，b，c|d"));
        assertEquals(List.of("a", "b;c"), ScheduleText.split("a,b;c"));
        assertEquals(List.of("a", "b；c"), ScheduleText.split("a，b；c"));
        assertEquals(List.of("a", "b，c", "d"), ScheduleText.split("a；b，c；d"));
    }
}
