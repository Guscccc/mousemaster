package mousemaster;

import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.User32;
import io.qt.core.QPoint;
import io.qt.core.Qt;
import io.qt.gui.QBrush;
import io.qt.gui.QColor;
import io.qt.gui.QCursor;
import io.qt.gui.QFont;
import io.qt.gui.QFontMetrics;
import io.qt.gui.QPaintEvent;
import io.qt.gui.QPainter;
import io.qt.gui.QPen;
import io.qt.widgets.QApplication;
import io.qt.widgets.QWidget;
import mousemaster.TargetPracticeStats.SessionSummary;
import mousemaster.TargetPracticeStats.TargetBox;
import mousemaster.TargetPracticeStats.TrialResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import mousemaster.platform.macos.CoreGraphics;
import mousemaster.platform.macos.MacosScreens;
import mousemaster.platform.windows.WindowsScreen;

public final class TargetPracticeApplication {

    private static final Logger logger =
            LoggerFactory.getLogger(TargetPracticeApplication.class);
    private static final int POLL_INTERVAL_MS = 16;
    private static final int TARGET_MARGIN = 16;
    /*
     * The 2048x1152 macOS hint layout ends in 16x16-point cells. Targets are
     * randomized from 75% through 100% of this maximum, so 36 gives them an
     * average area of about four final hint cells.
     */
    private static final int MACOS_EMBEDDED_TARGET_SIZE = 36;
    private static final int DEFAULT_TARGET_SIZE = 96;
    private static final int BENCHMARK_ROUND_START_DELAY_MS = 700;
    private static final AtomicLong nextDiagnosticSessionId = new AtomicLong();
    private static volatile TargetPracticeApplication embeddedApplication;

    private final Options options;
    private final boolean exitProcessOnClose;
    private final long diagnosticSessionId = nextDiagnosticSessionId.incrementAndGet();
    private final Random random;
    private final TargetPracticeStats stats = new TargetPracticeStats();
    private final TargetPracticeStats mouseBenchmarkStats = new TargetPracticeStats();
    private final TargetPracticeStats mousemasterBenchmarkStats =
            new TargetPracticeStats();
    private final QColor clickCaptureBackground = new QColor(0, 0, 0, 1);
    private final QColor infoBackground = new QColor(0, 0, 0, 165);
    private final QColor infoForeground = new QColor(245, 248, 252);
    private final QColor targetFill = new QColor(255, 99, 71, 76);
    private final QColor targetBorder = new QColor(255, 221, 87);
    private final QColor targetCenter = new QColor(255, 255, 255);
    private final QColor success = new QColor(76, 217, 100);
    private final QColor transitionVeil = new QColor(0, 0, 0, 190);
    private final QColor transitionPanel = new QColor(12, 17, 27, 245);
    private Rectangle practiceBounds;
    private List<Rectangle> targetAreas = List.of();
    private PracticeWindow window;
    private TargetBox currentTarget;
    private TrialTracker currentTrial;
    private TrialResult lastResult;
    private long nextTargetNanos;
    private BenchmarkStage benchmarkStage;
    private TargetBox benchmarkStartTarget;
    private List<TargetBox> benchmarkTargets = List.of();
    private int benchmarkTargetIndex;
    private long benchmarkStartTargetEnteredNanos = -1;
    private boolean benchmarkStartTargetArmed;
    private boolean sessionComplete;
    private boolean closed;
    private boolean wasStandaloneLeftButtonPressed;
    private boolean diagnosticSummaryLogged;
    private final int maxTargetSize;

    private TargetPracticeApplication(Options options, boolean exitProcessOnClose) {
        this.options = options;
        this.exitProcessOnClose = exitProcessOnClose;
        random = options.seed() == null ? new Random() : new Random(options.seed());
        maxTargetSize = options.targetSize();
    }

