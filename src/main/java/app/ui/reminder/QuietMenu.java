package app.ui.reminder;

import app.reminder.QuietHours;
import app.reminder.QuietHours.Delivery;
import app.reminder.QuietHours.Kind;

import javax.swing.*;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Locale;

/** Fixed components so keyboard navigation and the pet menu theme survive every refresh. */
public final class QuietMenu extends JMenu {
    private final QuietHours quiet;
    private final Runnable changed;
    private final JCheckBoxMenuItem sense = new JCheckBoxMenuItem("暂离时安静");
    private final JMenuItem next = new JMenuItem();
    private final JMenuItem clear = new JMenuItem("清空暂离提醒");
    private final JMenuItem resume = new JMenuItem("恢复日常");
    private final EnumMap<Kind,JMenu> schedules = new EnumMap<>(Kind.class);
    private final EnumMap<Kind,EnumMap<Delivery,JCheckBoxMenuItem>> choices = new EnumMap<>(Kind.class);

    public QuietMenu(QuietHours quiet, Runnable changed, java.util.function.Consumer<Boolean> monitor,
                     Runnable readNext, Runnable clearReminders) {
        this.quiet = quiet;
        this.changed = changed;
        setName("pet-quiet");
        action(resume, "resume", quiet::resume);
        action(new JMenuItem("专注 25 分钟"), "25", () -> quiet.focus(Duration.ofMinutes(25)));
        action(new JMenuItem("专注 1 小时"), "60", () -> quiet.focus(Duration.ofHours(1)));
        action(new JMenuItem("持续至手动恢复"), "manual", quiet::untilResumed);
        addSeparator();
        var heading = new JMenuItem("免打扰期间的提醒");
        heading.setEnabled(false);
        add(heading);
        for (Kind kind : Kind.values()) addSchedule(kind);
        addSeparator();
        sense.setName("pet-quiet-sense");
        sense.setToolTipText("跟随系统休眠、屏幕休眠和用户切换。不会读取屏幕内容。");
        sense.addActionListener(event -> monitor.accept(sense.isSelected()));
        add(sense);
        next.setName("pet-quiet-read");
        next.addActionListener(event -> readNext.run());
        add(next);
        clear.setName("pet-quiet-clear");
        clear.addActionListener(event -> clearReminders.run());
        add(clear);
        showAway(false, true, 0, false);
        refresh();
    }

    private void action(JMenuItem item, String name, Runnable apply) {
        item.setName("pet-quiet-" + name);
        item.addActionListener(e -> {
            apply.run();
            refresh();
            changed.run();
        });
        add(item);
    }

    private void addSchedule(Kind kind) {
        var list = new JMenu();
        list.setName("pet-quiet-" + kind.name().toLowerCase(Locale.ROOT));
        schedules.put(kind, list);
        var group = new ButtonGroup();
        var items = new EnumMap<Delivery,JCheckBoxMenuItem>(Delivery.class);
        choices.put(kind, items);
        for (Delivery delivery : Delivery.values()) {
            var item = new JCheckBoxMenuItem(label(delivery));
            item.setName(list.getName() + "-" + delivery.name().toLowerCase(Locale.ROOT));
            item.addActionListener(e -> {
                quiet.choose(kind, delivery);
                refresh();
                changed.run();
            });
            items.put(delivery, item);
            group.add(item);
            list.add(item);
        }
        add(list);
    }

    private static String label(Delivery delivery) {
        return switch (delivery) {
            case NORMAL -> "按原设置提醒";
            case TEXT -> "只显示文字";
            case SKIP -> "跳过，不补发";
        };
    }

    public void showAway(boolean enabled, boolean supported, int count, boolean reading) {
        sense.setSelected(enabled);
        sense.setEnabled(supported);
        sense.setText(!supported ? "暂离感知不可用" : quiet.away() ? "暂离时安静 · 暂离中" : "暂离时安静");
        next.setText("查看暂离提醒（" + count + "）");
        next.setEnabled(count > 0 && !quiet.away());
        clear.setVisible(count > 0 || reading);
    }

    public void refresh() {
        var setting = quiet.settings();
        long until = setting.until();
        String state = until == 0 ? "" : until == QuietHours.UNTIL_RESUMED ? " · 已开启"
                : " · 至 " + Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"));
        setText("免打扰" + (quiet.away() ? " · 暂离中" : state));
        resume.setEnabled(until != 0);
        for (Kind kind : Kind.values()) {
            String name = switch (kind) {
                case COURSE -> "课程";
                case DEADLINE -> "截止时间";
                case EVENT -> "今日事件";
            };
            Delivery delivery = setting.choice(kind);
            schedules.get(kind).setText(name + " · " + label(delivery));
            choices.get(kind).get(delivery).setSelected(true);
        }
    }
}
