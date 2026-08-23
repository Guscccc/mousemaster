package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MacosClickCounterTest {

    private static final long interval = TimeUnit.MILLISECONDS.toNanos(500);

    @Test
    void countsNearbyClicksWithinTheDoubleClickInterval() {
        MacosClickCounter counter = new MacosClickCounter();

        assertEquals(1, counter.press(0, 100, 100, millis(0), interval, 5));
        assertEquals(1, counter.release(0));
        assertEquals(2, counter.press(0, 103, 104, millis(400), interval, 5));
        assertEquals(2, counter.pressedCount(0));
        assertEquals(2, counter.release(0));
        assertEquals(3, counter.press(0, 100, 100, millis(800), interval, 5));
    }

    @Test
    void resetsAfterTooMuchTimeMovementOrAButtonChange() {
        MacosClickCounter counter = new MacosClickCounter();

        assertEquals(1, counter.press(0, 100, 100, millis(0), interval, 5));
        assertEquals(1, counter.press(0, 100, 100, millis(501), interval, 5));
        assertEquals(1, counter.press(0, 106, 100, millis(700), interval, 5));
        assertEquals(1, counter.press(1, 106, 100, millis(800), interval, 5));
        assertEquals(1, counter.press(0, 106, 100, millis(900), interval, 5));
    }

    private static long millis(long millis) {
        return TimeUnit.MILLISECONDS.toNanos(millis);
    }
}
