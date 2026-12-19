package app.service;

import app.ai.AiChatMessage;
import app.memory.ContextBuilder;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatCadenceTest {
    private static List<AiChatMessage> thread(String... replies) {
        var selected = new ArrayList<AiChatMessage>();
        selected.add(AiChatMessage.system("既有指令。"));
        for (String reply : replies) {
            selected.add(AiChatMessage.user("博士，重复的用户输入。"));
            selected.add(AiChatMessage.assistant(reply));
        }
        selected.add(AiChatMessage.user("这次请保留我的称呼。"));
        return selected;
    }

    @Test void detectsShortAddressesAndClosingsWithoutCopyingTheirText() {
        for (var pair : List.of(
                List.of("雨燕，我找到了两个。", "雨燕！新的结果也出来了。"),
                List.of("Sunny, one more.", "sunny, all set."),
                List.of("第一句说完了。工程部包了！", "第二件也办好了，工程部包了。"))) {
            var selected = thread(pair.toArray(String[]::new));
            var before = List.copyOf(selected);
            ChatCadence.guide(selected, Integer.MAX_VALUE);
            assertEquals("既有指令。" + ChatCadence.HINT, selected.getFirst().getContent());
            assertEquals(before.subList(1, before.size()), selected.subList(1, selected.size()));
            assertTrue(ChatCadence.HINT.contains("用户指定"));
            for (String word : List.of("雨燕", "Sunny", "工程部包了", "博士"))
                assertFalse(ChatCadence.HINT.contains(word));
        }
    }

    @Test void earlierPatternsUserMessagesCodeAndNumbersDoNotTriggerAStyleHint() {
        for (var selected : List.of(
                thread(), thread("博士，第一次。"),
                thread("博士，先看日志。", "博士，查看分支。", "单独一次。"),
                thread("先看日志。", "接下来找第二项。"),
                thread("2026，数据一。", "2026，数据二。"),
                thread("博士，这段代码。```x```", "博士，检查。"),
                thread("结论：甲。", "结论：乙。"),
                thread("> 博士，引用一。", "> 博士，引用二。"))) {
            var before = List.copyOf(selected);
            ChatCadence.guide(selected, Integer.MAX_VALUE);
            assertEquals(before, selected);
        }
    }

    @Test void blankLinesDoNotBecomeAClosingButShortIndentedClosingsStillCount() {
        String blank = "\n".repeat(20_000);
        var unrelated = thread("A" + blank + "1", "B" + blank + "2");
        ChatCadence.guide(unrelated, Integer.MAX_VALUE);
        assertEquals("既有指令。", unrelated.getFirst().getContent());

        var repeated = thread("第一版已好。\n  交给我吧！", "第二版好了。\n　交给我吧。");
        ChatCadence.guide(repeated, Integer.MAX_VALUE);
        assertTrue(repeated.getFirst().getContent().endsWith(ChatCadence.HINT));
    }

    @Test void optionalHintMustFitWithoutDisplacingHistoryOrTheCurrentInput() {
        var selected = thread("阿梨，出发吧。", "阿梨，先歇歇。");
        int base = ContextBuilder.total(selected);
        int cost = ChatCadence.HINT.getBytes(StandardCharsets.UTF_8).length;
        ChatCadence.guide(selected, cost - 1);
        assertEquals(base, ContextBuilder.total(selected));
        ChatCadence.guide(selected, cost);
        assertEquals(base + cost, ContextBuilder.total(selected));
        assertEquals("这次请保留我的称呼。", selected.getLast().getContent());
    }
}
