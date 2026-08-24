package mousemaster;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class TargetPracticeStats {

    private static final String CSV_HEADER =
            "trial,elapsedMillis,targetX,targetY,targetWidth,targetHeight," +
            "startX,startY,acquiredX,acquiredY,pathLengthPixels," +
            "directDistancePixels,centerErrorPixels,pathEfficiencyPercent," +
            "speedPixelsPerSecond,sampleCount";

    private final List<TrialResult> completedTrials = new ArrayList<>();
    private int skippedTrials;

    public void recordHit(TrialResult trial) {
        completedTrials.add(Objects.requireNonNull(trial));
    }

    public void recordSkip() {
        skippedTrials++;
    }

    public void reset() {
        completedTrials.clear();
        skippedTrials = 0;
    }

    public List<TrialResult> completedTrials() {
        return List.copyOf(completedTrials);
    }

    public int skippedTrials() {
        return skippedTrials;
    }

    public SessionSummary summary() {
        return summarize(completedTrials, skippedTrials);
    }

    public String toCsv() {
        StringBuilder csv = new StringBuilder();
        csv.append(CSV_HEADER).append('\n');
        appendCsvRows(csv, null);
        return csv.toString();
    }

    public static String benchmarkCsv(TargetPracticeStats mouse,
                                      TargetPracticeStats mousemaster) {
        Objects.requireNonNull(mouse);
        Objects.requireNonNull(mousemaster);
        StringBuilder csv = new StringBuilder("method,").append(CSV_HEADER).append('\n');
        mouse.appendCsvRows(csv, "mouse");
        mousemaster.appendCsvRows(csv, "mousemaster");
        return csv.toString();
    }

    private void appendCsvRows(StringBuilder csv, String method) {
        for (TrialResult trial : completedTrials) {
            if (method != null)
                csv.append(method).append(',');
            csv.append(String.format(Locale.ROOT,
                    "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%d%n",
                    trial.index(), trial.elapsedMillis(),
                    trial.target().x(), trial.target().y(),
                    trial.target().width(), trial.target().height(),
                    trial.startX(), trial.startY(),
                    trial.acquiredX(), trial.acquiredY(),
                    trial.pathLengthPixels(), trial.directDistancePixels(),
                    trial.centerErrorPixels(), trial.pathEfficiencyPercent(),
                    trial.speedPixelsPerSecond(), trial.sampleCount()));
        }
    }

    static SessionSummary summarize(List<TrialResult> trials, int skippedTrials) {
        if (trials.isEmpty()) {
            return new SessionSummary(0, skippedTrials, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0);
        }
        List<TrialResult> sortedByElapsed =
                trials.stream()
                      .sorted(Comparator.comparingLong(TrialResult::elapsedMillis))
                      .toList();
        double averageMillis =
                trials.stream().mapToLong(TrialResult::elapsedMillis).average().orElse(0);
        double medianMillis = median(sortedByElapsed);
        double p90Millis = percentileNearestRank(sortedByElapsed, 0.90);
        long bestMillis = sortedByElapsed.getFirst().elapsedMillis();
        long worstMillis = sortedByElapsed.getLast().elapsedMillis();
        double varianceMillis =
                trials.stream()
                      .mapToDouble(trial -> Math.pow(trial.elapsedMillis() - averageMillis, 2))
                      .average().orElse(0);
        double averageCenterError =
                trials.stream().mapToDouble(TrialResult::centerErrorPixels).average().orElse(0);
        double averagePathEfficiency =
                trials.stream().mapToDouble(TrialResult::pathEfficiencyPercent).average().orElse(0);
        double averageSpeed =
                trials.stream().mapToDouble(TrialResult::speedPixelsPerSecond).average().orElse(0);
        double recentAverageMillis = recentAverageMillis(trials);
        double improvementPercent = improvementPercent(trials, recentAverageMillis);
        return new SessionSummary(trials.size(), skippedTrials, averageMillis,
                medianMillis, p90Millis, bestMillis, worstMillis,
                Math.sqrt(varianceMillis), averageCenterError, averagePathEfficiency,
                averageSpeed, recentAverageMillis, improvementPercent);
    }

    private static double median(List<TrialResult> sortedByElapsed) {
        int size = sortedByElapsed.size();
        int middle = size / 2;
        if (size % 2 == 1)
            return sortedByElapsed.get(middle).elapsedMillis();
        return (sortedByElapsed.get(middle - 1).elapsedMillis() +
                sortedByElapsed.get(middle).elapsedMillis()) / 2.0;
    }

    private static double percentileNearestRank(List<TrialResult> sortedByElapsed,
                                                double percentile) {
        int nearestRank = (int) Math.ceil(percentile * sortedByElapsed.size());
        int index = Math.max(0, Math.min(sortedByElapsed.size() - 1, nearestRank - 1));
        return sortedByElapsed.get(index).elapsedMillis();
    }

    private static double recentAverageMillis(List<TrialResult> trials) {
        int window = Math.min(5, trials.size());
        return trials.subList(trials.size() - window, trials.size())
                     .stream()
                     .mapToLong(TrialResult::elapsedMillis)
                     .average().orElse(0);
    }

    private static double improvementPercent(List<TrialResult> trials,
                                             double recentAverageMillis) {
        if (trials.size() < 6)
            return 0;
        int baselineWindow = Math.min(5, trials.size() - 5);
        double baselineAverage =
                trials.subList(0, baselineWindow)
                      .stream()
                      .mapToLong(TrialResult::elapsedMillis)
                      .average().orElse(0);
        if (baselineAverage == 0)
            return 0;
        return (baselineAverage - recentAverageMillis) / baselineAverage * 100.0;
    }

    public record TargetBox(int x, int y, int width, int height) {

        public TargetBox {
            if (width <= 0 || height <= 0)
                throw new IllegalArgumentException("Target width and height must be positive");
        }

        public boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }

        public double centerX() {
            return x + width / 2.0;
        }

        public double centerY() {
            return y + height / 2.0;
        }

        public double centerDistanceTo(double px, double py) {
            return Math.hypot(px - centerX(), py - centerY());
        }
    }

    public record TrialResult(int index,
                              TargetBox target,
                              long elapsedMillis,
                              int startX,
                              int startY,
                              int acquiredX,
                              int acquiredY,
                              double pathLengthPixels,
                              int sampleCount) {

        public TrialResult {
            Objects.requireNonNull(target);
            if (index <= 0)
                throw new IllegalArgumentException("Trial index must be positive");
            if (elapsedMillis < 0)
                throw new IllegalArgumentException("Elapsed time cannot be negative");
            if (pathLengthPixels < 0)
                throw new IllegalArgumentException("Path length cannot be negative");
            if (sampleCount < 0)
                throw new IllegalArgumentException("Sample count cannot be negative");
        }

        public double directDistancePixels() {
            return Math.hypot(acquiredX - startX, acquiredY - startY);
        }

        public double centerErrorPixels() {
            return target.centerDistanceTo(acquiredX, acquiredY);
        }

        public double pathEfficiencyPercent() {
            double directDistance = directDistancePixels();
            if (pathLengthPixels == 0)
                return directDistance == 0 ? 100 : 0;
            return Math.min(100, directDistance / pathLengthPixels * 100.0);
        }

        public double speedPixelsPerSecond() {
            if (elapsedMillis == 0)
                return 0;
            return pathLengthPixels * 1000.0 / elapsedMillis;
        }
    }

    public record SessionSummary(int completedTrials,
                                 int skippedTrials,
                                 double averageMillis,
                                 double medianMillis,
                                 double p90Millis,
                                 long bestMillis,
                                 long worstMillis,
                                 double standardDeviationMillis,
                                 double averageCenterErrorPixels,
                                 double averagePathEfficiencyPercent,
                                 double averageSpeedPixelsPerSecond,
                                 double recentAverageMillis,
                                 double improvementPercent) {

        public boolean empty() {
            return completedTrials == 0;
        }
    }
}
