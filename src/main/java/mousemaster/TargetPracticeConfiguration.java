package mousemaster;

public record TargetPracticeConfiguration(int benchmarkTrials) {

    public static final int DEFAULT_BENCHMARK_TRIALS = 40;
    public static final int MAX_BENCHMARK_TRIALS = 10_000;
    public static final TargetPracticeConfiguration DEFAULT =
            new TargetPracticeConfiguration(DEFAULT_BENCHMARK_TRIALS);

    public TargetPracticeConfiguration {
        if (benchmarkTrials < 1 || benchmarkTrials > MAX_BENCHMARK_TRIALS)
            throw new IllegalArgumentException(
                    "benchmarkTrials must be between 1 and " +
                    MAX_BENCHMARK_TRIALS);
    }
}
