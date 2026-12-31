package app.ui;

import app.character.animation.AnimationController;
import app.character.CharacterController;
import app.character.CharacterState;
import app.character.DesktopRoamingController;
import app.character.animation.AnimationType;
import app.platform.ResumeAssistant;
import app.reminder.AiEventReminderTextGenerator;
import app.reminder.CourseScheduleEntry;
import app.reminder.CourseScheduleReminder;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminder;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;
import app.reminder.EventReminderTextGenerator;
import app.reminder.TodayReminderTime;
import app.reminder.WorkBreakReminder;
import app.reminder.CourseReminderType;
import app.reminder.QuietHours;
import app.reminder.AwayReminders;
import app.ui.reminder.AwayMonitor;
import app.service.ChatSpeechController.DesktopSpeech;
import app.ui.reminder.QuietMenu;
import app.service.ChatSpeechController;
import app.service.SpeechLifecycleListener;
import app.ui.chat.WorkbenchWindow;
import app.ui.coach.CoachWindow;
import app.ui.pet.PetAnimationPanel;
import app.ui.pet.PetMenuTheme;
import app.ui.pet.TranslucentWindowPainter;
import app.ui.quick.PetSpeechBubbleWindow;
import app.ui.account.PetAccountMenus;
import app.billing.BalanceService;
import app.billing.BalanceException;
import app.ui.reminder.CourseScheduleWindow;
import app.ui.reminder.TimedReminderWindow;
import app.util.AvatarLoader;
import app.voice.GptSovitsServerProcess;
import app.weather.WeatherGreetingService;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * PetWindow 表示桌面上的桌宠窗口。
 * 它负责：
 * 1. 显示桌宠模型
 * 2. 让桌宠窗口保持无边框、透明背景
 * 3. 让桌宠可以被鼠标拖动
 * 4. 右键显示菜单
 * 5. 双击模型或右键打开 Lambda，窗口隐藏后回到桌面。
 */
public class PetWindow extends JFrame {

    private final TranslucentWindowPainter windowPainter = new TranslucentWindowPainter();
    private final PetStartup startup = new PetStartup();
    private final HolidayGreetings holidayGreetings = new HolidayGreetings();
    private Supplier<LocalDate> interactionDate = LocalDate::now;
    private final boolean startupSmoke;
    private boolean waitingForSpeech;
    private boolean pendingWorkbenchOpen;
    private long bufferedPaintCount;

    public CompletableFuture<Void> firstPaint() {
        return startup.firstPaint();
    }

    @Override
    public void paint(Graphics graphics) {
        if (isOpaque() || windowPainter == null || getWidth() <= 0 || getHeight() <= 0
                || !(graphics instanceof Graphics2D destination)) {
            super.paint(graphics);
        } else {
            // Compose the transparent window and its children before presenting the frame.
            windowPainter.paint(destination, getWidth(), getHeight(), super::paint);
            bufferedPaintCount++;
        }
        if (startup != null && isShowing() && getWidth() > 0 && getHeight() > 0) startup.painted();
    }

    /**
     * 动态模型显示大小。
     */
    private static final int MODEL_SIZE = 200;
    private static final int DRAG_FACING_THRESHOLD = 4;

    /**
     * 模型打开后默认放在屏幕右侧靠上位置。
     */
    private static final int MODEL_RIGHT_MARGIN = 96;
    private static final int MODEL_TOP_MARGIN = 80;

    /**
     * 默认工作提醒间隔。
     * 用户可以在定时提醒窗口里改成 5 分钟到 2 小时。
     */
    private static final Duration WORK_REMINDER_INTERVAL = Duration.ofHours(2);

    /**
     * 单击模型时随机显示的短互动对白。
     */
    private static final String[] INTERACTION_BUBBLE_LINES = {
            "叫我？工程部刚好还没断电。",
            "别戳啦，我在呢。",
            "博士，有事就说，维修费可以之后再算。",
            "这台终端又响了？你最好不是来催工期的。",
            "我正在假装很忙，配合一下。",
            "补觉申请还没批下来，所以我还在线。"
    };

    /**
     * 桌宠闲置时偶尔自己冒出来的短对白。
     * 这些台词会显示气泡，并在桌面空闲时偶尔触发语音。
     */
    private static final String[] IDLE_CHATTER_LINES = {
            "无人机整备完毕。离出发还有多长时间？我看看能不能补个觉......",
            "博士，你这次体检的指标怎么回事？什么，觉得最近很虚弱，怕自己时日无多？！报告是假的？逗我玩？华法琳！",
            "烧烤味饼干，来一片？",
            "罗德岛干员过生日均有机会获得采购部免单券，你也不例外！来这里摇奖，免单券就在特等奖等着你！",
            "全体无人机，挂钩释放，功率解锁，钩住博士的兜帽——起飞!",
            "别急，我还在算呢。"
    };

    private static final int IDLE_CHATTER_MIN_DELAY_MILLIS = (int) Duration.ofMinutes(8).toMillis();
    private static final int IDLE_CHATTER_MAX_DELAY_MILLIS = (int) Duration.ofMinutes(18).toMillis();
    private static final long IDLE_CHATTER_MIN_IDLE_MILLIS = Duration.ofMinutes(5).toMillis();
    private static final int CAPTION_TAIL_MILLIS = 400;

    /**
     * 桌宠图片路径。
     * 注意：
     * 这个图片不再作为程序启动后的第一屏，
     * 只在模型帧缺失时作为兜底图显示。
     */
    private static final String PET_IMAGE_PATH = "/images/closure-logo.png";

    // 双击和菜单共用同一个延迟创建的 Lambda 窗口。
    private WorkbenchWindow workbenchWindow;
    private CoachWindow coach;
    private final Supplier<WorkbenchWindow> workbenchFactory;
    private boolean workbenchDocked;
    private boolean disposing;
    private Runnable releaseWorkbenchFrames = () -> { };
    private JMenuItem returnToDesktopItem;

    /**
     * 桌宠和 Lambda 共用的自动朗读控制器。
     * 这样戳一戳气泡和 AI 回复不会叠在一起播放。
     */
    private ChatSpeechController speechController;
    private final JCheckBoxMenuItem muteItem = new JCheckBoxMenuItem("静音模式");
    private final PetStartup.MuteSetting muteSetting = new PetStartup.MuteSetting(
            Path.of(System.getProperty("user.home"), ".closure", "speech-muted"));

    /**
     * 如果本地配置开启了自动启动，这里保存桌宠拉起的 GPT-SoVITS 进程。
     */
    private CompletableFuture<Optional<GptSovitsServerProcess>> voiceServerProcessFuture;

    /**
     * 启动时按时间和天气生成问候。
     */
    private CompletableFuture<String> startupWeatherGreetingFuture;
    private final QuietHours quiet = new QuietHours(java.time.Clock.systemDefaultZone());
    private final PetStartup.QuietSetting quietSetting = new PetStartup.QuietSetting(
            Path.of(System.getProperty("user.home"), ".closure", "desktop-quiet"));
    private QuietMenu quietMenu;
    private boolean quietApplied, automaticBubble, awayApplied, showingAwayReminder;
    private final PetStartup.AwaySetting awaySetting = new PetStartup.AwaySetting(
            Path.of(System.getProperty("user.home"), ".closure", "desktop-away"));
    private final AwayMonitor awayMonitor = new AwayMonitor(this::presenceChanged);
    private final AwayReminders awayReminders = new AwayReminders(java.time.Clock.systemDefaultZone());
    private boolean awaySupported = true;
    private Instant leftAt;
    private int unreadAway;
    private ChatSpeechController.SpeechSession desktopSpeech;
    private CompletableFuture<Void> automaticAnnouncement;
    private java.util.function.BooleanSupplier greetingTicket = quiet.ticket();

    /**
     * 贴在桌宠旁边的点击互动对白气泡。
     * 它不负责聊天输入，只显示可露希尔自己的短台词。
     */
    private PetSpeechBubbleWindow speechBubbleWindow;
    private Timer captionTimer;
    private final Supplier<BalanceService> accountConnections;
    private PetAccountMenus accountMenus;
    private app.resetwatch.ResetWatch resetWatch;
    private app.ui.resetwatch.ResetWatchWindow resetWatchWindow;
    private CompletableFuture<app.billing.BalanceReport> workbenchAccountRequest;