    public static void main(String[] args) throws IOException {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            printUsage();
            System.exit(2);
            return;
        }
        if (options.help()) {
            printUsage();
            return;
        }
        ensureTempDirectory();
        QtManager.initialize();
        TargetPracticeApplication app = new TargetPracticeApplication(options, true);
        app.start();
        while (app.isOpen()) {
            try (QtManager.NativeEventLoopScope ignored =
                         QtManager.nativeEventLoopScope()) {
                QtManager.processEvents();
                app.updateFromOwner();
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public static boolean openFromMousemaster() {
        return openFromMousemaster(false);
    }

    public static boolean openFromMousemaster(boolean benchmark) {
        return openFromMousemaster(benchmark,
                TargetPracticeConfiguration.DEFAULT_BENCHMARK_TRIALS);
    }

    public static boolean openFromMousemaster(boolean benchmark,
                                              int benchmarkTrials) {
        try {
            DiagnosticLogger.log("TargetPractice.openFromMousemaster begin existing=" +
                                 (embeddedApplication != null) +
                                 " existingOpen=" +
                                 (embeddedApplication != null &&
                                  embeddedApplication.isOpen()) +
                                 " benchmark=" + benchmark);
            if (embeddedApplication != null && embeddedApplication.isOpen()) {
                boolean sameActivity =
                        embeddedApplication.options.benchmark() == benchmark;
                embeddedApplication.exit();
                DiagnosticLogger.log("TargetPractice existing window closed");
                if (sameActivity)
                    return false;
            }
            TargetPracticeApplication application =
                    new TargetPracticeApplication(
                            Options.embedded(benchmark, benchmarkTrials), false);
            application.start();
            embeddedApplication = application;
            DiagnosticLogger.log("TargetPractice.openFromMousemaster success");
            return true;
        } catch (Throwable e) {
            embeddedApplication = null;
            logger.error("Unable to open target practice", e);
            DiagnosticLogger.log("Unable to open target practice", e);
            return false;
        }
    }

    public static void updateFromMousemaster() {
        TargetPracticeApplication application = embeddedApplication;
        if (application != null && application.isOpen())
            application.updateFromOwner();
    }

    public static void hintSelectedFromMousemaster(int x, int y) {
        TargetPracticeApplication application = embeddedApplication;
        if (application == null || !application.isOpen())
            return;
        application.recordHintSelection(x, y, System.nanoTime());
        QtManager.runLater(() -> {
            if (embeddedApplication == application && application.isOpen())
                application.hintSelected(x, y);
        });
    }

    public static void hintInputFromMousemaster(HintInputEvent event) {
        TargetPracticeApplication application = embeddedApplication;
        if (application != null && application.isOpen())
            application.recordHintInput(event);
    }

    public static void modeChangedFromMousemaster(String previousMode,
                                                  String newMode,
                                                  boolean previousHintMode,
                                                  boolean newHintMode,
                                                  long nanoTime) {
        TargetPracticeApplication application = embeddedApplication;
        if (application != null && application.isOpen())
            application.recordModeChange(previousMode, newMode,
                    previousHintMode, newHintMode, nanoTime);
    }

    public static void leftButtonPressedFromMousemaster(int x, int y,
                                                        long pressNanos) {
        TargetPracticeApplication application = embeddedApplication;
        if (application == null || !application.isOpen())
            return;
        QtManager.runLater(() -> {
            if (embeddedApplication == application && application.isOpen())
                application.leftClick(x, y, pressNanos);
        });
    }

    private static void ensureTempDirectory() {
        if (MousemasterApplication.tempDirectory != null)
            return;
        MousemasterApplication.tempDirectory =
                System.getProperty("java.io.tmpdir") + "mousemaster-" +
                System.getProperty("user.name").hashCode();
    }

    private static void printUsage() {
        System.out.println("""
                Mousemaster target practice

                Opens a transparent full-screen practice overlay with randomly sized target boxes.
                Use Mousemaster's hint mode (f) to move the cursor into each box.

                Run after packaging:
                  java -cp target\\mousemaster-91-jar-with-dependencies.jar mousemaster.TargetPracticeApplication

                Options:
                  --target-size=N       Maximum target side length in screen pixels. Default: 96
                  --dwell-ms=N          Time cursor must stay inside target. Default: 120
                  --next-delay-ms=N     Delay before the next target. Default: 300
                  --trials=N            Stop after N completed targets. Default: unlimited
                  --benchmark           Run matched mouse and Mousemaster rounds
                  --screen=N            Practice on monitor index N. Default: all monitors
                  --screen=all          Practice over the full virtual desktop
                  --always-on-top       Keep the practice overlay topmost
                  --csv=PATH            Save completed-trial CSV on completion/exit
                  --seed=N              Repeatable random target sequence
                  --help                Show this help

                While running:
                  No practice-specific keyboard shortcuts are captured.
                  The transparent overlay captures mouse clicks while it is in front.
                  Use Mousemaster's configured shortcuts as usual.
                  Benchmark mode defaults to 40 matched targets per method. --trials
                  sets the number per method. Reach the S target to start each round.
                """);
    }

    private boolean isOpen() {
        return !closed && window != null && window.isVisible();
    }

    private void start() {
        DiagnosticLogger.log("TargetPractice.start begin session=" +
                             diagnosticSessionId + " options=" + options);
        closed = false;
        PracticeGeometry practiceGeometry = choosePracticeGeometry(options);
        practiceBounds = practiceGeometry.overlayBounds();
        targetAreas = practiceGeometry.targetAreas();
        DiagnosticLogger.log("TargetPractice bounds=" + practiceBounds +
                             " targetAreas=" + targetAreas);
        window = new PracticeWindow();
        DiagnosticLogger.log("TargetPractice PracticeWindow constructed");
        window.setWindowTitle("Mousemaster Target Practice");
        window.setWindowFlags(Qt.WindowType.FramelessWindowHint);
        window.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground);
        window.setAttribute(Qt.WidgetAttribute.WA_NoSystemBackground);
        window.setAutoFillBackground(false);
        if (options.alwaysOnTop())
            window.setWindowFlag(Qt.WindowType.WindowStaysOnTopHint, true);
        window.setFocusPolicy(Qt.FocusPolicy.StrongFocus);
        window.setGeometry(practiceBounds.x(), practiceBounds.y(),
                practiceBounds.width(), practiceBounds.height());
        window.show();
        RuntimeDiagnostics.setPracticeState(options.benchmark() ?
                "benchmark-starting" : "practice-running");
        DiagnosticLogger.log("TargetPractice window.show visible=" + window.isVisible() +
                             " geometry=" + practiceBounds);
        showAndFocus();

        if (options.benchmark())
            prepareBenchmark();
        else
            beginNextTrial(System.nanoTime());
        DiagnosticLogger.log("TargetPractice owner-driven polling ready interval=" +
                             POLL_INTERVAL_MS);
    }

    private void showAndFocus() {
        if (window == null)
            return;
        DiagnosticLogger.log("TargetPractice showAndFocus begin visible=" +
                             window.isVisible());
        window.show();
        window.raise();
        window.activateWindow();
        window.setFocus();
        DiagnosticLogger.log("TargetPractice showAndFocus complete active=" +
                             window.isActiveWindow() + " visible=" + window.isVisible());
    }

    private static PracticeGeometry choosePracticeGeometry(Options options) {
        List<DisplayArea> displays;
        if (Os.macos) {
            displays = MacosScreens.screenAreas()
                                   .stream()
                                   .map(screenArea -> new DisplayArea(
                                           screenArea.screen().rectangle(),
                                           screenArea.availableRectangle()))
                                   .toList();
        }
        else if (Os.windows) {
            displays = WindowsScreen.findScreens()
                                    .stream()
                                    .map(screen -> new DisplayArea(screen.rectangle(),
                                            screen.rectangle()))
                                    .toList();
        }
        else
            throw new IllegalStateException(
                    "Target practice is supported only on macOS and Windows");
        displays = displays.stream()
                           .sorted(Comparator.comparingInt(
                                           (DisplayArea display) ->
                                                   display.screenBounds().x())
                                   .thenComparingInt(display ->
                                           display.screenBounds().y()))
                           .toList();
        DiagnosticLogger.log("TargetPractice displays=" + displays.size() +
                             " " + displays);
        if (displays.isEmpty())
            throw new IllegalStateException("No screens found");
        if (options.screenIndex() != null) {
            int screenIndex = options.screenIndex();
            if (screenIndex < 0 || screenIndex >= displays.size())
                throw new IllegalArgumentException("No screen with index " + screenIndex);
            DisplayArea display = displays.get(screenIndex);
            return new PracticeGeometry(display.screenBounds(),
                    List.of(display.targetBounds()));
        }
        Rectangle overlayBounds = Rectangle.union(
                displays.stream().map(DisplayArea::screenBounds).toList());
        return new PracticeGeometry(overlayBounds,
                displays.stream().map(DisplayArea::targetBounds).toList());
    }

    private void updateFromOwner() {
        try {
            poll();
        } catch (Throwable e) {
            logger.error("Unable to update target practice", e);
            DiagnosticLogger.log("Unable to update target practice", e);
        }
    }

    private void poll() {
        long now = System.nanoTime();
        if (exitProcessOnClose)
            pollStandaloneLeftButton(now);
        if (sessionComplete)
            return;
        if (options.benchmark() && benchmarkStage.ready()) {
            pollBenchmarkStart(currentPointer(), now);
            return;
        }
        if (currentTrial == null) {
            if (nextTargetNanos == 0 || now >= nextTargetNanos)
                beginNextTrial(now);
            return;
        }

        CursorPoint pointer = currentPointer();
        if (pointer == null)
            return;
        currentTrial.sample(pointer, now);
        if (dwellCompletesTarget(options.benchmark(),
                currentTrial.dwellSatisfied(now, options.dwellMillis())))
            completeCurrentTrial(now, pointer, CompletionReason.DWELL);
    }

    private void leftClick(int x, int y, long now) {
        if (sessionComplete || currentTrial == null ||
            !benchmarkClickHitsTarget(options.benchmark(), currentTarget, x, y))
            return;
        CursorPoint pointer = new CursorPoint(x, y);
        DiagnosticLogger.log("TargetPractice benchmark target clicked stage=" +
                             benchmarkStage + " index=" +
                             (benchmarkTargetIndex + 1) + " pointer=" + pointer);
        completeCurrentTrial(now, pointer, CompletionReason.CLICK);
    }

    static boolean benchmarkClickHitsTarget(boolean benchmark, TargetBox target,
                                            int x, int y) {
        return benchmark && target != null && target.contains(x, y);
    }

    static boolean dwellCompletesTarget(boolean benchmark,
                                        boolean dwellSatisfied) {
        return !benchmark && dwellSatisfied;
    }

    private void prepareBenchmark() {
        CursorPoint pointer = currentPointer();
        benchmarkStartTarget = randomTarget(pointer);
        TargetBox mirroredStartTarget = mirroredTarget(benchmarkStartTarget);
        CursorPoint previousTargetCenter = centerOf(benchmarkStartTarget);
        List<TargetBox> targets = new ArrayList<>(options.maxTrials());
        for (int index = 0; index < options.maxTrials(); index++) {
            TargetBox target = randomTarget(previousTargetCenter,
                    benchmarkStartTarget, mirroredStartTarget);
            targets.add(target);
            previousTargetCenter = centerOf(target);
        }
        benchmarkTargets = List.copyOf(targets);
        enterBenchmarkReadyStage(BenchmarkStage.MOUSE_READY, pointer);
        DiagnosticLogger.log("TargetPractice benchmark prepared trialsPerMethod=" +
                             benchmarkTargets.size() + " start=" +
                             benchmarkStartTarget);
    }

    private void enterBenchmarkReadyStage(BenchmarkStage readyStage,
                                          CursorPoint pointer) {
        benchmarkStage = readyStage;
        benchmarkTargetIndex = 0;
        benchmarkStartTargetEnteredNanos = -1;
        benchmarkStartTargetArmed =
                pointer == null ||
                !startTargetFor(readyStage).contains(pointer.x(), pointer.y());
        currentTarget = startTargetFor(readyStage);
        currentTrial = null;
        nextTargetNanos = 0;
        lastResult = null;
        DiagnosticLogger.log("TargetPractice benchmark ready stage=" + readyStage);
        RuntimeDiagnostics.setPracticeState("benchmark-" +
                readyStage.name().toLowerCase(Locale.ROOT));
        requestRepaint();
    }

    private void pollBenchmarkStart(CursorPoint pointer, long now) {
        if (pointer == null)
            return;
        // The Mousemaster round must be explicitly started by selecting S with a
        // Mousemaster hint. Physical mouse movement cannot dismiss the transition.
        if (benchmarkStage == BenchmarkStage.MOUSEMASTER_READY)
            return;
        boolean inside = currentTarget.contains(pointer.x(), pointer.y());
        if (!benchmarkStartTargetArmed) {
            if (!inside)
                benchmarkStartTargetArmed = true;
            return;
        }
        if (!inside) {
            benchmarkStartTargetEnteredNanos = -1;
            return;
        }
        if (benchmarkStartTargetEnteredNanos == -1) {
            benchmarkStartTargetEnteredNanos = now;
            return;
        }
        if (now - benchmarkStartTargetEnteredNanos <
            options.dwellMillis() * 1_000_000L)
            return;

        beginBenchmarkRound(now);
    }

    private void hintSelected(int x, int y) {
        if (!options.benchmark() || sessionComplete ||
            benchmarkStage != BenchmarkStage.MOUSEMASTER_READY ||
            currentTarget == null || !currentTarget.contains(x, y))
            return;
        DiagnosticLogger.log("TargetPractice Mousemaster start target selected by hint at (" +
                             x + ", " + y + ")");
        beginBenchmarkRound(System.nanoTime());
    }

    private void recordModeChange(String previousMode, String newMode,
                                  boolean previousHintMode,
                                  boolean newHintMode, long nanoTime) {
        TrialTracker trial = currentTrial;
        if (trial == null)
            return;
        trial.recordModeChange(previousHintMode, newHintMode, nanoTime);
        trial.addTelemetry("PracticeTelemetry event=mode session=" +
                           diagnosticSessionId + " trial=" + trial.index +
                           " method=" + diagnosticMethod() +
                           " t=" + trial.elapsedMillis(nanoTime) + "ms" +
                           " from=" + previousMode + " to=" + newMode +
                           " hint=" + newHintMode +
                           " hintEntries=" + trial.hintModeEntryCount);
    }

    private void recordHintInput(HintInputEvent event) {
        TrialTracker trial = currentTrial;
        if (trial == null)
            return;
        trial.recordHintInput(event);
        String resolvedLabel = event.resolvedKey() == null ? "none" :
                quote(event.resolvedKey().hintLabel());
        String physicalKey = event.physicalKey() == null ? "none" :
                quote(event.physicalKey().name());
        trial.addTelemetry("PracticeTelemetry event=hint-input session=" +
                           diagnosticSessionId + " trial=" + trial.index +
                           " method=" + diagnosticMethod() +
                           " t=" + trial.elapsedMillis(event.nanoTime()) + "ms" +
                           " sinceHintOpen=" +
                           telemetryMillis(trial.sinceHintOpenMillis(
                                   event.nanoTime())) +
                           " sincePreviousHintKey=" +
                           telemetryMillis(trial.sincePreviousHintKeyMillis()) +
                           " mode=" + event.modeName() +
                           " physical=" + physicalKey +
                           " label=" + resolvedLabel +
                           " shiftHeld=" + event.shiftPressed() +
                           " outcome=" + event.outcome().name().toLowerCase(Locale.ROOT) +
                           " sequence=" + labels(event.sequenceAfter()) +
                           " matchingHints=" + event.matchingHintCount() +
                           " hintKeys=" + trial.hintKeyCount +
                           " corrections=" + trial.correctionCount +
                           " invalid=" + trial.invalidHintKeyCount);
    }

    private void recordHintSelection(int x, int y, long nanoTime) {
        TrialTracker trial = currentTrial;
        if (trial == null)
            return;
        CursorPoint pointer = new CursorPoint(x, y);
        trial.recordHintSelection(pointer, nanoTime);
        trial.addTelemetry("PracticeTelemetry event=hint-selected session=" +
                           diagnosticSessionId + " trial=" + trial.index +
                           " method=" + diagnosticMethod() +
                           " t=" + trial.elapsedMillis(nanoTime) + "ms" +
                           " pointer=" + pointer +
                           " insideTarget=" +
                           trial.target.contains(pointer.x(), pointer.y()) +
                           " sequence=" + labels(trial.selectedHintSequence));
    }

    private String diagnosticMethod() {
        return options.benchmark() ?
                benchmarkStage.name().toLowerCase(Locale.ROOT) : "practice";
    }

    private static String labels(List<Key> keys) {
        return keys.stream()
                   .map(Key::hintLabel)
                   .map(TargetPracticeApplication::quote)
                   .toList()
                   .toString();
    }

    private static String quote(String value) {
        if (value == null)
            return "none";
        return '"' + value.replace("\\", "\\\\")
                          .replace("\"", "\\\"") + '"';
    }

    private void beginBenchmarkRound(long now) {
        benchmarkStage = benchmarkStage == BenchmarkStage.MOUSE_READY ?
                BenchmarkStage.MOUSE_RUNNING : BenchmarkStage.MOUSEMASTER_RUNNING;
        benchmarkTargetIndex = 0;
        benchmarkStartTargetEnteredNanos = -1;
        currentTarget = null;
        currentTrial = null;
        nextTargetNanos =
                now + BENCHMARK_ROUND_START_DELAY_MS * 1_000_000L;
        DiagnosticLogger.log("TargetPractice benchmark round started stage=" +
                             benchmarkStage);
        RuntimeDiagnostics.setPracticeState("benchmark-" +
                benchmarkStage.name().toLowerCase(Locale.ROOT));
        requestRepaint();
    }

    private void beginNextTrial(long now) {
        CursorPoint pointer = currentPointer();
        TargetPracticeStats activeStats = activeStats();
        currentTarget = options.benchmark() ?
                targetFor(benchmarkStage, benchmarkTargetIndex) : randomTarget(pointer);
        int trialIndex = options.benchmark() ? benchmarkTargetIndex + 1 :
                activeStats.completedTrials().size() + activeStats.skippedTrials() + 1;
        DiagnosticLogger.log("TargetPractice beginTrial index=" +
                             trialIndex +
                             (options.benchmark() ? " stage=" + benchmarkStage : "") +
                             " pointer=" + pointer +
                             " target=" + currentTarget);
        currentTrial =
                new TrialTracker(trialIndex, currentTarget, pointer, now);
        currentTrial.addTelemetry("PracticeTelemetry event=trial-begin session=" +
                                  diagnosticSessionId + " trial=" + trialIndex +
                                  " method=" + diagnosticMethod() +
                                  " pointer=" + pointer +
                                  " target=" + currentTarget +
                                  " directDistance=" +
                                  String.format(Locale.ROOT, "%.1fpx",
                                          currentTrial.directDistanceToTargetCenter()));
        nextTargetNanos = 0;
        requestRepaint();
    }

    private TargetBox randomTarget(CursorPoint pointer,
                                   TargetBox... excludedTargets) {
        int targetSize = randomTargetSize();
        List<PlacementRange> placementRanges =
                targetAreas.stream()
                           .map(targetArea -> targetPlacementRange(targetArea,
                                   targetSize, TARGET_MARGIN))
                           .toList();

        TargetBox fallback = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            PlacementRange range =
                    placementRanges.get(random.nextInt(placementRanges.size()));
            TargetBox target = new TargetBox(
                    randomInt(range.minimumX(), range.maximumX()),
                    randomInt(range.minimumY(), range.maximumY()),
                    targetSize, targetSize);
            if (fallback == null)
                fallback = target;
            boolean containsPointer =
                    pointer != null && target.contains(pointer.x(), pointer.y());
            boolean overlapsExcludedTarget = false;
            for (TargetBox excludedTarget : excludedTargets) {
                if (overlaps(target, excludedTarget)) {
                    overlapsExcludedTarget = true;
                    break;
                }
            }
            if (!containsPointer && !overlapsExcludedTarget)
                return target;
        }
        return Objects.requireNonNull(fallback);
    }

