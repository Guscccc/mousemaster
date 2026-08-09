package mousemaster;

import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.User32;
import io.qt.core.QRect;
import io.qt.core.Qt;
import io.qt.gui.QBrush;
import io.qt.gui.QColor;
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
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;

import mousemaster.platform.windows.WindowsScreen;

public final class TargetPracticeApplication {

    private static final Logger logger =
            LoggerFactory.getLogger(TargetPracticeApplication.class);
    private static final int POLL_INTERVAL_MS = 16;
    private static final int TARGET_MARGIN = 16;
    private static TargetPracticeApplication embeddedApplication;

    private final Options options;
    private final boolean exitProcessOnClose;
    private final Random random;
    private final TargetPracticeStats stats = new TargetPracticeStats();
    private final QColor clickCaptureBackground = new QColor(0, 0, 0, 1);
    private final QColor infoBackground = new QColor(0, 0, 0, 165);
    private final QColor infoForeground = new QColor(245, 248, 252);
    private final QColor targetFill = new QColor(255, 99, 71, 76);
    private final QColor targetBorder = new QColor(255, 221, 87);
    private final QColor targetCenter = new QColor(255, 255, 255);
    private final QColor success = new QColor(76, 217, 100);
    private Rectangle practiceBounds;
    private PracticeWindow window;
    private TargetBox currentTarget;
    private TrialTracker currentTrial;
    private TrialResult lastResult;
    private long nextTargetNanos;
    private boolean sessionComplete;
    private boolean closed;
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
            QApplication.processEvents();
            app.updateFromOwner();
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public static boolean openFromMousemaster() {
        try {
            DiagnosticLogger.log("TargetPractice.openFromMousemaster begin existing=" +
                                 (embeddedApplication != null) +
                                 " existingOpen=" +
                                 (embeddedApplication != null &&
                                  embeddedApplication.isOpen()));
            if (embeddedApplication != null && embeddedApplication.isOpen()) {
                embeddedApplication.exit();
                DiagnosticLogger.log("TargetPractice existing window closed");
                return false;
            }
            TargetPracticeApplication application =
                    new TargetPracticeApplication(Options.embedded(), false);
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
                """);
    }

    private boolean isOpen() {
        return !closed && window != null && window.isVisible();
    }

    private void start() {
        DiagnosticLogger.log("TargetPractice.start begin options=" + options);
        closed = false;
        practiceBounds = choosePracticeBounds(options);
        DiagnosticLogger.log("TargetPractice bounds=" + practiceBounds);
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
        DiagnosticLogger.log("TargetPractice window.show visible=" + window.isVisible() +
                             " geometry=" + practiceBounds);
        showAndFocus();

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

    private static Rectangle choosePracticeBounds(Options options) {
        List<Screen> screens =
                WindowsScreen.findScreens()
                             .stream()
                             .sorted(Comparator.comparingInt(
                                             (Screen screen) -> screen.rectangle().x())
                                     .thenComparingInt(screen -> screen.rectangle().y()))
                             .toList();
        DiagnosticLogger.log("TargetPractice screens=" + screens.size() +
                             " " + screens);
        if (screens.isEmpty())
            throw new IllegalStateException("No screens found");
        if (options.screenIndex() != null) {
            int screenIndex = options.screenIndex();
            if (screenIndex < 0 || screenIndex >= screens.size())
                throw new IllegalArgumentException("No screen with index " + screenIndex);
            return screens.get(screenIndex).rectangle();
        }
        int left = screens.stream().mapToInt(screen -> screen.rectangle().x()).min().orElse(0);
        int top = screens.stream().mapToInt(screen -> screen.rectangle().y()).min().orElse(0);
        int right = screens.stream()
                           .mapToInt(screen -> screen.rectangle().x() +
                                               screen.rectangle().width())
                           .max().orElse(0);
        int bottom = screens.stream()
                            .mapToInt(screen -> screen.rectangle().y() +
                                                screen.rectangle().height())
                            .max().orElse(0);
        return new Rectangle(left, top, right - left, bottom - top);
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
        if (sessionComplete) {
            repaint();
            return;
        }
        if (currentTrial == null) {
            if (nextTargetNanos == 0 || now >= nextTargetNanos)
                beginNextTrial(now);
            repaint();
            return;
        }

        CursorPoint pointer = currentPointer();
        if (pointer == null)
            return;
        currentTrial.sample(pointer, now);
        if (currentTrial.dwellSatisfied(now, options.dwellMillis()))
            completeCurrentTrial(now, pointer);
        repaint();
    }

    private void beginNextTrial(long now) {
        CursorPoint pointer = currentPointer();
        currentTarget = randomTarget(pointer);
        DiagnosticLogger.log("TargetPractice beginTrial index=" +
                             (stats.completedTrials().size() +
                              stats.skippedTrials() + 1) +
                             " pointer=" + pointer +
                             " target=" + currentTarget);
        currentTrial =
                new TrialTracker(stats.completedTrials().size() + stats.skippedTrials() + 1,
                        currentTarget, pointer, now);
        nextTargetNanos = 0;
    }

    private TargetBox randomTarget(CursorPoint pointer) {
        int targetSize = randomTargetSize();
        int minimumX = practiceBounds.x() + TARGET_MARGIN;
        int maximumX =
                practiceBounds.x() + practiceBounds.width() - targetSize - TARGET_MARGIN;
        int minimumY = practiceBounds.y() + TARGET_MARGIN;
        int maximumY =
                practiceBounds.y() + practiceBounds.height() - targetSize - TARGET_MARGIN;
        if (maximumX < minimumX) {
            minimumX = practiceBounds.x();
            maximumX = Math.max(practiceBounds.x(),
                    practiceBounds.x() + practiceBounds.width() - targetSize);
        }
        if (maximumY < minimumY) {
            minimumY = practiceBounds.y();
            maximumY = Math.max(practiceBounds.y(),
                    practiceBounds.y() + practiceBounds.height() - targetSize);
        }

        TargetBox fallback = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            TargetBox target = new TargetBox(randomInt(minimumX, maximumX),
                    randomInt(minimumY, maximumY), targetSize, targetSize);
            if (fallback == null)
                fallback = target;
            if (pointer == null || !target.contains(pointer.x(), pointer.y()))
                return target;
        }
        return Objects.requireNonNull(fallback);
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
        WinDef.POINT mousePosition = new WinDef.POINT();
        return User32.INSTANCE.GetCursorPos(mousePosition) ?
                new CursorPoint(mousePosition.x, mousePosition.y) :
                null;
    }

    private void completeCurrentTrial(long now, CursorPoint pointer) {
        if (currentTrial == null)
            return;
        TrialResult result = currentTrial.finish(pointer, now);
        stats.recordHit(result);
        lastResult = result;
        currentTrial = null;
        currentTarget = null;
        if (options.maxTrials() > 0 && stats.completedTrials().size() >= options.maxTrials())
            finishSession();
        else
            nextTargetNanos = now + options.nextDelayMillis() * 1_000_000L;
    }

    private void finishSession() {
        sessionComplete = true;
        currentTrial = null;
        currentTarget = null;
        if (options.csvPath() != null)
            writeCsv(options.csvPath());
        printConsoleSummary();
        repaint();
    }

    private void writeCsv(Path csvPath) {
        try {
            Path absolutePath = csvPath.toAbsolutePath();
            Path parent = absolutePath.getParent();
            if (parent != null)
                Files.createDirectories(parent);
            Files.writeString(absolutePath, stats.toCsv(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("Could not save target practice CSV", e);
        }
    }

    private void exit() {
        if (closed)
            return;
        DiagnosticLogger.log("TargetPractice exit begin completed=" +
                             stats.completedTrials().size() +
                             " skipped=" + stats.skippedTrials());
        closed = true;
        if (options.csvPath() != null)
            writeCsv(options.csvPath());
        printConsoleSummary();
        if (window != null) {
            window.hide();
            window.dispose();
            window = null;
        }
        if (embeddedApplication == this)
            embeddedApplication = null;
        DiagnosticLogger.log("TargetPractice exit complete exitProcessOnClose=" +
                             exitProcessOnClose);
        if (exitProcessOnClose) {
            QApplication.shutdown();
            System.exit(0);
        }
    }

    private void repaint() {
        if (window != null)
            window.repaint();
    }

    private void printConsoleSummary() {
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
            QPainter painter = new QPainter(this);
            try {
                painter.setRenderHint(QPainter.RenderHint.Antialiasing, true);
                drawClickCaptureBackground(painter);
                drawTarget(painter);
                drawCompletion(painter);
            } finally {
                painter.end();
                painter.dispose();
            }
        }

        private void drawClickCaptureBackground(QPainter painter) {
            painter.fillRect(0, 0, width(), height(), clickCaptureBackground);
        }

        private void drawTarget(QPainter painter) {
            if (currentTarget == null)
                return;
            int x = currentTarget.x() - practiceBounds.x();
            int y = currentTarget.y() - practiceBounds.y();
            int w = currentTarget.width();
            int h = currentTarget.height();

            painter.setPen(Qt.PenStyle.NoPen);
            QBrush targetBrush = new QBrush(targetFill);
            painter.setBrush(targetBrush);
            painter.drawRoundedRect(x, y, w, h, 18, 18);
            targetBrush.dispose();

            QPen borderPen = new QPen(targetBorder);
            borderPen.setWidth(4);
            painter.setPen(borderPen);
            painter.setBrush(Qt.BrushStyle.NoBrush);
            painter.drawRoundedRect(x, y, w, h, 18, 18);
            borderPen.dispose();

            QPen centerPen = new QPen(targetCenter);
            centerPen.setWidth(2);
            painter.setPen(centerPen);
            int centerX = (int) Math.round(currentTarget.centerX()) - practiceBounds.x();
            int centerY = (int) Math.round(currentTarget.centerY()) - practiceBounds.y();
            painter.drawLine(centerX - w / 4, centerY, centerX + w / 4, centerY);
            painter.drawLine(centerX, centerY - h / 4, centerX, centerY + h / 4);
            centerPen.dispose();

            painter.setPen(Qt.PenStyle.NoPen);
            QBrush centerBrush = new QBrush(targetCenter);
            painter.setBrush(centerBrush);
            painter.drawEllipse(centerX - 4, centerY - 4, 8, 8);
            centerBrush.dispose();

            QFont labelFont = new QFont("Arial", Math.max(18, w / 4));
            painter.setFont(labelFont);
            painter.setPen(targetCenter);
            String label = String.valueOf(stats.completedTrials().size() + 1);
            QFontMetrics metrics = new QFontMetrics(labelFont);
            painter.drawText(centerX - metrics.horizontalAdvance(label) / 2,
                    centerY + metrics.ascent() / 2 - 5, label);
            metrics.dispose();
            labelFont.dispose();

            drawStatsPill(painter, x, y, w, h);
        }

        private String statsLine(SessionSummary summary) {
            if (summary.empty())
                return "hits 0";
            return "hits " + summary.completedTrials() +
                   (options.maxTrials() > 0 ? "/" + options.maxTrials() : "") +
                   "  last " +
                   (lastResult == null ? "—" : formatMillis(lastResult.elapsedMillis())) +
                   "  avg " + formatMillis(summary.averageMillis()) +
                   "  err " +
                   String.format(Locale.ROOT, "%.0fpx",
                           summary.averageCenterErrorPixels());
        }

        private void drawStatsPill(QPainter painter, int targetX, int targetY,
                                   int targetWidth, int targetHeight) {
            drawPill(painter, statsLine(stats.summary()), targetX,
                    targetY + targetHeight + 8, targetWidth);
        }

        private void drawCompletion(QPainter painter) {
            if (!sessionComplete)
                return;
            SessionSummary summary = stats.summary();
            String text = "complete  hits " + summary.completedTrials() +
                          "  avg " + formatMillis(summary.averageMillis()) +
                          "  median " + formatMillis(summary.medianMillis());
            drawPill(painter, text, width() / 2, height() / 2, 0);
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

    private record CursorPoint(int x, int y) {

        private double distance(CursorPoint other) {
            return Math.hypot(x - other.x, y - other.y);
        }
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
                           boolean help) {

        private static Options parse(String[] args) {
            int targetSize = 96;
            int dwellMillis = 120;
            int nextDelayMillis = 300;
            int maxTrials = 0;
            Integer screenIndex = null;
            boolean alwaysOnTop = false;
            Path csvPath = null;
            Long seed = null;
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
                else {
                    throw new IllegalArgumentException("Unknown option: " + arg);
                }
            }
            return new Options(targetSize, dwellMillis, nextDelayMillis, maxTrials,
                    screenIndex, alwaysOnTop, csvPath, seed, help);
        }

        private static Options embedded() {
            return new Options(96, 120, 300, 0, null,
                    false, null, null, false);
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
