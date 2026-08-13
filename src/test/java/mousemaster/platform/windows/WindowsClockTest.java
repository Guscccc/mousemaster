package mousemaster.platform.windows;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowsClockTest {

    @Test
    void hookEventTimeIsLocalToHookThread() throws InterruptedException {
        WindowsClock clock = new WindowsClock();
        Instant mainThreadTime = clock.now();
        AtomicReference<Instant> hookTime = new AtomicReference<>();
        CountDownLatch hookTimeSet = new CountDownLatch(1);
        CountDownLatch mainThreadRead = new CountDownLatch(1);

        Thread hook = new Thread(() -> {
            clock.setLastKeyboardHookEventRelativeTimeMillis(-86_400_000);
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

        assertTrue(Duration.between(mainThreadTime,
                        mainThreadTimeWhileHookIsActive).abs()
                           .compareTo(Duration.ofSeconds(5)) < 0);
        assertTrue(Duration.between(hookTime.get(),
                        mainThreadTimeWhileHookIsActive).abs()
                           .compareTo(Duration.ofSeconds(5)) > 0);
        assertTrue(Duration.between(mainThreadTime, clock.now()).abs()
                           .compareTo(Duration.ofSeconds(5)) < 0);
    }
}