    private static boolean overlaps(TargetBox first, TargetBox second) {
        return first.x() < second.x() + second.width() &&
               first.x() + first.width() > second.x() &&
               first.y() < second.y() + second.height() &&
               first.y() + first.height() > second.y();
    }

    private static CursorPoint centerOf(TargetBox target) {
        return new CursorPoint((int) Math.round(target.centerX()),
                (int) Math.round(target.centerY()));
    }

    private TargetBox startTargetFor(BenchmarkStage stage) {
        return stage == BenchmarkStage.MOUSEMASTER_READY ?
                mirroredTarget(benchmarkStartTarget) : benchmarkStartTarget;
    }

    private TargetBox targetFor(BenchmarkStage stage, int index) {
        TargetBox target = benchmarkTargets.get(index);
        return stage == BenchmarkStage.MOUSEMASTER_RUNNING ?
                mirroredTarget(target) : target;
    }

    private TargetBox mirroredTarget(TargetBox target) {
        Rectangle targetArea = targetAreas.stream()
                                          .filter(area -> area.contains(
                                                  target.centerX(), target.centerY()))
                                          .findFirst()
                                          .orElse(practiceBounds);
        return mirrorTargetWithinArea(target, targetArea);
    }

    static PlacementRange targetPlacementRange(Rectangle targetArea,
                                                int targetSize, int margin) {
        int minimumX = targetArea.x() + margin;
        int maximumX = targetArea.x() + targetArea.width() - targetSize - margin;
        int minimumY = targetArea.y() + margin;
        int maximumY = targetArea.y() + targetArea.height() - targetSize - margin;
        if (maximumX < minimumX) {
            minimumX = targetArea.x();
            maximumX = Math.max(targetArea.x(),
                    targetArea.x() + targetArea.width() - targetSize);
        }
        if (maximumY < minimumY) {
            minimumY = targetArea.y();
            maximumY = Math.max(targetArea.y(),
                    targetArea.y() + targetArea.height() - targetSize);
        }
        return new PlacementRange(minimumX, maximumX, minimumY, maximumY);
    }

