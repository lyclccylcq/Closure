package app.ui;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One rotation per pet window. Only confirmed desktop taps advance the greeting. */
final class HolidayGreetings {
    private static final Map<MonthDay, List<String>> LINES = Map.of(
            MonthDay.of(1, 1), List.of(
                    "元旦快乐，博士！新年第一张维修单，给你免单啦。",
                    "博士，元旦快乐！今年的愿望清单，给工程部留一格吧。"),
            MonthDay.of(5, 1), List.of(
                    "劳动节快乐，博士！今天值班的是无人机，放心去玩吧。",
                    "博士，劳动节快乐！工具箱我锁上了，你也该歇歇啦。"),
            MonthDay.of(6, 1), List.of(
                    "儿童节快乐！博士，来比一场遥控小车吗？",
                    "博士，儿童节快乐！给小朋友们做的玩具，也给你留了一份。"),
            MonthDay.of(10, 1), List.of(
                    "国庆快乐，博士！相机充好电了，出发吧！",
                    "博士，国庆快乐！假期拍到的好风景，记得分我看看。"),
            MonthDay.of(10, 31), List.of(
                    "万圣夜快乐，博士！不给糖，我就把门铃改成狼嚎啦。",
                    "博士，万圣夜快乐！那只会飞的南瓜？嘘，别拆穿我的无人机。"),
            MonthDay.of(12, 24), List.of(
                    "博士，平安夜快乐！苹果给你，今晚的加班单我可不批。",
                    "平安夜快乐，博士！听见铃铛了吗？送礼物的无人机到啦。",
                    "博士，平安夜快乐。工程部给你留了盏灯，晚点回来也没关系。"),
            MonthDay.of(12, 25), List.of(
                    "圣诞快乐，博士！树下那个还在滴滴响的盒子是给你的。",
                    "博士，圣诞快乐！拆礼物要用的螺丝刀，我也包进去了！"),
            MonthDay.of(12, 31), List.of(
                    "跨年夜快乐，博士！倒数到零的时候，记得许愿哦。",
                    "博士，跨年夜快乐！今年辛苦啦，明年也一起守着罗德岛吧。")
    );

    private LocalDate lastDate;
    private int nextIndex;

    Optional<String> next(LocalDate date) {
        if (!date.equals(lastDate)) {
            lastDate = date;
            nextIndex = 0;
        }
        var lines = LINES.get(MonthDay.from(date));
        if (lines == null) return Optional.empty();
        String line = lines.get(nextIndex);
        nextIndex = (nextIndex + 1) % lines.size();
        return Optional.of(line);
    }
}