    /**
     * 后台工作提醒计时器。
     */
    private WorkBreakReminder workBreakReminder;

    /**
     * 课程表本地保存和后台提醒。
     */
    private CourseScheduleRepository courseScheduleRepository;
    private CourseScheduleReminder courseScheduleReminder;
    private EventReminderRepository eventReminderRepository;
    private EventReminder eventReminder;
    private EventReminderTextGenerator eventReminderTextGenerator;

    /**
     * 定时提醒窗口。
     */
    private TimedReminderWindow timedReminderWindow;

    /**
     * 课程表上传和查看窗口。
     */
    private CourseScheduleWindow courseScheduleWindow;

    /**
     * 动态桌宠组件。
     * 如果当前没有加载 PNG 帧动画，它会显示兜底图片。
     */
    private PetAnimationPanel petAnimationPanel;
    private AnimationController animationController;
    private CharacterController characterController;

    /**
     * 桌宠组件共用的鼠标监听器。
     * 模型组件使用它处理拖拽、右键菜单和双击进入 Lambda。
     */
    private MouseAdapter petMouseAdapter;

    /**
     * 单击互动延迟计时器。
     * 区分单击互动或求助和双击进入 Lambda。
     */
    private Timer interactionClickTimer;

    /**
     * 桌面闲置随机对白计时器。
     */
    private Timer idleChatterTimer;
    private Timer idleSleepTimer;
    private Timer roamingTimer;
    private DesktopRoamingController roamingController;
    private boolean petMousePressed;
    private boolean leftPointerDown;
    private boolean dragOccurred;
    private int dragFacingAnchorX;
    private Point lastDragScreenPoint;
    private long lastDragNanos;
    private long lastDesktopActivityMillis;

    /**
     * 记录鼠标按下时的位置。
     * 用于计算拖动桌宠时窗口应该移动到哪里。
     */
    private Point mousePressedPoint;

    /**
     * 记录鼠标按下时的屏幕位置。
     * 用来区分“点击打开模型”和“拖动移动窗口”。
     */
    private Point mousePressedScreenPoint;

    private JPopupMenu popupMenu;
    private JCheckBoxMenuItem autonomousWalkAction;

    /**
     * 构造方法：创建桌宠窗口。
     */
    public PetWindow() {
        this(false, null, null, null);
    }

    /** Creates the real window/model without starting services, audio or user reminders. */
    public static PetWindow startupSmokeWindow() {
        return new PetWindow(true, null, null, null);
    }

    public static PetWindow startupSmokeWindow(Supplier<WorkbenchWindow> workbenches) {
        return new PetWindow(true, java.util.Objects.requireNonNull(workbenches), null, null);
    }

    /** Offline menu fixture: the supplied connection is synthetic and never resolved from user settings. */
    public static PetWindow startupSmokeWindow(Supplier<WorkbenchWindow> workbenches, BalanceService accounts) {
        return new PetWindow(true, java.util.Objects.requireNonNull(workbenches), java.util.Objects.requireNonNull(accounts), null);
    }

    /** Offline fixture with synthetic monitoring, using the production menu and notice bridge. */
    public static PetWindow startupSmokeWindow(Supplier<WorkbenchWindow> workbenches, BalanceService accounts, app.resetwatch.ResetWatch watch) {
        return new PetWindow(true, workbenches, accounts, java.util.Objects.requireNonNull(watch));
    }

    private PetWindow(boolean startupSmoke, Supplier<WorkbenchWindow> workbenches, BalanceService accounts, app.resetwatch.ResetWatch watch) {
        this.startupSmoke = startupSmoke;
        resetWatch = watch;
        accountConnections = accounts != null ? () -> accounts : startupSmoke
                ? () -> () -> CompletableFuture.failedFuture(new BalanceException("离线预览不查询账户。"))
                : BalanceService::fromEnvironment;
        UiFonts.applySwingDefaults();
        workbenchFactory = workbenches == null ? (startupSmoke ? WorkbenchWindow::startupSmokeWindow : () -> new WorkbenchWindow(speechController, characterController)) : workbenches;

        // 初始化窗口基本属性
        initWindow();

        // 初始化桌宠鼠标事件
        initPetMouseAdapter();

        openPetModel();
        if (!startupSmoke || workbenches != null) initPopupMenu();
        if (startupSmoke) {
            if (resetWatch != null) initResetWatch();
            return;
        }

        waitingForSpeech = true;
        startup.afterPaint(this::startDesktopServices);
    }

    private void startDesktopServices() {
        // Read the quiet choice before a greeting, a due reminder or autonomous walking can start.
        startup.prepare(awaySetting::read, this::readQuietSettings, ignored -> {}, () -> {
            readQuietSettings(false);
            showSpeechBubble("未能读取暂离设置，本次不监听休眠。");
        });
    }

    private void readQuietSettings(boolean monitor) {
        startup.prepare(quietSetting::read, saved -> startWithQuietSettings(saved,monitor), ignored -> {}, () -> {
            startWithQuietSettings(QuietHours.Settings.defaults().withUntil(QuietHours.UNTIL_RESUMED),monitor);
            showSpeechBubble("免打扰设置读取失败，已暂停日常提醒。可在右键菜单恢复。");
        });
    }

    private void startWithQuietSettings(QuietHours.Settings saved, boolean monitor) {
        quiet.restore(saved);
        if (monitor) awaySupported = awayMonitor.start();
        applyQuiet();
        quietMenu.setEnabled(true);
        initWorkBreakReminder();
        startup.prepare(muteSetting::read, this::prepareSpeech, ignored -> {}, () -> {
            prepareSpeech(true);
            showSpeechBubble("静音设置读取失败，已暂停语音。可在右键菜单恢复。");
        });
        greetingTicket = quiet.ticket();
        if (greetingTicket.getAsBoolean()) {
            startupWeatherGreetingFuture = CompletableFuture.supplyAsync(WeatherGreetingService::fromEnvironment)
                    .thenCompose(WeatherGreetingService::startupGreeting);
        }
        startup.prepare(PetStartup.Reminders::load, this::startReminders, ignored -> {},
                () -> System.err.println("日程服务启动失败。"));
        initIdleChatterTimer();
        startIdleSleepTimer();
        startRoamingTimer();
        startWorkBreakReminder();
        startIdleChatterTimer();
    }

    private void startReminders(PetStartup.Reminders saved) {
        courseScheduleRepository = saved.courses();
        courseScheduleReminder = CourseScheduleReminder.timed(saved.schedule(), this::showCourseScheduleReminder);
        eventReminderRepository = saved.events();
        eventReminder = new EventReminder(saved.today(), this::showEventReminder);
        courseScheduleReminder.start();
        eventReminder.start();
    }