    static TargetBox mirrorTargetWithinArea(TargetBox target,
                                            Rectangle targetArea) {
        int relativeX = target.x() - targetArea.x();
        int mirroredX = targetArea.x() + targetArea.width() -
                        relativeX - target.width();
        return new TargetBox(mirroredX, target.y(), target.width(), target.height());
    }

    private int randomTargetSize() {
        int minimumSize = Math.max(1, maxTargetSize * 3 / 4);
        return randomInt(minimumSize, maxTargetSize);
    }

    private int randomInt(int inclusiveMin, int inclusiveMax) {
        if (inclusiveMax <= inclusiveMin)
            return inclusiveMin;
        return inclusiveMin + random.nextInt(inclusiveMax - inclusiveMin + 1);
    }

    private CursorPoint currentPointer() {
        if (Os.macos) {
            QPoint mousePosition = QCursor.pos();
            try {
                return new CursorPoint(mousePosition.x(), mousePosition.y());
            }
            finally {
                mousePosition.dispose();
            }
        }
        if (!Os.windows)
            return null;
        WinDef.POINT mousePosition = new WinDef.POINT();
        return User32.INSTANCE.GetCursorPos(mousePosition) ?
                new CursorPoint(mousePosition.x, mousePosition.y) :
                null;
    }

    private void pollStandaloneLeftButton(long now) {
        boolean pressed;
        if (Os.macos)
            pressed = CoreGraphics.INSTANCE.CGEventSourceButtonState(
                    CoreGraphics.hidSystemState, CoreGraphics.leftButton);
        else if (Os.windows)
            pressed = User32.INSTANCE.GetAsyncKeyState(1) < 0;
        else
            return;
        if (pressed && !wasStandaloneLeftButtonPressed) {
            CursorPoint pointer = currentPointer();
            if (pointer != null)
                leftClick(pointer.x(), pointer.y(), now);
        }
        wasStandaloneLeftButtonPressed = pressed;
    }

    private void completeCurrentTrial(long now, CursorPoint pointer,
                                      CompletionReason completionReason) {
        if (currentTrial == null)
            return;
        TrialTracker completedTrial = currentTrial;
        TrialResult result = completedTrial.finish(pointer, now);
        TargetPracticeStats activeStats = activeStats();
        activeStats.recordHit(result);
        lastResult = result;
        logCompletedTrial(completedTrial, result, completionReason, now);
        currentTrial = null;
        currentTarget = null;
        if (options.benchmark()) {
            benchmarkTargetIndex++;
            if (benchmarkTargetIndex >= benchmarkTargets.size())
                completeBenchmarkRound(pointer);
            else
                nextTargetNanos = now + options.nextDelayMillis() * 1_000_000L;
            requestRepaint();
            return;
        }
        if (options.maxTrials() > 0 && stats.completedTrials().size() >= options.maxTrials())
            finishSession();
        else
            nextTargetNanos = now + options.nextDelayMillis() * 1_000_000L;
        requestRepaint();
    }

    private void logCompletedTrial(TrialTracker trial, TrialResult result,
                                   CompletionReason completionReason, long now) {
        trial.addTelemetry("PracticeTelemetry event=trial-complete session=" +
                           diagnosticSessionId + " trial=" + trial.index +
                           " method=" + diagnosticMethod() +
                           " completion=" +
                           completionReason.name().toLowerCase(Locale.ROOT) +
                           " total=" + result.elapsedMillis() + "ms" +
                           " targetEntry=" +
                           telemetryMillis(trial.targetEntryMillis()) +
                           " activateHint=" +
                           telemetryMillis(trial.hintActivationMillis()) +
                           " firstKeyAfterHint=" +
                           telemetryMillis(trial.firstKeyAfterHintMillis()) +
                           " hintEntry=" +
                           telemetryMillis(trial.hintEntryMillis()) +
                           " selectionToTarget=" +
                           telemetryMillis(trial.selectionToTargetEntryMillis()) +
                           " selectionToComplete=" +
                           telemetryMillis(trial.selectionToCompletionMillis(now)) +
                           " hintEntries=" + trial.hintModeEntryCount +
                           " hintKeys=" + trial.hintKeyCount +
                           " shiftedHintKeys=" + trial.shiftedHintKeyCount +
                           " corrections=" + trial.correctionCount +
                           " invalid=" + trial.invalidHintKeyCount +
                           " missedSelections=" +
                           trial.missedHintSelectionCount +
                           " sequence=" + labels(trial.selectedHintSequence) +
                           " selectedPointer=" + trial.hintSelectedPointer +
                           " pointer=" +
                           new CursorPoint(result.acquiredX(), result.acquiredY()) +
                           " centerError=" +
                           String.format(Locale.ROOT, "%.1fpx",
                                   result.centerErrorPixels()) +
                           " path=" +
                           String.format(Locale.ROOT, "%.1fpx",
                                   result.pathLengthPixels()) +
                           " efficiency=" +
                           String.format(Locale.ROOT, "%.1f%%",
                                   result.pathEfficiencyPercent()));
        DiagnosticLogger.logBatch(trial.telemetryEvents);
    }

