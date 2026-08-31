package mousemaster;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeDiagnosticsTest {

    @Test
    void growthPerMinuteNormalizesTheSamplingInterval() {
        assertEquals(120,
                RuntimeDiagnostics.growthPerMinute(160, 100,
                        Duration.ofSeconds(30).toNanos()));
    }

    @Test
    void growthPerMinuteDoesNotReportFallingMemory() {
        assertEquals(0,
                RuntimeDiagnostics.growthPerMinute(100, 160,
                        Duration.ofSeconds(30).toNanos()));
    }
}
