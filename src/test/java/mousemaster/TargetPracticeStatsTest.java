package mousemaster;

import mousemaster.TargetPracticeStats.SessionSummary;
import mousemaster.TargetPracticeStats.TargetBox;
import mousemaster.TargetPracticeStats.TrialResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TargetPracticeStatsTest {

    @Test
    void targetBox_containsUsesHalfOpenBounds() {
        TargetBox target = new TargetBox(10, 20, 30, 40);

        assertTrue(target.contains(10, 20));
        assertTrue(target.contains(39, 59));
        assertFalse(target.contains(40, 59));
        assertFalse(target.contains(39, 60));
        assertEquals(25, target.centerX());
        assertEquals(40, target.centerY());
    }

    @Test
    void trialResult_computesAccuracyEfficiencyAndSpeed() {
        TrialResult result =
                new TrialResult(1, new TargetBox(90, 90, 20, 20),
                        500, 0, 0, 100, 100, 200, 12);

        assertEquals(0, result.centerErrorPixels(), 0.001);
        assertEquals(Math.sqrt(20_000), result.directDistancePixels(), 0.001);
        assertEquals(Math.sqrt(20_000) / 200 * 100,
                result.pathEfficiencyPercent(), 0.001);
        assertEquals(400, result.speedPixelsPerSecond(), 0.001);
    }

    @Test
    void trialResult_clampsPathEfficiencyAtOneHundredPercent() {
        TrialResult result =
                new TrialResult(1, new TargetBox(0, 0, 20, 20),
                        100, 0, 0, 100, 0, 50, 2);

        assertEquals(100, result.pathEfficiencyPercent(), 0.001);
    }

    @Test
    void summary_computesTimingAndAverages() {
        List<TrialResult> trials = List.of(
                trial(1, 100, 1, 25),
                trial(2, 200, 2, 50),
                trial(3, 300, 3, 75),
                trial(4, 1000, 4, 250));

        SessionSummary summary = TargetPracticeStats.summarize(trials, 2);

        assertEquals(4, summary.completedTrials());
        assertEquals(2, summary.skippedTrials());
        assertEquals(400, summary.averageMillis(), 0.001);
        assertEquals(250, summary.medianMillis(), 0.001);
        assertEquals(1000, summary.p90Millis(), 0.001);
        assertEquals(100, summary.bestMillis());
        assertEquals(1000, summary.worstMillis());
        assertEquals(2.5, summary.averageCenterErrorPixels(), 0.001);
        assertEquals(250, summary.averageSpeedPixelsPerSecond(), 0.001);
    }

    @Test
    void summary_reportsRecentImprovementAfterSixTrials() {
        List<TrialResult> trials = List.of(
                trial(1, 1000, 0, 100),
                trial(2, 800, 0, 100),
                trial(3, 600, 0, 100),
                trial(4, 500, 0, 100),
                trial(5, 400, 0, 100),
                trial(6, 300, 0, 100));

        SessionSummary summary = TargetPracticeStats.summarize(trials, 0);

        assertEquals(520, summary.recentAverageMillis(), 0.001);
        assertEquals(48, summary.improvementPercent(), 0.001);
    }

    @Test
    void stats_exportsCompletedTrialsToCsv() {
        TargetPracticeStats stats = new TargetPracticeStats();
        stats.recordHit(trial(1, 123, 5, 246));
        stats.recordSkip();

        String csv = stats.toCsv();

        assertTrue(csv.startsWith("trial,elapsedMillis,targetX"));
        assertTrue(csv.contains("1,123,"));
        assertFalse(csv.contains("Skipped"));
    }

    @Test
    void configurationParser_parsesTargetPracticeCommand() {
        KeyboardLayout keyboardLayout =
                new KeyboardLayout("test", "test", "test", "test", null,
                        List.of());

        Configuration configuration = ConfigurationParser.parse(
                List.of("idle-mode.target-practice=+leftalt +capslock"),
                keyboardLayout);

        assertTrue(configuration.modeMap()
                                .get(Mode.IDLE_MODE_NAME)
                                .comboMap()
                                .commandsByCombo()
                                .values()
                                .stream()
                                .flatMap(List::stream)
                                .anyMatch(Command.LaunchTargetPractice.class::isInstance));
    }

    @Test
    void configurationParser_canOpenTargetPracticeAndEnterPracticeMode() {
        KeyboardLayout keyboardLayout =
                new KeyboardLayout("test", "test", "test", "test", null,
                        List.of());

        Configuration configuration = ConfigurationParser.parse(
                List.of(
                        "normal-mode.push-mode-to-history-stack=true",
                        "target-practice-mode=normal-mode",
                        "idle-mode.to.normal-mode=+leftalt +e",
                        "idle-mode.target-practice=+leftalt +capslock",
                        "normal-mode.to.hint1-mode=+f",
                        "hint1-mode=normal-mode"),
                keyboardLayout);

        List<Command> idleCommands =
                configuration.modeMap()
                             .get(Mode.IDLE_MODE_NAME)
                             .comboMap()
                             .commandsByCombo()
                             .values()
                             .stream()
                             .flatMap(List::stream)
                             .toList();
        assertTrue(idleCommands.stream()
                               .anyMatch(Command.LaunchTargetPractice.class::isInstance));

        assertTrue(configuration.modeMap()
                                .get("target-practice-mode")
                                .comboMap()
                                .commandsByCombo()
                                .values()
                                .stream()
                                .flatMap(List::stream)
                                .anyMatch(new Command.SwitchMode("hint1-mode")::equals));
    }

    private static TrialResult trial(int index, long elapsedMillis, int centerError,
                                     double pathLength) {
        TargetBox target = new TargetBox(0, 0, 20, 20);
        return new TrialResult(index, target, elapsedMillis,
                0, 10, 10 + centerError, 10, pathLength, 10);
    }
}