    private static String telemetryMillis(long millis) {
        return millis < 0 ? "na" : millis + "ms";
    }

    private TargetPracticeStats activeStats() {
        if (!options.benchmark())
            return stats;
        return switch (benchmarkStage) {
            case MOUSE_READY, MOUSE_RUNNING -> mouseBenchmarkStats;
            case MOUSEMASTER_READY, MOUSEMASTER_RUNNING, COMPLETE ->
                    mousemasterBenchmarkStats;
        };
    }

    private void completeBenchmarkRound(CursorPoint pointer) {
        DiagnosticLogger.log("TargetPractice benchmark round completed stage=" +
                             benchmarkStage + " trials=" +
                             activeStats().completedTrials().size());
        if (benchmarkStage == BenchmarkStage.MOUSE_RUNNING) {
            enterBenchmarkReadyStage(BenchmarkStage.MOUSEMASTER_READY, pointer);
            return;
        }
        benchmarkStage = BenchmarkStage.COMPLETE;
        finishSession();
    }

    private void finishSession() {
        sessionComplete = true;
        currentTrial = null;
        currentTarget = null;
        if (options.csvPath() != null)
            writeCsv(options.csvPath());
        printConsoleSummary();
        logDiagnosticSummary("complete");
        RuntimeDiagnostics.setPracticeState(options.benchmark() ?
                "benchmark-complete" : "practice-complete");
        requestRepaint();
    }

