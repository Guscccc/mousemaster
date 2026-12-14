package mousemaster.platform.windows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WindowsClockTest {

    @ParameterizedTest
    @ValueSource(longs = {
            1000,
            (1L << 31) - 5,  // delivery crosses the signed int boundary
            49L * 86_400_000,
            (1L << 32) - 5,  // delivery crosses the DWORD wrap
            (2L << 32) + 10
    })
    void hookTimestampAndUpdateTicksShareTheSameTimeline(long eventTick) {
        AtomicLong uptime = new AtomicLong(eventTick);
        WindowsClock clock = new WindowsClock(uptime::get);
        Instant pressed = clock.now();

        uptime.addAndGet(10);
        clock.setLastKeyboardHookEventRelativeTimeMillis((int) eventTick);
        assertEquals(pressed, clock.now());
        uptime.addAndGet(10);
        assertEquals(pressed, clock.now());
        clock.keyboardHookEventHandled();
        assertEquals(pressed.plusMillis(20), clock.now());
    }

    @Test
    void hookEventTimeIsLocalToHookThread() throws InterruptedException {
        WindowsClock clock = new WindowsClock(() -> 100_000L);
        Instant mainThreadTime = clock.now();
        AtomicReference<Instant> hookTime = new AtomicReference<>();
        CountDownLatch hookTimeSet = new CountDownLatch(1);
        CountDownLatch mainThreadRead = new CountDownLatch(1);

        Thread hook = new Thread(() -> {
            clock.setLastKeyboardHookEventRelativeTimeMillis(0);
            hookTime.set(clock.now());
            hookTimeSet.countDown();
            try {
                mainThreadRead.await();
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            clock.keyboardHookEventHandled();
        });
        hook.start();
        hookTimeSet.await();
        Instant mainThreadTimeWhileHookIsActive = clock.now();
        mainThreadRead.countDown();
        hook.join();

        assertEquals(mainThreadTime, mainThreadTimeWhileHookIsActive);
        assertEquals(mainThreadTime.minusMillis(100_000), hookTime.get());
        assertEquals(mainThreadTime, clock.now());
    }
}