    /**
     * 初始化桌宠窗口。
     */
    private void initWindow() {
        /*
         * 去掉窗口边框。
         *
         * JFrame 默认有标题栏和边框，
         * 桌宠不需要这些东西。
         */
        setUndecorated(true);

        /*
         * 让桌宠窗口默认保持在最前面。
         *
         * 这样桌宠不会轻易被其他窗口挡住。
         */
        setAlwaysOnTop(true);

        /*
         * 设置透明背景。
         *
         * 这样窗口本身不会显示成一个方块，
         * 只显示里面的图片。
         */
        setBackground(new Color(0, 0, 0, 0));

        // 设置桌宠窗口大小，位置会在模型加载后按屏幕重新计算。
        setSize(MODEL_SIZE, MODEL_SIZE);

        /*
         * 关闭桌宠窗口时退出程序。
         *
         * 因为 PetWindow 是主窗口。
         */
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (startupSmoke) dispose();
                else exitApplication();
            }
        });
    }

    /**
     * 初始化桌宠鼠标事件。
     */
    private void initPetMouseAdapter() {
        /*
         * 创建鼠标监听器。
         *
         * 这里同时处理：
         * 1. 鼠标按下
         * 2. 鼠标拖动
         * 3. 鼠标松开
         * 4. 鼠标点击
         */
        petMouseAdapter = new MouseAdapter() {

            /**
             * 鼠标按下时触发。
             */
            @Override
            public void mousePressed(MouseEvent event) {
                petMousePressed = true;
                registerUserActivity();
                cancelInteractionBubble();
                boolean left = SwingUtilities.isLeftMouseButton(event) && !event.isPopupTrigger();
                if (leftPointerDown && !left && characterController != null) characterController.pointerReleased();
                leftPointerDown = left;
                if (left) dragOccurred = false;
                lastDragScreenPoint = event.getLocationOnScreen();
                dragFacingAnchorX = lastDragScreenPoint.x;
                lastDragNanos = System.nanoTime();
                if (leftPointerDown && characterController != null) characterController.pointerPressed();

                /*
                 * 记录鼠标按下时的位置。
                 *
                 * event.getPoint() 得到的是鼠标在桌宠窗口内部的位置，
                 * 不是屏幕上的绝对位置。
                 */
                mousePressedPoint = event.getPoint();
                mousePressedScreenPoint = event.getLocationOnScreen();

                /*
                 * 判断是否触发右键菜单。
                 *
                 * 不同系统触发 popup 的时机不同：
                 * 有些系统是 mousePressed，
                 * 有些系统是 mouseReleased。
                 *
                 * 所以这里判断一次，mouseReleased 里再判断一次。
                 */
                if (event.isPopupTrigger()) {
                    showPopupMenu(event);
                }
            }

            /**
             * 鼠标拖动时触发。
             */
            @Override
            public void mouseDragged(MouseEvent event) {
                if (!leftPointerDown || mousePressedPoint == null || mousePressedScreenPoint == null) return;
                registerUserActivity();
                Point screen = event.getLocationOnScreen();
                if (!dragOccurred && Math.abs(screen.x - mousePressedScreenPoint.x) <= 3
                        && Math.abs(screen.y - mousePressedScreenPoint.y) <= 3) return;
                dragOccurred = true;
                long now = System.nanoTime();
                double seconds = Math.max(.016, (now - lastDragNanos) / 1_000_000_000.0);
                float motion = (float) ((screen.x - lastDragScreenPoint.x) / (seconds * 600));
                lastDragScreenPoint = screen;
                lastDragNanos = now;
                if (petAnimationPanel != null) {
                    int horizontal = screen.x - dragFacingAnchorX;
                    if (Math.abs(horizontal) >= DRAG_FACING_THRESHOLD) {
                        petAnimationPanel.setFacingLeft(horizontal > 0);
                        dragFacingAnchorX = screen.x;
                    }
                    // Pose sway is model-local; the displayed frame may face against the drag.
                    if (petAnimationPanel.isFacingLeft()) motion = -motion;
                }
                if (characterController != null) characterController.pointerDragged(motion);
                // Preserve the original grab offset even while the render pose changes underneath it.
                setLocation(screen.x - mousePressedPoint.x, screen.y - mousePressedPoint.y);
                moveSpeechBubbleNextToPet();
            }

            /**
             * 鼠标松开时触发。
             */
            @Override
            public void mouseReleased(MouseEvent event) {
                petMousePressed = false;
                if (leftPointerDown && characterController != null) characterController.pointerReleased();
                leftPointerDown = false;
                // 再判断一次是否触发右键菜单，兼容不同系统
                if (event.isPopupTrigger()) {
                    showPopupMenu(event);
                }
            }

            /**
             * 鼠标点击时触发。
             */
            @Override
            public void mouseClicked(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event) || event.isPopupTrigger()
                        || (popupMenu != null && popupMenu.isShowing()) || !isClickWithoutDrag(event)) {
                    return;
                }

                if (event.getClickCount() == 1) {
                    if (coach != null && coach.practicing()) {
                        // Chrome can already have blurred as the user clicks the pet.
                        Object interval = Toolkit.getDefaultToolkit().getDesktopProperty("awt.multiClickInterval");
                        scheduleSingleClick(interval instanceof Integer ms && ms > 0 ? ms : 500,
                                coach.manualReviewAction());
                    } else {
                        scheduleSingleClick(220, PetWindow.this::showInteractionSpeechBubble);
                    }
                    return;
                }

                if (event.getClickCount() == 2) {
                    cancelInteractionBubble();
                    openWorkbenchWindow();
                }
            }
        };
    }

    private void addPetMouseListeners(Component component) {
        component.addMouseListener(petMouseAdapter);
        component.addMouseMotionListener(petMouseAdapter);

        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                addPetMouseListeners(child);
            }
        }
    }

    private void openPetModel() {
        if (roamingController != null) roamingController.close();
        if (characterController != null) characterController.close();
        if (petAnimationPanel != null) petAnimationPanel.dispose();
        petAnimationPanel = new PetAnimationPanel(
                MODEL_SIZE,
                MODEL_SIZE,
                null
        );
        animationController = new AnimationController(petAnimationPanel.animationPlayer());
        characterController = new CharacterController(animationController);
        roamingController = new DesktopRoamingController();
        if (autonomousWalkAction != null) roamingController.setEnabled(!quiet.active() && autonomousWalkAction.isSelected());
        playAnimation(AnimationType.GREETING);
        addPetMouseListeners(petAnimationPanel);

        getContentPane().removeAll();
        add(petAnimationPanel);
        setSize(MODEL_SIZE, MODEL_SIZE);
        setLocation(calculateDefaultModelLocation());
        revalidate();
        validate();
        repaint();
    }

    private void scheduleSingleClick(int delay, Runnable action) {
        cancelInteractionBubble();
        interactionClickTimer = new Timer(delay, event -> {
            if (event.getSource() != interactionClickTimer || disposing || workbenchDocked) return;
            interactionClickTimer = null;
            action.run();
        });
        interactionClickTimer.setRepeats(false);
        interactionClickTimer.start();
    }

    private void cancelInteractionBubble() {
        if (interactionClickTimer != null) {
            interactionClickTimer.stop();
            interactionClickTimer = null;
        }
    }

    private void showInteractionSpeechBubble() {
        var greeting = holidayGreetings.next(interactionDate.get());
        playAnimation(greeting.map(HolidayGreetings.Greeting::animation).orElse(AnimationType.TAP));
        String interactionLine = greeting.map(HolidayGreetings.Greeting::text).orElseGet(this::randomInteractionLine);
        showSpeechBubble(interactionLine);
        if (speechController != null) speechController.speakFixedPhrase(interactionLine);
    }

    private String randomInteractionLine() {
        int lineIndex = ThreadLocalRandom.current().nextInt(INTERACTION_BUBBLE_LINES.length);
        return INTERACTION_BUBBLE_LINES[lineIndex];
    }

    private void showSpeechBubble(String text) {
        showSpeechBubble(text, null);
    }

    private void showSpeechBubble(String text, javafx.util.Duration autoHideDelay) {
        if (disposing) return;
        cancelCaptionTimer();
        automaticBubble = false;
        if (showingAwayReminder) {
            showingAwayReminder = false;
            refreshAwayMenu();
        }
        registerDesktopActivity();

        if (workbenchDocked && workbenchWindow != null) {
            workbenchWindow.showPetBubble(text, autoHideDelay);
            return;
        }

        if (speechBubbleWindow == null) {
            speechBubbleWindow = new PetSpeechBubbleWindow();
        }

        if (autoHideDelay == null) {
            speechBubbleWindow.showNextTo(getBounds(), text);
            return;
        }

        speechBubbleWindow.showNextTo(getBounds(), text, autoHideDelay);
    }

    /** The playback future includes the last audio frame. Only its own caption may be dismissed. */
    private CompletableFuture<Void> showSpokenCaption(String text, Supplier<CompletableFuture<Void>> speak) {
        showSpeechBubble(text, javafx.util.Duration.INDEFINITE);
        int readingMillis = Math.clamp(text.codePointCount(0, text.length()) * 180, 5000, 15000);
        Timer timer = new Timer(readingMillis, event -> {
            if (event.getSource() == captionTimer) hideSpeechBubble();
        });
        timer.setRepeats(false);
        captionTimer = timer;
        if (speechController == null) {
            timer.start();
            return CompletableFuture.completedFuture(null);
        }

        // Muted and skipped requests also return a successful future, but do not start speech.
        long previous = speechController.speechRequestVersion();
        CompletableFuture<Void> playback;
        try {
            playback = speak.get();
        } catch (RuntimeException error) {
            timer.start();
            throw error;
        }
        boolean requested = speechController.speechRequestVersion() != previous;
        playback.whenComplete((value, error) -> SwingUtilities.invokeLater(() -> {
            if (captionTimer != timer) return;
            if (requested && (error == null || playback.isCancelled())) timer.setInitialDelay(CAPTION_TAIL_MILLIS);
            timer.start();
        }));
        return playback;
    }

    private void cancelCaptionTimer() {
        if (captionTimer != null) {
            captionTimer.stop();
            captionTimer = null;
        }
    }

    private CompletableFuture<Void> speakAutomatic(String text, DesktopSpeech kind) {
        if (speechController == null) return CompletableFuture.completedFuture(null);
        if (desktopSpeech == null) desktopSpeech = speechController.createSession();
        return desktopSpeech.speakDesktop(text, kind);
    }

    private void showReminder(String text, QuietHours.Delivery delivery) {
        if (disposing || delivery == QuietHours.Delivery.SKIP) return;
        showSpeechBubble(text);
        automaticBubble = true;
        if (delivery == QuietHours.Delivery.NORMAL) speakAutomatic(text, DesktopSpeech.REMINDER);
    }

    private CompletableFuture<Void> showAutomaticCaption(String text, DesktopSpeech kind) {
        var future = showSpokenCaption(text, () -> speakAutomatic(text, kind));
        automaticBubble = true;
        return future;
    }

    private void initResetWatch() {
        initResetWatch(startupSmoke ? null : app.githubbrief.GitHubBrief.userDefault());
    }

    private void initResetWatch(app.githubbrief.GitHubBrief briefing) {
        if (resetWatch == null) resetWatch = app.resetwatch.ResetWatch.userDefault();
        CompletableFuture<?> greeting = startupWeatherGreetingFuture == null ? CompletableFuture.completedFuture(null) : startupWeatherGreetingFuture;
        resetWatchWindow = new app.ui.resetwatch.ResetWatchWindow(resetWatch, greeting,
                startupWeatherGreetingFuture == null ? java.time.Duration.ZERO : app.resetwatch.ResetAnnouncements.STARTUP_PAUSE,
                briefing, quiet::ticket, new app.ui.coach.PetQuestion(this,
                        () -> disposing || (coach != null && coach.practicing()) ? null : workbenchDocked ? workbenchWindow : this,
                        () -> speechController != null && speechController.isAutoSpeakEnabled()),
                (report, allowed, mode) -> {
            boolean automatic = mode != app.resetwatch.ResetAnnouncements.Mode.MANUAL;
            var completed = new CompletableFuture<Void>();
            SwingUtilities.invokeLater(() -> {
                if (disposing || completed.isCancelled()) { completed.cancel(false); return; }
                try {
                    if (!allowed.getAsBoolean()) { completed.cancel(false); return; }
                    if (automatic) automaticAnnouncement = completed;
                    long version = speechController == null ? 0 : speechController.speechRequestVersion();
                    CompletableFuture<Void> speaking = switch (mode) {
                        case TEXT_ONLY -> {
                            var caption = showSpokenCaption(report.text(), () -> CompletableFuture.completedFuture(null));
                            automaticBubble = true;
                            yield caption;
                        }
                        case SPEAK -> showAutomaticCaption(report.text(), DesktopSpeech.ANNOUNCEMENT);
                        case MANUAL -> showResetWatchMessage(report.text());
                    };
                    completed.whenComplete((value, error) -> { if (completed.isCancelled()) speaking.cancel(true); });
                    boolean silent = speechController == null || version == speechController.speechRequestVersion();
                    speaking.whenComplete((value, error) -> {
                        Runnable finish = () -> {
                            if (error == null) completed.complete(null);
                            else completed.completeExceptionally(error);
                        };
                        // Either source can finish first. Keep the next question off a text-only caption.
                        if (automatic && (silent || error != null)) {
                            long delay = Math.clamp(report.text().codePointCount(0, report.text().length()) * 180, 5000, 15000);
                            CompletableFuture.delayedExecutor(delay, java.util.concurrent.TimeUnit.MILLISECONDS).execute(finish);
                        } else finish.run();
                    });
                } catch (RuntimeException error) { completed.completeExceptionally(error); }
            });
            return completed;
        });
        resetWatchWindow.start();
    }

    private CompletableFuture<Void> showResetWatchMessage(String text) {
        return showSpokenCaption(text, () -> speechController.speakFullTextAsync(text));
    }

    private void openResetWatchSettings() {
        if (disposing) return;
        if (resetWatchWindow == null) {
            showSpeechBubble("提醒服务还在准备，请稍后重试。");
            return;
        }
        resetWatchWindow.show(workbenchDocked && workbenchWindow != null ? workbenchWindow.getBounds() : getBounds());
    }

    private void initWorkBreakReminder() {
        workBreakReminder = new WorkBreakReminder(
                WORK_REMINDER_INTERVAL,
                this::showWorkBreakReminder
        );
    }

    private void initIdleChatterTimer() {
        lastDesktopActivityMillis = System.currentTimeMillis();
        idleChatterTimer = new Timer(randomIdleChatterDelayMillis(), event -> showIdleChatterIfDesktopIsIdle());
        idleChatterTimer.setRepeats(false);
    }

    private void startIdleSleepTimer() {
        idleSleepTimer = new Timer(1000, event -> {
            if (quietApplied != quiet.active()) applyQuiet();
            if (unreadAway > 0 && unreadAway != awayReminders.size()) refreshAwayMenu();
            if (characterController != null) characterController.checkIdle();
        });
        idleSleepTimer.start();
    }

    private void startRoamingTimer() {
        if (roamingTimer != null) roamingTimer.stop();
        roamingTimer = new Timer(33, event -> tickRoaming());
        roamingTimer.start();
        System.out.println("CLOSURE_ROAMING_READY auto=" + roamingController.isEnabled());
    }

    private void tickRoaming() {
        if (roamingController == null || characterController == null || petAnimationPanel == null) return;
        if (!petAnimationPanel.supportsWalking()) return;
        CharacterState state = characterController.state();
        boolean available = isShowing() && !petMousePressed && getMousePosition(true) == null
                && (popupMenu == null || !popupMenu.isVisible())
                && (state == CharacterState.IDLE || state == CharacterState.WALKING);
        var step = roamingController.tick(getBounds(), usableScreenBounds(), available);
        if (!characterController.setAutonomousWalking(step.walking())) {
            if (step.walking()) roamingController.pause();
            return;
        }
        petAnimationPanel.setFacingLeft(step.facingLeft());
        if (getX() != step.x() || getY() != step.y()) {
            setLocation(step.x(), step.y());
            moveSpeechBubbleNextToPet();
        }
    }

    private Rectangle usableScreenBounds() {
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        if (configuration == null) return new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
        Rectangle screen = configuration.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration);
        return new Rectangle(screen.x + insets.left, screen.y + insets.top,
                Math.max(0, screen.width - insets.left - insets.right),
                Math.max(0, screen.height - insets.top - insets.bottom));
    }

    private void pauseRoaming() {
        if (roamingController != null) roamingController.pause();
        if (characterController != null) characterController.setAutonomousWalking(false);
    }

    private void startManualWalk() {
        registerUserActivity();
        if (characterController != null) characterController.play(AnimationType.IDLE);
        if (roamingController != null) roamingController.requestWalk();
    }

    private void closeRoaming() {
        if (roamingTimer != null) roamingTimer.stop();
        if (roamingController != null) roamingController.close();
    }

    private void toggleAway(boolean enabled) {
        if (disposing) return;
        if (enabled) {
            awaySupported = awayMonitor.start();
            if (!awaySupported) showSpeechBubble("当前系统不支持暂离感知，手动免打扰仍可使用。");
        } else awayMonitor.stop();
        refreshAwayMenu();
        if (startupSmoke) return;
        awaySetting.save(awayMonitor.enabled()).whenComplete((done, error) -> {
            if (error != null) SwingUtilities.invokeLater(() -> {
                if (!disposing) showSpeechBubble("暂离开关已切换，但没能保存。");
            });
        });
    }

    private void presenceChanged(boolean away) {
        if (disposing || quiet.away() == away) return;
        if (away) leftAt = Instant.now();
        else if (leftAt != null) {
            // Timers might not have run at all. Route these callbacks while still away.
            if (courseScheduleReminder != null) courseScheduleReminder.checkAfterWake(leftAt);
            if (eventReminder != null) eventReminder.checkAfterWake(leftAt);
            leftAt = null;
        }
        quiet.setAway(away);
        applyQuiet();
        if (characterController != null) {
            if (away) characterController.play(AnimationType.SLEEP);
            else characterController.userActivity();
        }
    }

    private void refreshAwayMenu() {
        unreadAway = awayReminders.size();
        if (quietMenu != null) quietMenu.showAway(awayMonitor.enabled(), awaySupported, unreadAway, showingAwayReminder);
    }

    private void readAwayReminder() {
        if (disposing || quiet.away()) return;
        String message = awayReminders.take();
        if (!message.isEmpty()) {
            showSpeechBubble("暂离期间收到  ·  " + message, javafx.util.Duration.INDEFINITE);
            showingAwayReminder = true;
            captionTimer = new Timer(18_000, event -> {
                if (event.getSource() == captionTimer) hideSpeechBubble();
            });
            captionTimer.setRepeats(false);
            captionTimer.start();
        }
        refreshAwayMenu();
    }

    private void clearAwayReminders() {
        awayReminders.clear();
        refreshAwayMenu();
        if (showingAwayReminder) hideSpeechBubble();
    }

    private void applyQuiet() {
        boolean active = quiet.active();
        if (quietMenu != null) quietMenu.refresh();
        refreshAwayMenu();
        if (quietApplied == active && awayApplied == quiet.away()) return;
        quietApplied = active;
        awayApplied = quiet.away();
        if (coach != null) coach.pauseAutomaticQuestions(active);
        pauseRoaming();
        if (roamingController != null && autonomousWalkAction != null)
            roamingController.setEnabled(!active && autonomousWalkAction.isSelected());
        if (active) {
            // Let manual announcements proceed even if a skipped greeting is still waiting on weather.
            if (startupWeatherGreetingFuture != null) startupWeatherGreetingFuture.cancel(false);
            if (desktopSpeech != null) desktopSpeech.stop();
            if (automaticAnnouncement != null) automaticAnnouncement.cancel(true);
            if (automaticBubble || (awayApplied && showingAwayReminder)) hideSpeechBubble();
        } else {
            registerDesktopActivity();
            scheduleNextIdleChatter();
        }
    }

    private void quietChanged() {
        applyQuiet();
        if (startupSmoke) return;
        quietSetting.save(quiet.forStorage()).whenComplete((done, error) -> {
            if (error != null) SwingUtilities.invokeLater(() -> {
                if (!disposing) showSpeechBubble("免打扰设置已生效，但没能保存。");
            });
        });
    }

    private void prepareSpeech(boolean muted) {
        muteItem.setSelected(muted);
        muteItem.setEnabled(true);
        if (!muted) initVoiceServerProcess();
        startup.prepare(ChatSpeechController::prepareForDesktop, this::attachSpeech,
                ChatSpeechController::close, () -> attachSpeech(null));
    }

    private void toggleMute() {
        boolean muted = muteItem.isSelected();
        if (!muted && !startupSmoke && voiceServerProcessFuture == null) initVoiceServerProcess();
        if (speechController != null) speechController.setMuted(muted);
        if (!startupSmoke) muteSetting.save(muted).whenComplete((done, error) -> {
            if (error != null) SwingUtilities.invokeLater(() -> {
                if (!disposing) showSpeechBubble("这次的声音设置已生效，但没能保存。");
            });
        });
    }

    private void attachSpeech(ChatSpeechController speech) {
        speechController = speech;
        waitingForSpeech = false;
        if (speech != null) {
            speech.setMuted(muteItem.isSelected());
            installSpeechListener();
        } else System.err.println("语音不可用，将仅显示文字。");
        showStartupWeatherGreetingAfterSpeechReady();
        initResetWatch();
        if (pendingWorkbenchOpen) {
            pendingWorkbenchOpen = false;
            openWorkbenchWindow();
        }
    }

    private void installSpeechListener() {
        speechController.setSpeechLifecycleListener(new SpeechLifecycleListener() {
            @Override
            public void onSpeechStarted() {
                if (characterController != null) characterController.setTalking(true);
            }

            @Override
            public void onSpeechFinished() {
                if (characterController != null) characterController.setTalking(false);
            }
        });
    }

    private void initVoiceServerProcess() {
        voiceServerProcessFuture = GptSovitsServerProcess.startConfiguredAsync(
                this::showVoiceServerStatus
        );
    }

    private void showVoiceServerStatus(String message) {
        System.out.println("语音服务启动：" + message);
        if (!isVoiceServerWarningVisible(message)) {
            return;
        }

        SwingUtilities.invokeLater(() -> {
            if (petAnimationPanel != null && isShowing()) {
                showSpeechBubble(message);
            }
        });
    }

    private boolean isVoiceServerWarningVisible(String message) {
        return message.contains("失败")
                || message.contains("缺少")
                || message.contains("过早退出");
    }

    private void startWorkBreakReminder() {
        workBreakReminder.start();
    }

    private void startIdleChatterTimer() {
        scheduleNextIdleChatter();
    }

    private void scheduleNextIdleChatter() {
        if (idleChatterTimer == null) {
            return;
        }

        int delayMillis = randomIdleChatterDelayMillis();
        idleChatterTimer.stop();
        idleChatterTimer.setDelay(delayMillis);
        idleChatterTimer.setInitialDelay(delayMillis);
        idleChatterTimer.start();
    }

    private int randomIdleChatterDelayMillis() {
        return ThreadLocalRandom.current().nextInt(
                IDLE_CHATTER_MIN_DELAY_MILLIS,
                IDLE_CHATTER_MAX_DELAY_MILLIS + 1
        );
    }

    private void showIdleChatterIfDesktopIsIdle() {
        try {
            if (isDesktopIdleForChatter()) {
                showReminder(randomIdleChatterLine(), QuietHours.Delivery.NORMAL);
            }
        } finally {
            scheduleNextIdleChatter();
        }
    }

    private boolean isDesktopIdleForChatter() {
        if (!quiet.everydayAllowed()) return false;
        if (coach != null && coach.practicing()) return false;
        if (!isShowing()) {
            return false;
        }
        if (characterController != null && characterController.state() == CharacterState.SLEEPING) {
            return false;
        }

        long idleMillis = System.currentTimeMillis() - lastDesktopActivityMillis;
        return idleMillis >= IDLE_CHATTER_MIN_IDLE_MILLIS;
    }

    private String randomIdleChatterLine() {
        int lineIndex = ThreadLocalRandom.current().nextInt(IDLE_CHATTER_LINES.length);
        return IDLE_CHATTER_LINES[lineIndex];
    }

    private void registerDesktopActivity() {
        lastDesktopActivityMillis = System.currentTimeMillis();
    }

    private void registerUserActivity() {
        pauseRoaming();
        registerDesktopActivity();
        if (characterController != null) characterController.userActivity();
    }

    private void playAnimation(AnimationType animation) {
        if (characterController == null) {
            return;
        }

        pauseRoaming();
        characterController.play(animation);
    }

    private void pauseWorkBreakReminder() {
        workBreakReminder.pause();
        showSpeechBubble("工作提醒先暂停。博士，别趁机把休息也省了。");
    }

    private void restartWorkBreakReminder() {
        workBreakReminder.restart();
        showSpeechBubble("重新计时了。" + workReminderIntervalText() + " 后我再来查岗。");
    }

    private void openTimedReminderWindow() {
        if (eventReminder == null) {
            showSpeechBubble("日程暂不可用，请稍后重试。");
            return;
        }
        if (timedReminderWindow == null) {
            timedReminderWindow = new TimedReminderWindow(
                    interval -> SwingUtilities.invokeLater(() -> applyWorkReminderInterval(interval)),
                    enabled -> SwingUtilities.invokeLater(() -> setWorkReminderEnabled(enabled)),
                    () -> SwingUtilities.invokeLater(this::restartWorkBreakReminder),
                    this::createEventReminder,
                    status -> SwingUtilities.invokeLater(() -> showSpeechBubble(status))
            );
        }

        timedReminderWindow.show(
                workBreakReminder.workInterval(),
                workBreakReminder.isRunning(),
                eventReminder.entries(),
                getBounds()
        );
    }

    private void applyWorkReminderInterval(Duration workInterval) {
        boolean wasRunning = workBreakReminder.isRunning();
        workBreakReminder.setWorkInterval(workInterval);

        if (wasRunning) {
            showSpeechBubble("提醒间隔改成 " + workReminderIntervalText() + "，从现在重新计时。");
        } else {
            showSpeechBubble("提醒间隔改成 " + workReminderIntervalText() + "。打开提醒后生效。");
        }
    }

    private void setWorkReminderEnabled(boolean enabled) {
        if (enabled) {
            restartWorkBreakReminder();
            return;
        }

        pauseWorkBreakReminder();
    }

    private void showWorkBreakReminder(String reminderText) {
        if (quiet.everydayAllowed()) showReminder(reminderText, QuietHours.Delivery.NORMAL);
    }

    private void showCourseScheduleReminder(CourseReminderType type, String reminderText, Instant due) {
        var kind = type == CourseReminderType.DEADLINE ? QuietHours.Kind.DEADLINE : QuietHours.Kind.COURSE;
        scheduleReminder(kind, reminderText, due);
    }

    private void scheduleReminder(QuietHours.Kind kind, String text, Instant due) {
        var initial = quiet.route(kind);
        Runnable deliver = () -> {
            if (disposing) return;
            var route = initial.limitedBy(quiet.route(kind));
            if (route.delivery() == QuietHours.Delivery.SKIP) return;
            if (route.away()) {
                awayReminders.add(due, text);
                refreshAwayMenu();
            } else showReminder(text, route.delivery());
        };
        if (SwingUtilities.isEventDispatchThread()) deliver.run();
        else SwingUtilities.invokeLater(deliver);
    }

    private void showEventReminder(EventReminderEntry entry) {
        scheduleReminder(QuietHours.Kind.EVENT, entry.reminderText(),
                entry.remindAt().atZone(java.time.ZoneId.systemDefault()).toInstant());
        // A skipped one-shot is consumed exactly once, not queued for the end of a meeting.
        CompletableFuture.runAsync(() -> removeSavedEventReminder(entry));
    }

    private List<CourseScheduleEntry> importCourseSchedule(Path schedulePath) {
        try {
            List<CourseScheduleEntry> importedEntries = courseScheduleRepository.importAndSave(schedulePath);
            courseScheduleReminder.setEntries(importedEntries);
            return importedEntries;
        } catch (IOException | IllegalArgumentException exception) {
            throw new IllegalArgumentException(exception.getMessage(), exception);
        }
    }

    private void openCourseScheduleWindow() {
        if (courseScheduleReminder == null) {
            showSpeechBubble("日程暂不可用，请稍后重试。");
            return;
        }
        if (courseScheduleWindow == null) {
            courseScheduleWindow = new CourseScheduleWindow(
                    this::importCourseSchedule,
                    status -> SwingUtilities.invokeLater(() -> showSpeechBubble(status)),
                    () -> SwingUtilities.invokeLater(this::showTestCourseScheduleReminder)
            );
        }

        courseScheduleWindow.show(
                courseScheduleReminder.entries(),
                getBounds()
        );
    }

    private CompletableFuture<List<EventReminderEntry>> createEventReminder(String eventText, int hour, int minute) {
        String normalizedEventText;
        LocalDateTime remindAt;
        try {
            normalizedEventText = normalizeEventText(eventText);
            remindAt = TodayReminderTime.atToday(hour, minute);
            requireFutureTodayReminderTime(remindAt);
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.failedFuture(exception);
        }

        LocalDateTime finalRemindAt = remindAt;
        return eventReminderTextGenerator()
                .generateReminderText(normalizedEventText, finalRemindAt)
                .thenApplyAsync(reminderText -> saveEventReminder(new EventReminderEntry(
                        normalizedEventText,
                        finalRemindAt,
                        reminderText
                )));
    }

    private List<EventReminderEntry> saveEventReminder(EventReminderEntry entry) {
        try {
            synchronized (eventReminderRepository) {
                List<EventReminderEntry> savedEntries = eventReminderRepository.add(entry);
                SwingUtilities.invokeLater(() -> { if (!disposing) eventReminder.setEntries(savedEntries); });
                return savedEntries;
            }
        } catch (IOException | IllegalArgumentException exception) {
            throw new CompletionException("事件提醒保存失败：" + exception.getMessage(), exception);
        }
    }

    private void removeSavedEventReminder(EventReminderEntry entry) {
        try {
            // Several events can fire at the same minute. Keep disk updates and UI snapshots in order.
            synchronized (eventReminderRepository) {
                eventReminderRepository.remove(entry);
                SwingUtilities.invokeLater(() -> {
                    if (!disposing) eventReminder.setEntries(eventReminder.entries().stream()
                            .filter(item -> !item.equals(entry)).toList());
                });
            }
        } catch (IOException | IllegalArgumentException exception) {
            System.out.println("事件提醒移除失败：" + exception.getMessage());
        }
    }

    private synchronized EventReminderTextGenerator eventReminderTextGenerator() {
        if (eventReminderTextGenerator == null) {
            eventReminderTextGenerator = AiEventReminderTextGenerator.fromEnvironment();
        }

        return eventReminderTextGenerator;
    }

    private String normalizeEventText(String eventText) {
        if (eventText == null || eventText.isBlank()) {
            throw new IllegalArgumentException("事件内容不能为空");
        }

        return eventText.trim();
    }

    private void requireFutureTodayReminderTime(LocalDateTime remindAt) {
        LocalDateTime currentMinute = LocalDateTime.now().withSecond(0).withNano(0);
        if (remindAt.isBefore(currentMinute)) {
            throw new IllegalArgumentException("今天这个时间已经过去了");
        }
    }

    private void showTestCourseScheduleReminder() {
        CourseScheduleReminder testReminder = new CourseScheduleReminder(
                List.of(new CourseScheduleEntry(
                        "提醒系统自检",
                        java.time.LocalDateTime.now().plusMinutes(1),
                        null,
                        app.reminder.CourseReminderType.CLASS,
                        Duration.ofMinutes(1),
                        "桌面终端",
                        "测试提醒"
                )),
                text -> {
                    showSpeechBubble(text);
                    if (speechController != null) speechController.speakBackgroundText(text);
                }
        );
        testReminder.checkNow();
        testReminder.dispose();
    }

    private String workReminderIntervalText() {
        long hours = workBreakReminder.workInterval().toHours();
        if (hours > 0 && workBreakReminder.workInterval().minusHours(hours).isZero()) {
            return hours + " 小时";
        }

        return workBreakReminder.workInterval().toMinutes() + " 分钟";
    }

    private Point calculateDefaultModelLocation() {
        GraphicsConfiguration graphicsConfiguration = getGraphicsConfiguration();
        if (graphicsConfiguration == null) {
            Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();
            return new Point(
                    Math.max(0, screenSize.width - MODEL_SIZE - MODEL_RIGHT_MARGIN),
                    Math.max(0, MODEL_TOP_MARGIN)
            );
        }

        Rectangle screenBounds = graphicsConfiguration.getBounds();
        Insets screenInsets = Toolkit.getDefaultToolkit().getScreenInsets(graphicsConfiguration);
        int availableX = screenBounds.x + screenInsets.left;
        int availableY = screenBounds.y + screenInsets.top;
        int availableWidth = screenBounds.width - screenInsets.left - screenInsets.right;

        return new Point(
                availableX + Math.max(0, availableWidth - MODEL_SIZE - MODEL_RIGHT_MARGIN),
                availableY + MODEL_TOP_MARGIN
        );
    }

    private boolean isClickWithoutDrag(MouseEvent event) {
        if (dragOccurred) return false;
        if (mousePressedScreenPoint == null) {
            return true;
        }

        Point releasedPoint = event.getLocationOnScreen();
        int moveX = Math.abs(releasedPoint.x - mousePressedScreenPoint.x);
        int moveY = Math.abs(releasedPoint.y - mousePressedScreenPoint.y);
        return moveX <= 3 && moveY <= 3;
    }

    private CompletableFuture<String> showStartupWeatherGreeting(CompletableFuture<String> greeting) {
        var finished = new CompletableFuture<String>();
        greeting.whenComplete((text, error) -> SwingUtilities.invokeLater(() -> {
            if (disposing || !greetingTicket.getAsBoolean() || petAnimationPanel == null || !(isShowing() || workbenchDocked)) {
                finished.complete("");
                return;
            }
            String message = error == null && text != null && !text.isBlank() ? text : "博士，我来啦。";
            try {
                CompletableFuture<Void> spoken = showAutomaticCaption(message, DesktopSpeech.GREETING);
                spoken.whenComplete((value, failure) -> finished.complete(message));
            } catch (RuntimeException failure) { finished.complete(message); }
        }));
        return finished;
    }

    private void showStartupWeatherGreetingAfterSpeechReady() {
        CompletableFuture<String> greeting = startupWeatherGreetingFuture;
        if (greeting == null) return;
        if (!greetingTicket.getAsBoolean()) {
            startupWeatherGreetingFuture = null;
            return;
        }
        CompletableFuture<String> text = greeting;
        CompletableFuture<Void> ready = speechController == null ? CompletableFuture.completedFuture(null)
                : speechController.readyForSpeechFuture().handle((value, error) -> null);
        startupWeatherGreetingFuture = ready.thenCompose(value -> showStartupWeatherGreeting(text));
    }

    private String safeErrorMessage(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        if (current == null || current.getMessage() == null) {
            return "";
        }

        return current.getMessage();
    }

    /**
     * 初始化右键菜单。
     */
    private void initPopupMenu() {
        // 创建右键菜单对象
        popupMenu = new JPopupMenu();
        Font menuFont = UiFonts.preferredSwingFont(Font.PLAIN, 13);
        popupMenu.setFont(menuFont);

        JMenuItem workbenchItem = new JMenuItem(WorkbenchWindow.DISPLAY_NAME);
        workbenchItem.setFont(menuFont);
        workbenchItem.setIcon(PetMenuTheme.workbenchIcon());
        workbenchItem.addActionListener(e -> openWorkbenchWindow());

        // 创建定时提醒菜单项
        JMenuItem timedReminderItem = new JMenuItem("定时提醒...");
        timedReminderItem.setFont(menuFont);

        // 创建课程表提醒菜单项
        JMenuItem courseScheduleItem = new JMenuItem("课程表提醒...");
        courseScheduleItem.setFont(menuFont);

        // 创建“下线”菜单项
        JMenuItem exitItem = new JMenuItem("下线");
        exitItem.setFont(menuFont);

        // 打开定时提醒窗口
        timedReminderItem.addActionListener(e -> openTimedReminderWindow());

        // 打开课程表提醒窗口
        courseScheduleItem.addActionListener(e -> openCourseScheduleWindow());

        // 点击“下线”时退出程序
        exitItem.addActionListener(e -> exitApplication());

        popupMenu.add(workbenchItem);
        JMenuItem practice = new JMenuItem("力扣陪练…");
        practice.setFont(menuFont);
        practice.setName("pet-coach");
        practice.addActionListener(event -> {
            if (coach == null || !coach.isDisplayable()) {
                coach = new CoachWindow(this, () -> speechController, () -> {
                    var pose = characterController == null ? CharacterState.IDLE : characterController.state();
                    return !popupMenu.isShowing() && !workbenchDocked && (pose == CharacterState.IDLE
                            || pose == CharacterState.WALKING || pose == CharacterState.SLEEPING);
                });
            }
            coach.pauseAutomaticQuestions(quiet.active());
            coach.open();
        });
        popupMenu.add(practice);
        if (ResumeAssistant.supported()) {
            var resume = new ResumeMenuItem(ResumeAssistant::open,
                    text -> showSpeechBubble(text, javafx.util.Duration.seconds(10)));
            resume.setFont(menuFont);
            popupMenu.add(resume);
        }
        muteItem.setName("pet-mute");
        muteItem.setEnabled(startupSmoke);
        muteItem.addActionListener(event -> toggleMute());
        popupMenu.add(muteItem);
        quietMenu = new QuietMenu(quiet, this::quietChanged, this::toggleAway,
                this::readAwayReminder, this::clearAwayReminders);
        quietMenu.setEnabled(startupSmoke);
        popupMenu.add(quietMenu);
        returnToDesktopItem = new JMenuItem("回到桌面");
        returnToDesktopItem.setFont(menuFont);
        returnToDesktopItem.setVisible(false);
        returnToDesktopItem.addActionListener(event -> {
            if (workbenchWindow != null) workbenchWindow.setVisible(false);
            restoreDesktopPet();
        });
        popupMenu.add(returnToDesktopItem);
        accountMenus = new PetAccountMenus(this, accountConnections, () -> speechController, characterController,
                text -> showSpeechBubble(text, javafx.util.Duration.seconds(12)),
                text -> showSpeechBubble(text, javafx.util.Duration.seconds(12)));
        popupMenu.addSeparator();
        popupMenu.add(accountMenus.managementItem());
        popupMenu.add(accountMenus.queryMenu());
        JMenuItem resetItem = new JMenuItem("GitHub 与重置…"); resetItem.setName("pet-reset-watch"); resetItem.setFont(menuFont);
        resetItem.addActionListener(event -> openResetWatchSettings()); popupMenu.add(resetItem);
        popupMenu.addSeparator();

        JMenu characterActions = new JMenu("动作");
        characterActions.setFont(menuFont);
        JMenuItem idleAction = new JMenuItem("待机");
        JMenuItem walkAction = new JMenuItem("行走");
        JMenuItem sleepAction = new JMenuItem("休息");
        idleAction.setFont(menuFont);
        walkAction.setFont(menuFont);
        sleepAction.setFont(menuFont);
        idleAction.addActionListener(event -> playAnimation(AnimationType.IDLE));
        walkAction.addActionListener(event -> startManualWalk());
        sleepAction.addActionListener(event -> playAnimation(AnimationType.SLEEP));
        characterActions.add(idleAction);
        boolean walkingAvailable = petAnimationPanel != null && petAnimationPanel.supportsWalking();
        if (walkingAvailable) characterActions.add(walkAction);
        if (!walkingAvailable) sleepAction.setText("安静待机");
        characterActions.add(sleepAction);
        if (!walkingAvailable) {
            String[] labels = {"打招呼", "互动", "开心", "难过"};
            AnimationType[] actions = {AnimationType.GREETING, AnimationType.TAP, AnimationType.HAPPY, AnimationType.SAD};
            for (int i = 0; i < labels.length; i++) {
                JMenuItem action = new JMenuItem(labels[i]);
                action.setFont(menuFont);
                AnimationType type = actions[i];
                action.addActionListener(event -> playAnimation(type));
                characterActions.add(action);
            }
        }
        autonomousWalkAction = new JCheckBoxMenuItem("自主走动", true);
        autonomousWalkAction.setFont(menuFont);
        autonomousWalkAction.addActionListener(event -> {
            pauseRoaming();
            if (roamingController != null) roamingController.setEnabled(!quiet.active() && autonomousWalkAction.isSelected());
        });
        if (walkingAvailable) characterActions.add(autonomousWalkAction);
        popupMenu.add(characterActions);

        // 添加一条分隔线
        popupMenu.addSeparator();

        // 把定时提醒项加入菜单
        popupMenu.add(timedReminderItem);
        popupMenu.add(courseScheduleItem);

        // 添加一条分隔线
        popupMenu.addSeparator();

        // 把“下线”加入菜单
        popupMenu.add(exitItem);
        PetMenuTheme.apply(popupMenu);
    }

    /**
     * 显示右键菜单。
     *
     * @param event 鼠标事件
     */
    private void showPopupMenu(MouseEvent event) {
        registerUserActivity();
        if (returnToDesktopItem != null) returnToDesktopItem.setVisible(false);
        /*
         * 在鼠标点击的位置显示菜单。
         *
         * event.getComponent()：
         * 表示当前触发事件的模型组件。
         *
         * event.getX(), event.getY()：
         * 表示鼠标在该组件内部的位置。
         */
        applyQuiet();
        popupMenu.show(
                event.getComponent(),
                event.getX(),
                event.getY()
        );
    }

    public void openWorkbenchWindow() {
        if (disposing) return;
        if (waitingForSpeech) {
            pendingWorkbenchOpen = true;
            return;
        }
        pauseRoaming();
        hideSpeechBubble();
        if (workbenchWindow != null && workbenchWindow.whenReady().isCompletedExceptionally()) {
            workbenchWindow.dispose();
            workbenchWindow = null;
        }
        if (workbenchWindow == null || !workbenchWindow.isDisplayable()) {
            attachWorkbenchWindow(workbenchFactory.get());
        }
        setAlwaysOnTop(false);
        workbenchWindow.setExtendedState(workbenchWindow.getExtendedState() & ~JFrame.ICONIFIED);
        workbenchWindow.setVisible(true);
        dockPetInWorkbench();
        workbenchWindow.toFront();
        workbenchWindow.requestFocus();
        System.out.println("CLOSURE_WORKBENCH_OPENED");
    }

    private void attachWorkbenchWindow(WorkbenchWindow window) {
        workbenchWindow = window;
        window.setPetActions(() -> {
            if (!disposing && workbenchDocked) queryWorkbenchAccount(window);
        });
        window.setSettingsAction(() -> {
            if (!disposing && workbenchDocked && workbenchWindow == window && accountMenus != null)
                accountMenus.openWorkbenchSettings(window, query -> queryWorkbenchAccount(window, query));
        });
        window.setResetWatchAction(this::openResetWatchSettings);
        window.addComponentListener(new ComponentAdapter() {
            @Override public void componentShown(ComponentEvent event) {
                if (workbenchWindow == window) dockPetInWorkbench();
            }
            @Override public void componentHidden(ComponentEvent event) {
                if (workbenchWindow == window && !window.isVisible()) restoreDesktopPet();
            }
        });
        window.addWindowStateListener(event -> {
            if (workbenchWindow != window) return;
            if ((event.getNewState() & JFrame.ICONIFIED) != 0) restoreDesktopPet();
            else if (window.isVisible()) dockPetInWorkbench();
        });
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (workbenchWindow == window) restoreDesktopPet();
            }
        });
        window.whenReady().whenComplete((ready, failure) -> {
            if (failure != null) SwingUtilities.invokeLater(() -> {
                if (!disposing && workbenchWindow == window && window.isVisible()) {
                    window.setVisible(false); restoreDesktopPet();
                    System.err.println(WorkbenchWindow.DISPLAY_NAME + " 未能显示，已恢复桌面模型：" + failure.getMessage());
                }
            });
        });
    }

    private void queryWorkbenchAccount(WorkbenchWindow window) { queryWorkbenchAccount(window, accountMenus::overview); }

    private void queryWorkbenchAccount(WorkbenchWindow window, Supplier<CompletableFuture<app.billing.BalanceReport>> query) {
        if (disposing || !workbenchDocked || workbenchWindow != window || accountMenus == null
                || (workbenchAccountRequest != null && !workbenchAccountRequest.isDone())) return;
        window.hidePetBubble(); window.setAccountBusy(true);
        CompletableFuture<app.billing.BalanceReport> request = query.get();
        workbenchAccountRequest = request;
        request.whenComplete((report, error) -> SwingUtilities.invokeLater(() -> {
            if (disposing || workbenchWindow != window || workbenchAccountRequest != request) return;
            workbenchAccountRequest = null; window.setAccountBusy(false);
        }));
    }

    private void dockPetInWorkbench() {
        if (disposing || workbenchDocked || petAnimationPanel == null || workbenchWindow == null
                || !workbenchWindow.isVisible() || (workbenchWindow.getExtendedState() & JFrame.ICONIFIED) != 0) return;
        workbenchDocked = true;
        hideSpeechBubble();
        cancelInteractionBubble();
        petMousePressed = false;
        if (leftPointerDown && characterController != null) characterController.pointerReleased();
        leftPointerDown = false;
        dragOccurred = false;
        releaseWorkbenchFrames = petAnimationPanel.observeFrames(workbenchWindow::showPetFrame);
        setVisible(false);
    }

    private void restoreDesktopPet() {
        if (resetWatchWindow != null) resetWatchWindow.hide();
        if (accountMenus != null) accountMenus.closeWorkbenchSettings();
        if (accountMenus != null && workbenchAccountRequest != null) accountMenus.cancel(workbenchAccountRequest);
        workbenchAccountRequest = null;
        if (workbenchWindow != null) workbenchWindow.setAccountBusy(false);
        releaseWorkbenchFrames.run(); releaseWorkbenchFrames = () -> { };
        if (workbenchWindow != null) workbenchWindow.clearPetFrames();
        workbenchDocked = false;
        if (disposing || !isDisplayable()) return;
        setVisible(true);
        setAlwaysOnTop(true);
    }

    private void moveSpeechBubbleNextToPet() {
        if (speechBubbleWindow != null) {
            speechBubbleWindow.moveNextTo(getBounds());
        }
    }

    private void hideSpeechBubble() {
        automaticBubble = false;
        if (showingAwayReminder) {
            showingAwayReminder = false;
            refreshAwayMenu();
        }
        cancelCaptionTimer();
        if (workbenchWindow != null) workbenchWindow.hidePetBubble();
        if (speechBubbleWindow != null) {
            speechBubbleWindow.hide();
        }
    }

    private void exitApplication() {
        dispose();
        CompletableFuture.allOf(muteSetting.pending(), quietSetting.pending(), awaySetting.pending()).orTimeout(2, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((done, error) -> System.exit(0));
    }

    @Override
    public void dispose() {
        if (disposing) return;
        disposing = true;
        cancelCaptionTimer();
        startup.close();
        awayMonitor.close();
        awayReminders.clear();
        leftAt = null;
        if (coach != null) coach.dispose();
        pendingWorkbenchOpen = false;
        if (resetWatchWindow != null) resetWatchWindow.dispose();
        if (resetWatch != null) resetWatch.close();
        if (accountMenus != null) accountMenus.close();
        releaseWorkbenchFrames.run();
        closeRoaming();
        cancelInteractionBubble();
        if (characterController != null) characterController.close();
        if (workBreakReminder != null) {
            workBreakReminder.dispose();
        }
        if (idleChatterTimer != null) idleChatterTimer.stop();
        if (idleSleepTimer != null) idleSleepTimer.stop();
        if (courseScheduleReminder != null) {
            courseScheduleReminder.dispose();
        }
        if (courseScheduleWindow != null) {
            courseScheduleWindow.dispose();
        }
        if (eventReminder != null) {
            eventReminder.dispose();
        }
        if (timedReminderWindow != null) {
            timedReminderWindow.dispose();
        }
        if (petAnimationPanel != null) {
            petAnimationPanel.dispose();
        }
        if (speechBubbleWindow != null) {
            speechBubbleWindow.dispose();
        }
        if (workbenchWindow != null) workbenchWindow.dispose();
        if (!startupSmoke && speechController != null) speechController.close();
        if (eventReminderTextGenerator != null) {
            eventReminderTextGenerator.close();
        }
        closeVoiceServerProcess();
        super.dispose();
    }

    private void closeVoiceServerProcess() {
        if (voiceServerProcessFuture == null) {
            return;
        }

        voiceServerProcessFuture.thenAccept(process -> process.ifPresent(GptSovitsServerProcess::close));
    }
}