    private void writeCsv(Path csvPath) {
        try {
            Path absolutePath = csvPath.toAbsolutePath();
            Path parent = absolutePath.getParent();
            if (parent != null)
                Files.createDirectories(parent);
            Files.writeString(absolutePath,
                    options.benchmark() ? benchmarkCsv() : stats.toCsv(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("Could not save target practice CSV", e);
        }
    }

    private String benchmarkCsv() {
        return TargetPracticeStats.benchmarkCsv(mouseBenchmarkStats,
                mousemasterBenchmarkStats);
    }

    private void exit() {
        if (closed)
            return;
        DiagnosticLogger.log("TargetPractice exit begin completed=" +
                             (options.benchmark() ?
                                     "mouse:" + mouseBenchmarkStats.completedTrials().size() +
                                     ",mousemaster:" +
                                     mousemasterBenchmarkStats.completedTrials().size() :
                                     stats.completedTrials().size()) +
                             " skipped=" +
                             (options.benchmark() ?
                                     mouseBenchmarkStats.skippedTrials() +
                                     mousemasterBenchmarkStats.skippedTrials() :
                                     stats.skippedTrials()));
        if (currentTrial != null) {
            long now = System.nanoTime();
            currentTrial.addTelemetry(
                    "PracticeTelemetry event=trial-aborted session=" +
                    diagnosticSessionId + " trial=" + currentTrial.index +
                    " method=" + diagnosticMethod() + " elapsed=" +
                    currentTrial.elapsedMillis(now) + "ms" +
                    " hintEntries=" + currentTrial.hintModeEntryCount +
                    " hintKeys=" + currentTrial.hintKeyCount +
                    " corrections=" + currentTrial.correctionCount +
                    " invalid=" + currentTrial.invalidHintKeyCount +
                    " missedSelections=" +
                    currentTrial.missedHintSelectionCount);
            DiagnosticLogger.logBatch(currentTrial.telemetryEvents);
        }
        closed = true;
        if (options.csvPath() != null)
            writeCsv(options.csvPath());
        printConsoleSummary();
        logDiagnosticSummary("exit");
        if (window != null) {
            window.hide();
            window.dispose();
            window = null;
        }
        if (embeddedApplication == this)
            embeddedApplication = null;
        RuntimeDiagnostics.setPracticeState("closed");
        DiagnosticLogger.log("TargetPractice exit complete exitProcessOnClose=" +
                             exitProcessOnClose);
        if (exitProcessOnClose) {
            QApplication.shutdown();
            System.exit(0);
        }
    }

    private void logDiagnosticSummary(String reason) {
        if (diagnosticSummaryLogged)
            return;
        diagnosticSummaryLogged = true;
        if (options.benchmark()) {
            DiagnosticLogger.log("PracticeTelemetry event=session-summary session=" +
                                 diagnosticSessionId + " reason=" + reason +
                                 " benchmark=true " +
                                 diagnosticSummary("mouse", mouseBenchmarkStats.summary()) +
                                 " " + diagnosticSummary("mousemaster",
                                         mousemasterBenchmarkStats.summary()));
        }
        else {
            DiagnosticLogger.log("PracticeTelemetry event=session-summary session=" +
                                 diagnosticSessionId + " reason=" + reason +
                                 " benchmark=false " +
                                 diagnosticSummary("practice", stats.summary()));
        }
    }

    private static String diagnosticSummary(String prefix, SessionSummary summary) {
        if (summary.empty())
            return prefix + "Completed=0 " + prefix + "Skipped=" +
                   summary.skippedTrials();
        return prefix + "Completed=" + summary.completedTrials() +
               " " + prefix + "Skipped=" + summary.skippedTrials() +
               " " + prefix + "Average=" +
               String.format(Locale.ROOT, "%.1fms", summary.averageMillis()) +
               " " + prefix + "Median=" +
               String.format(Locale.ROOT, "%.1fms", summary.medianMillis()) +
               " " + prefix + "P90=" +
               String.format(Locale.ROOT, "%.1fms", summary.p90Millis()) +
               " " + prefix + "Best=" + summary.bestMillis() + "ms" +
               " " + prefix + "Worst=" + summary.worstMillis() + "ms";
    }

    private void requestRepaint() {
        if (window != null)
            // Queue and coalesce painting into QApplication.processEvents(), where
            // the macOS autorelease-pool scope can release AppKit temporaries.
            window.update();
    }

    private void printConsoleSummary() {
        if (options.benchmark()) {
            printBenchmarkConsoleSummary();
            return;
        }
        SessionSummary summary = stats.summary();
        System.out.println("Mousemaster target practice");
        System.out.println("Completed: " + summary.completedTrials() +
                           "  Skipped: " + summary.skippedTrials());
        if (!summary.empty()) {
            System.out.println("Average: " + formatMillis(summary.averageMillis()) +
                               "  Median: " + formatMillis(summary.medianMillis()) +
                               "  P90: " + formatMillis(summary.p90Millis()));
            System.out.println("Best: " + formatMillis(summary.bestMillis()) +
                               "  Worst: " + formatMillis(summary.worstMillis()) +
                               "  Std dev: " +
                               formatMillis(summary.standardDeviationMillis()));
            System.out.println(String.format(Locale.ROOT,
                    "Center error: %.1f px  Efficiency: %.0f%%  Speed: %.0f px/s",
                    summary.averageCenterErrorPixels(),
                    summary.averagePathEfficiencyPercent(),
                    summary.averageSpeedPixelsPerSecond()));
        }
    }

    private void printBenchmarkConsoleSummary() {
        SessionSummary mouse = mouseBenchmarkStats.summary();
        SessionSummary mousemaster = mousemasterBenchmarkStats.summary();
        System.out.println("Mousemaster target benchmark");
        System.out.println(summaryLine("Mouse", mouse));
        System.out.println(summaryLine("Mousemaster", mousemaster));
        if (!mouse.empty() && !mousemaster.empty())
            System.out.println(benchmarkComparisonLine(mouse, mousemaster));
    }

    private static String summaryLine(String method, SessionSummary summary) {
        if (summary.empty())
            return method + ": no completed targets";
        return method + ": average " + formatMillis(summary.averageMillis()) +
               ", median " + formatMillis(summary.medianMillis()) +
               ", center error " +
               String.format(Locale.ROOT, "%.1f px",
                       summary.averageCenterErrorPixels());
    }

    private static String benchmarkComparisonLine(SessionSummary mouse,
                                                  SessionSummary mousemaster) {
        double mouseAverage = mouse.averageMillis();
        double mousemasterAverage = mousemaster.averageMillis();
        if (mouseAverage == 0 || mousemasterAverage == 0)
            return "Timing comparison unavailable";
        double changePercent =
                (mouseAverage - mousemasterAverage) / mouseAverage * 100.0;
        if (Math.abs(changePercent) < 0.5)
            return "Average acquisition time is effectively tied";
        return "Mousemaster is " +
               String.format(Locale.ROOT, "%.1f%% ", Math.abs(changePercent)) +
               (changePercent > 0 ? "faster" : "slower") + " than the mouse";
    }

    private static String formatMillis(double millis) {
        if (millis <= 0)
            return "—";
        if (millis < 1000)
            return String.format(Locale.ROOT, "%.0f ms", millis);
        return String.format(Locale.ROOT, "%.2f s", millis / 1000.0);
    }

    private final class PracticeWindow extends QWidget {

        @Override
        protected void paintEvent(QPaintEvent event) {
            RuntimeDiagnostics.practicePainted();
            QPainter painter = new QPainter(this);
            try {
                painter.setRenderHint(QPainter.RenderHint.Antialiasing, true);
                drawClickCaptureBackground(painter);
                drawBenchmarkTransition(painter);
                drawTarget(painter);
                drawBenchmarkStatus(painter);
                drawCompletion(painter);
            } finally {
                painter.end();
                painter.dispose();
            }
        }

        private void drawClickCaptureBackground(QPainter painter) {
            painter.fillRect(0, 0, width(), height(), clickCaptureBackground);
        }

        private void drawBenchmarkTransition(QPainter painter) {
            if (!options.benchmark() || sessionComplete ||
                benchmarkStage != BenchmarkStage.MOUSEMASTER_READY)
                return;

            painter.fillRect(0, 0, width(), height(), transitionVeil);
            int panelWidth = Math.min(760, Math.max(320, width() - 80));
            int panelHeight = 270;
            int panelX = (width() - panelWidth) / 2;
            int panelY = (height() - panelHeight) / 2;

            QBrush panelBrush = new QBrush(transitionPanel);
            painter.setBrush(panelBrush);
            QPen panelPen = new QPen(success);
            panelPen.setWidth(3);
            painter.setPen(panelPen);
            painter.drawRoundedRect(panelX, panelY, panelWidth, panelHeight, 18, 18);
            panelBrush.dispose();
            panelPen.dispose();

            drawCenteredPanelLine(painter, "MOUSE ROUND COMPLETE",
                    panelY + 28, 28, true, success);
            drawCenteredPanelLine(painter,
                    benchmarkUiSummary("Mouse", mouseBenchmarkStats.summary()),
                    panelY + 76, 14, false, infoForeground);
            drawCenteredPanelLine(painter, "NEXT: MOUSEMASTER",
                    panelY + 125, 21, true, targetBorder);
            drawCenteredPanelLine(painter, "Take your hand off the physical mouse.",
                    panelY + 172, 15, false, infoForeground);
            drawCenteredPanelLine(painter,
                    "Press F and select the S target to begin. This move is not timed.",
                    panelY + 205, 15, true, infoForeground);
        }

        private void drawCenteredPanelLine(QPainter painter, String text, int top,
                                           int fontSize, boolean bold,
                                           QColor color) {
            QFont font = new QFont("Arial", fontSize);
            font.setBold(bold);
            painter.setFont(font);
            painter.setPen(color);
            QFontMetrics metrics = new QFontMetrics(font);
            painter.drawText((width() - metrics.horizontalAdvance(text)) / 2,
                    top + metrics.ascent(), text);
            metrics.dispose();
            font.dispose();
        }

        private void drawTarget(QPainter painter) {
            if (currentTarget == null)
                return;
            int x = currentTarget.x() - practiceBounds.x();
            int y = currentTarget.y() - practiceBounds.y();
            int w = currentTarget.width();
            int h = currentTarget.height();
            boolean compactTarget = maxTargetSize < DEFAULT_TARGET_SIZE;
            int cornerRadius = compactTarget ? Math.max(6, Math.min(w, h) / 5) : 18;

            painter.setPen(Qt.PenStyle.NoPen);
            QBrush targetBrush = new QBrush(targetFill);
            painter.setBrush(targetBrush);
            painter.drawRoundedRect(x, y, w, h, cornerRadius, cornerRadius);
            targetBrush.dispose();

            QPen borderPen = new QPen(targetBorder);
            borderPen.setWidth(compactTarget ? 2 : 4);
            painter.setPen(borderPen);
            painter.setBrush(Qt.BrushStyle.NoBrush);
            painter.drawRoundedRect(x, y, w, h, cornerRadius, cornerRadius);
            borderPen.dispose();

            QPen centerPen = new QPen(targetCenter);
            centerPen.setWidth(compactTarget ? 1 : 2);
            painter.setPen(centerPen);
            int centerX = (int) Math.round(currentTarget.centerX()) - practiceBounds.x();
            int centerY = (int) Math.round(currentTarget.centerY()) - practiceBounds.y();
            painter.drawLine(centerX - w / 4, centerY, centerX + w / 4, centerY);
            painter.drawLine(centerX, centerY - h / 4, centerX, centerY + h / 4);
            centerPen.dispose();

            painter.setPen(Qt.PenStyle.NoPen);
            QBrush centerBrush = new QBrush(targetCenter);
            painter.setBrush(centerBrush);
            int centerDotSize = compactTarget ? 4 : 8;
            painter.drawEllipse(centerX - centerDotSize / 2,
                    centerY - centerDotSize / 2, centerDotSize, centerDotSize);
            centerBrush.dispose();

            int labelFontSize = compactTarget ? Math.max(10, w / 3) :
                    Math.max(18, w / 4);
            QFont labelFont = new QFont("Arial", labelFontSize);
            painter.setFont(labelFont);
            painter.setPen(targetCenter);
            String label = options.benchmark() && benchmarkStage.ready() ? "S" :
                    String.valueOf(activeStats().completedTrials().size() + 1);
            QFontMetrics metrics = new QFontMetrics(labelFont);
            painter.drawText(centerX - metrics.horizontalAdvance(label) / 2,
                    centerY + metrics.ascent() / 2 - 5, label);
            metrics.dispose();
            labelFont.dispose();

            drawStatsPill(painter, x, y, w, h);
        }

        private String statsLine(SessionSummary summary) {
            String prefix = options.benchmark() ? benchmarkStage.methodLabel() + "  " : "";
            if (summary.empty())
                return prefix + "hits 0" +
                       (options.benchmark() ? "/" + benchmarkTargets.size() : "");
            return prefix + "hits " + summary.completedTrials() +
                   (options.benchmark() ? "/" + benchmarkTargets.size() :
                           (options.maxTrials() > 0 ? "/" + options.maxTrials() : "")) +
                   "  last " +
                   (lastResult == null ? "—" : formatMillis(lastResult.elapsedMillis())) +
                   "  avg " + formatMillis(summary.averageMillis()) +
                   "  err " +
                   String.format(Locale.ROOT, "%.0fpx",
                           summary.averageCenterErrorPixels());
        }

        private void drawStatsPill(QPainter painter, int targetX, int targetY,
                                   int targetWidth, int targetHeight) {
            drawPill(painter, statsLine(activeStats().summary()), targetX,
                    targetY + targetHeight + 8, targetWidth);
        }

        private void drawBenchmarkStatus(QPainter painter) {
            if (!options.benchmark() || sessionComplete)
                return;
            String text = switch (benchmarkStage) {
                case MOUSE_READY ->
                        "MOUSE ROUND — move the physical mouse into S to begin";
                case MOUSE_RUNNING ->
                        "MOUSE ROUND — left-click each target  " +
                        (mouseBenchmarkStats.completedTrials().size() + 1) + "/" +
                        benchmarkTargets.size();
                case MOUSEMASTER_READY ->
                        "MOUSE ROUND COMPLETE — F-select S to begin Mousemaster";
                case MOUSEMASTER_RUNNING ->
                        "MOUSEMASTER ROUND — F-select and left-click each target  " +
                        (mousemasterBenchmarkStats.completedTrials().size() + 1) + "/" +
                        benchmarkTargets.size();
                case COMPLETE -> "";
            };
            drawPill(painter, text, width() / 2, 20, 0);
        }

        private void drawCompletion(QPainter painter) {
            if (!sessionComplete)
                return;
            if (options.benchmark()) {
                drawBenchmarkCompletion(painter);
                return;
            }
            SessionSummary summary = stats.summary();
            String text = "complete  hits " + summary.completedTrials() +
                          "  avg " + formatMillis(summary.averageMillis()) +
                          "  median " + formatMillis(summary.medianMillis());
            drawPill(painter, text, width() / 2, height() / 2, 0);
        }

        private void drawBenchmarkCompletion(QPainter painter) {
            SessionSummary mouse = mouseBenchmarkStats.summary();
            SessionSummary mousemaster = mousemasterBenchmarkStats.summary();
            int centerY = height() / 2;
            drawPill(painter,
                    "BENCHMARK COMPLETE — " + benchmarkTargets.size() +
                    " matched targets per method",
                    width() / 2, centerY - 70, 0);
            drawPill(painter, benchmarkUiSummary("Mouse", mouse),
                    width() / 2, centerY - 25, 0);
            drawPill(painter, benchmarkUiSummary("Mousemaster", mousemaster),
                    width() / 2, centerY + 20, 0);
            drawPill(painter, benchmarkComparisonLine(mouse, mousemaster),
                    width() / 2, centerY + 65, 0);
        }

        private String benchmarkUiSummary(String method, SessionSummary summary) {
            return method + "  avg " + formatMillis(summary.averageMillis()) +
                   "  median " + formatMillis(summary.medianMillis()) +
                   "  p90 " + formatMillis(summary.p90Millis()) +
                   "  error " + String.format(Locale.ROOT, "%.1fpx",
                           summary.averageCenterErrorPixels());
        }

        private void drawPill(QPainter painter, String text, int preferredX,
                              int preferredY, int anchorWidth) {
            QFont font = new QFont("Arial", 11);
            painter.setFont(font);
            QFontMetrics metrics = new QFontMetrics(font);
            int paddingX = 9;
            int paddingY = 5;
            int pillWidth = metrics.horizontalAdvance(text) + paddingX * 2;
            int pillHeight = metrics.height() + paddingY * 2;
            int x = anchorWidth > 0 ?
                    preferredX + Math.max(0, (anchorWidth - pillWidth) / 2) :
                    preferredX - pillWidth / 2;
            int y = preferredY;
            if (y + pillHeight > height() - 4)
                y = preferredY - pillHeight - maxTargetSize - 16;
            x = Math.max(4, Math.min(x, width() - pillWidth - 4));
            y = Math.max(4, Math.min(y, height() - pillHeight - 4));

            painter.setPen(Qt.PenStyle.NoPen);
            QBrush infoBrush = new QBrush(infoBackground);
            painter.setBrush(infoBrush);
            painter.drawRoundedRect(x, y, pillWidth, pillHeight, 9, 9);
            infoBrush.dispose();

            painter.setPen(sessionComplete ? success : infoForeground);
            painter.drawText(x + paddingX, y + paddingY + metrics.ascent(), text);
            metrics.dispose();
            font.dispose();
        }
    }

    record PlacementRange(int minimumX, int maximumX,
                          int minimumY, int maximumY) {
    }

    private record DisplayArea(Rectangle screenBounds, Rectangle targetBounds) {
    }

    private record PracticeGeometry(Rectangle overlayBounds,
                                    List<Rectangle> targetAreas) {

        private PracticeGeometry {
            targetAreas = List.copyOf(targetAreas);
            if (targetAreas.isEmpty())
                throw new IllegalArgumentException(
                        "Target practice requires at least one target area");
        }
    }

    private record CursorPoint(int x, int y) {

        private double distance(CursorPoint other) {
            return Math.hypot(x - other.x, y - other.y);
        }
    }

    private enum BenchmarkStage {
        MOUSE_READY("Mouse"),
        MOUSE_RUNNING("Mouse"),
        MOUSEMASTER_READY("Mousemaster"),
        MOUSEMASTER_RUNNING("Mousemaster"),
        COMPLETE("Mousemaster");

        private final String methodLabel;

        BenchmarkStage(String methodLabel) {
            this.methodLabel = methodLabel;
        }

        private boolean ready() {
            return this == MOUSE_READY || this == MOUSEMASTER_READY;
        }

        private String methodLabel() {
            return methodLabel;
        }
    }

    private enum CompletionReason {
        DWELL,
        CLICK
    }

    private static final class TrialTracker {

        private final int index;
        private final TargetBox target;
        private final long startNanos;
        private final CursorPoint startPointer;
        private CursorPoint lastPointer;
        private double pathLengthPixels;
        private int sampleCount;
        private long enteredTargetNanos = -1;
        private long firstHintModeEnteredNanos = -1;
        private long latestHintModeEnteredNanos = -1;
        private long firstHintKeyNanos = -1;
        private long lastHintKeyNanos = -1;
        private long lastHintKeyIntervalMillis = -1;
        private long hintSelectedNanos = -1;
        private CursorPoint hintSelectedPointer;
        private List<Key> selectedHintSequence = List.of();
        private final List<String> telemetryEvents = new ArrayList<>();
        private int hintModeEntryCount;
        private int hintKeyCount;
        private int shiftedHintKeyCount;
        private int correctionCount;
        private int invalidHintKeyCount;
        private int missedHintSelectionCount;

        private TrialTracker(int index, TargetBox target, CursorPoint startPointer,
                             long startNanos) {
            this.index = index;
            this.target = target;
            this.startPointer = startPointer == null ?
                    new CursorPoint((int) Math.round(target.centerX()),
                            (int) Math.round(target.centerY())) :
                    startPointer;
            lastPointer = this.startPointer;
            this.startNanos = startNanos;
        }

        private long elapsedMillis(long now) {
            return Math.max(0, (now - startNanos) / 1_000_000L);
        }

        private void addTelemetry(String event) {
            telemetryEvents.add(event);
        }

        private double directDistanceToTargetCenter() {
            return startPointer.distance(new CursorPoint(
                    (int) Math.round(target.centerX()),
                    (int) Math.round(target.centerY())));
        }

        private void recordModeChange(boolean previousHintMode,
                                      boolean newHintMode, long now) {
            if (newHintMode && !previousHintMode) {
                hintModeEntryCount++;
                latestHintModeEnteredNanos = now;
                lastHintKeyNanos = -1;
                lastHintKeyIntervalMillis = -1;
                if (firstHintModeEnteredNanos == -1)
                    firstHintModeEnteredNanos = now;
            }
        }

        private void recordHintInput(HintInputEvent event) {
            if (event.outcome() == HintInputEvent.Outcome.UNDO) {
                lastHintKeyIntervalMillis = lastHintKeyNanos == -1 ? -1 :
                        Math.max(0,
                                (event.nanoTime() - lastHintKeyNanos) / 1_000_000L);
                lastHintKeyNanos = event.nanoTime();
                correctionCount++;
                return;
            }
            hintKeyCount++;
            if (firstHintKeyNanos == -1)
                firstHintKeyNanos = event.nanoTime();
            lastHintKeyIntervalMillis = lastHintKeyNanos == -1 ? -1 :
                    Math.max(0, (event.nanoTime() - lastHintKeyNanos) / 1_000_000L);
            lastHintKeyNanos = event.nanoTime();
            if (event.resolvedKey() != null &&
                event.resolvedKey().staticName() != null &&
                event.resolvedKey().staticName().startsWith("hint-shifted-"))
                shiftedHintKeyCount++;
            if (event.outcome() == HintInputEvent.Outcome.INVALID ||
                event.outcome() == HintInputEvent.Outcome.UNRESOLVED)
                invalidHintKeyCount++;
            if (event.outcome() == HintInputEvent.Outcome.SELECTED) {
                hintSelectedNanos = event.nanoTime();
                selectedHintSequence = event.sequenceAfter();
            }
        }

        private void recordHintSelection(CursorPoint pointer, long now) {
            hintSelectedPointer = pointer;
            if (!target.contains(pointer.x(), pointer.y()))
                missedHintSelectionCount++;
            if (hintSelectedNanos == -1)
                hintSelectedNanos = now;
        }

        private long sinceHintOpenMillis(long now) {
            return latestHintModeEnteredNanos == -1 ? -1 :
                    Math.max(0, (now - latestHintModeEnteredNanos) / 1_000_000L);
        }

        private long sincePreviousHintKeyMillis() {
            return lastHintKeyIntervalMillis;
        }

        private long targetEntryMillis() {
            return between(startNanos, enteredTargetNanos);
        }

        private long hintActivationMillis() {
            return between(startNanos, firstHintModeEnteredNanos);
        }

        private long firstKeyAfterHintMillis() {
            return between(firstHintModeEnteredNanos, firstHintKeyNanos);
        }

        private long hintEntryMillis() {
            return between(firstHintKeyNanos, hintSelectedNanos);
        }

        private long selectionToTargetEntryMillis() {
            return between(hintSelectedNanos, enteredTargetNanos);
        }

        private long selectionToCompletionMillis(long now) {
            return between(hintSelectedNanos, now);
        }

        private static long between(long begin, long end) {
            return begin == -1 || end == -1 ? -1 :
                    Math.max(0, (end - begin) / 1_000_000L);
        }

        private void sample(CursorPoint pointer, long now) {
            sampleCount++;
            if (!pointer.equals(lastPointer)) {
                pathLengthPixels += lastPointer.distance(pointer);
                lastPointer = pointer;
            }
            if (target.contains(pointer.x(), pointer.y())) {
                if (enteredTargetNanos == -1)
                    enteredTargetNanos = now;
            }
            else {
                enteredTargetNanos = -1;
            }
        }

        private boolean dwellSatisfied(long now, int dwellMillis) {
            return enteredTargetNanos != -1 &&
                   now - enteredTargetNanos >= dwellMillis * 1_000_000L;
        }

        private TrialResult finish(CursorPoint pointer, long now) {
            sample(pointer, now);
            long elapsedMillis =
                    Math.max(0, (now - startNanos) / 1_000_000L);
            double minimumPath = startPointer.distance(pointer);
            return new TrialResult(index, target, elapsedMillis,
                    startPointer.x(), startPointer.y(), pointer.x(), pointer.y(),
                    Math.max(pathLengthPixels, minimumPath), sampleCount);
        }
    }

    private record Options(int targetSize,
                           int dwellMillis,
                           int nextDelayMillis,
                           int maxTrials,
                           Integer screenIndex,
                           boolean alwaysOnTop,
                           Path csvPath,
                           Long seed,
                           boolean benchmark,
                           boolean help) {

        private static Options parse(String[] args) {
            int targetSize = DEFAULT_TARGET_SIZE;
            int dwellMillis = 120;
            int nextDelayMillis = 300;
            int maxTrials = 0;
            Integer screenIndex = null;
            boolean alwaysOnTop = false;
            Path csvPath = null;
            Long seed = null;
            boolean benchmark = false;
            boolean help = false;

            for (String arg : args) {
                if (arg.equals("--help") || arg.equals("-h")) {
                    help = true;
                }
                else if (arg.startsWith("--target-size=")) {
                    targetSize = positiveInt(arg, "--target-size");
                }
                else if (arg.startsWith("--dwell-ms=")) {
                    dwellMillis = nonNegativeInt(arg, "--dwell-ms");
                }
                else if (arg.startsWith("--next-delay-ms=")) {
                    nextDelayMillis = nonNegativeInt(arg, "--next-delay-ms");
                }
                else if (arg.startsWith("--trials=")) {
                    maxTrials = nonNegativeInt(arg, "--trials");
                }
                else if (arg.equals("--screen=all") || arg.equals("--all-screens")) {
                    screenIndex = null;
                }
                else if (arg.startsWith("--screen=")) {
                    screenIndex = nonNegativeInt(arg, "--screen");
                }
                else if (arg.equals("--always-on-top")) {
                    alwaysOnTop = true;
                }
                else if (arg.startsWith("--csv=")) {
                    csvPath = Path.of(value(arg, "--csv"));
                }
                else if (arg.startsWith("--seed=")) {
                    seed = Long.parseLong(value(arg, "--seed"));
                }
                else if (arg.equals("--benchmark")) {
                    benchmark = true;
                }
                else {
                    throw new IllegalArgumentException("Unknown option: " + arg);
                }
            }
            if (benchmark && maxTrials == 0)
                maxTrials = TargetPracticeConfiguration.DEFAULT_BENCHMARK_TRIALS;
            return new Options(targetSize, dwellMillis, nextDelayMillis, maxTrials,
                    screenIndex, alwaysOnTop, csvPath, seed, benchmark, help);
        }

        private static Options embedded(boolean benchmark, int benchmarkTrials) {
            return new Options(Os.macos ? MACOS_EMBEDDED_TARGET_SIZE :
                            DEFAULT_TARGET_SIZE,
                    120, 300, benchmark ? benchmarkTrials : 0, null,
                    false, null, null, benchmark, false);
        }

        private static int positiveInt(String arg, String option) {
            int value = Integer.parseInt(value(arg, option));
            if (value <= 0)
                throw new IllegalArgumentException(option + " must be positive");
            return value;
        }

        private static int nonNegativeInt(String arg, String option) {
            int value = Integer.parseInt(value(arg, option));
            if (value < 0)
                throw new IllegalArgumentException(option + " cannot be negative");
            return value;
        }

        private static String value(String arg, String option) {
            String prefix = option + "=";
            if (!arg.startsWith(prefix) || arg.length() == prefix.length())
                throw new IllegalArgumentException("Expected " + prefix + "VALUE");
            return arg.substring(prefix.length());
        }
    }
}
