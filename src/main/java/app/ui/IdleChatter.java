package app.ui;

import javax.swing.Timer;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Single-shot Swing timer. All lifecycle calls and the availability check run on the EDT. */
final class IdleChatter implements AutoCloseable {
    private static final String[] LINES = {
            "无人机整备完毕。离出发还有多长时间？我看看能不能补个觉......",
            "博士，你这次体检的指标怎么回事？什么，觉得最近很虚弱，怕自己时日无多？！报告是假的？逗我玩？华法琳！",
            "烧烤味饼干，来一片？",
            "罗德岛干员过生日均有机会获得采购部免单券，你也不例外！来这里摇奖，免单券就在特等奖等着你！",
            "全体无人机，挂钩释放，功率解锁，钩住博士的兜帽——起飞!",
            "别急，我还在算呢。"
    };

    private static final int MIN_DELAY_MILLIS = (int) Duration.ofMinutes(8).toMillis();
    private static final int MAX_DELAY_MILLIS = (int) Duration.ofMinutes(18).toMillis();
    private static final long MIN_IDLE_MILLIS = Duration.ofMinutes(5).toMillis();

    private final BooleanSupplier available;
    private final Consumer<String> say;
    private final LongSupplier millis;
    private final Timer timer;
    private long lastActivity;
    private boolean started;
    private boolean closed;

    IdleChatter(BooleanSupplier available, Consumer<String> say) {
        this(available, say, System::currentTimeMillis, new Timer(0, null));
    }

    IdleChatter(BooleanSupplier available, Consumer<String> say, LongSupplier millis, Timer timer) {
        this.available = available;
        this.say = say;
        this.millis = millis;
        this.timer = timer;
        timer.setRepeats(false);
        timer.addActionListener(event -> tick());
    }

    void start() {
        if (closed) return;
        started = true;
        restart();
    }

    void activity() {
        lastActivity = millis.getAsLong();
    }

    void restart() {
        activity();
        schedule();
    }

    private void schedule() {
        if (!started || closed) return;
        int delay = ThreadLocalRandom.current().nextInt(MIN_DELAY_MILLIS, MAX_DELAY_MILLIS + 1);
        timer.setInitialDelay(delay);
        timer.restart();
    }

    private void tick() {
        if (!started || closed) return;
        try {
            if (millis.getAsLong() - lastActivity >= MIN_IDLE_MILLIS && available.getAsBoolean()) {
                say.accept(LINES[ThreadLocalRandom.current().nextInt(LINES.length)]);
            }
        } finally {
            schedule();
        }
    }

    @Override public void close() {
        closed = true;
        timer.stop();
    }
}
