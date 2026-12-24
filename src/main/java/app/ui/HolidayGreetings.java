package app.ui;

import app.character.animation.AnimationType;
import com.nlf.calendar.Solar;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One rotation per pet window. Only confirmed desktop taps advance the greeting. */
final class HolidayGreetings {
    record Greeting(String text, AnimationType animation) {}

    private static final Map<MonthDay, List<String>> FIXED = Map.of(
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

    // Names are the festival and solar term keys returned by lunar-java.
    private static final Map<String, List<String>> TRADITIONAL = Map.ofEntries(
            Map.entry("除夕", List.of(
                    "除夕啦，博士！年夜饭就等你来开席了。",
                    "博士，除夕夜我陪你守岁。来，分你一半瓜子！")),
            Map.entry("春节", List.of(
                    "博士，春节快乐！工程部的第一个红包归你啦。",
                    "春节好，博士！新的一年，愿你每次出勤都平安归来。")),
            Map.entry("元宵节", List.of(
                    "元宵节快乐！博士，猜对灯谜就送你这盏小兔灯。",
                    "博士，元宵节快乐！汤圆里那颗最大的，给你。")),
            Map.entry("龙头节", List.of(
                    "二月二，龙抬头！博士，今天也讨个好彩头吧。",
                    "龙抬头啦，博士！抬头看，天上那条龙是我的风筝！")),
            Map.entry("清明", List.of(
                    "博士，清明风轻。想念的人，咱们一起记着。",
                    "清明了，博士。带上这束花，我陪你走一段吧。")),
            Map.entry("端午节", List.of(
                    "端午安康，博士！这条五彩绳是我亲手编的。",
                    "博士，端午安康！甜粽咸粽都给你留了。")),
            Map.entry("七夕节", List.of(
                    "七夕快乐，博士！今晚的观星台，给你留了个位置。",
                    "博士，七夕快乐！要是鹊桥检修，就坐我的无人机吧。")),
            Map.entry("中秋节", List.of(
                    "中秋快乐，博士！月饼一人一半，蛋黄都给你。",
                    "博士，中秋快乐！来甲板看月亮吧，茶刚泡好。")),
            Map.entry("重阳节", List.of(
                    "重阳安康，博士！登高去吧，我背工具，你带菊花茶。",
                    "博士，重阳安康！一起去给家里打个电话吧。")),
            Map.entry("冬至", List.of(
                    "冬至到了，博士！饺子和汤圆，你想先吃哪碗？",
                    "博士，冬至安好。今晚的灯，我给你多留一会儿。")),
            Map.entry("腊八节", List.of(
                    "腊八快乐，博士！这碗粥里，我给你多加了两颗枣。",
                    "博士，腊八粥熬好啦！喝完这碗，咱们一起盼过年。"))
    );

    private LocalDate lastDate;
    private List<Greeting> today = List.of();
    private int nextIndex;

    Optional<Greeting> next(LocalDate date) {
        if (!date.equals(lastDate)) {
            today = greetingsOn(date);
            lastDate = date;
            nextIndex = 0;
        }
        if (today.isEmpty()) return Optional.empty();
        Greeting greeting = today.get(nextIndex);
        nextIndex = (nextIndex + 1) % today.size();
        return Optional.of(greeting);
    }

    private static List<Greeting> greetingsOn(LocalDate date) {
        // Use the pet's local calendar day directly, without another time-zone conversion.
        var lunar = Solar.fromYmd(date.getYear(), date.getMonthValue(), date.getDayOfMonth()).getLunar();
        var names = new ArrayList<>(lunar.getFestivals());
        names.add(lunar.getJieQi());
        var traditional = new ArrayList<Greeting>();
        for (String name : names) {
            var animation = "清明".equals(name) ? AnimationType.TAP : AnimationType.HAPPY;
            for (String line : TRADITIONAL.getOrDefault(name, List.of())) {
                traditional.add(new Greeting(line, animation));
            }
        }

        var fixed = FIXED.getOrDefault(MonthDay.from(date), List.of());
        if (fixed.isEmpty()) return traditional;
        // On shared dates, the second tap should already reach the other festival.
        var combined = new ArrayList<Greeting>();
        for (int i = 0; i < Math.max(traditional.size(), fixed.size()); i++) {
            if (i < traditional.size()) combined.add(traditional.get(i));
            if (i < fixed.size()) combined.add(new Greeting(fixed.get(i), AnimationType.HAPPY));
        }
        return combined;
    }
}
