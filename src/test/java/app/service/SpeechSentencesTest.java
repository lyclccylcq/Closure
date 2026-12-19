package app.service;

import app.chat.model.AssistantReply;
import app.voice.model.SpeechEmotion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpeechSentencesTest {
    @Test void shortMessagesAndUnsafeBoundariesRemainWhole() {
        for (var text : List.of("第一句。第二句？第三句！", "没有标点".repeat(39),
                "版本 3.10.12 与 4.0.1，样例值为 12.35".repeat(4),
                "这次需要完整讲清的内容".repeat(6) + "。好了！", "短句。".repeat(1000))) {
            assertEquals(List.of(text), SpeechSentences.plan(text));
        }
    }

    @Test void onlyClearEnglishBreaksAreUsedNearAbbreviationsAndDecimals() {
        String sentence = "For version 3.10.1, Dr. Wu has a fresh sample.";
        String text = sentence + " Compare the last two rows before changing anything.";
        var groups = SpeechSentences.plan(text);
        assertEquals(sentence, groups.getFirst());
        assertEquals(text, String.join("", groups));
    }

    @Test void groupedPunctuationAndClosingQuotesStayTogetherWithoutLosingText() {
        String lead = "第一处已经找到，先看这句“下标还能往右移吗？！”";
        String body = "接下来的说明很长，要从完整的语句处断开，避免半句话听不清楚。\n";
        String text = lead + body.repeat(12);
        var groups = SpeechSentences.plan(text);
        assertEquals(lead, groups.getFirst());
        assertEquals(4, groups.size());
        assertEquals(text, String.join("", groups));
        assertTrue(groups.stream().noneMatch(String::isBlank));
        assertTrue(groups.stream().skip(1).noneMatch(part -> part.startsWith("！”") || part.startsWith("”")));
    }

    @Test void countsWholeCodePointsAndKeepsDisplayAndSummaryIndependent() {
        String first = "小车🚆".repeat(3) + "。";
        String extra = "先别忘了终点。";
        String speech = first + extra + "验证后再检查第二处。".repeat(5);
        String display = "完整说明和代码。".repeat(50);
        var reply = new AssistantReply(display, speech, SpeechEmotion.NEUTRAL);
        var chunks = SpeechSentences.plan(reply.getSpeechText());
        assertEquals(first + extra, chunks.getFirst());
        assertEquals(speech, String.join("", chunks));
        assertEquals(display, reply.getDisplayText());
        assertTrue(chunks.stream().noneMatch(part -> part.contains("完整说明")));
    }
}
