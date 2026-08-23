package mousemaster.platform.macos;

import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Joins the physical Caps Lock down/up values from IOHID with the single Quartz
 * flags-changed event which can actually be filtered.
 */
final class MacosCapsLockProcessor {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosCapsLockProcessor.class);
    private static final long physicalPressWaitNanos = TimeUnit.MILLISECONDS.toNanos(10);
    private static final long decisionWaitMillis = 175;

    interface LockState {
        Boolean read();
        void set(boolean enabled);
    }

    private static final LockState noLockState = new LockState() {
        @Override
        public Boolean read() {
            return null;
        }

        @Override
        public void set(boolean enabled) {
        }
    };

    private static final class Press {
        private final CompletableFuture<Boolean> eaten = new CompletableFuture<>();
        private Boolean originalLockState;
        private boolean physicalSeen;
        private boolean quartzSeen;
        private boolean released;
        private boolean bypassed;
    }

    private final Function<KeyEvent, Boolean> eventProcessor;
    private final Supplier<Instant> clock;
    private final LockState lockState;
    private final BooleanSupplier externalInputCaptured;
    private final Object lock = new Object();
    private Press currentPress;

    MacosCapsLockProcessor(Function<KeyEvent, Boolean> eventProcessor,
                           Supplier<Instant> clock) {
        this(eventProcessor, clock, noLockState, () -> false);
    }

    MacosCapsLockProcessor(Function<KeyEvent, Boolean> eventProcessor,
                           Supplier<Instant> clock, LockState lockState) {
        this(eventProcessor, clock, lockState, () -> false);
    }

    MacosCapsLockProcessor(Function<KeyEvent, Boolean> eventProcessor,
                           Supplier<Instant> clock, LockState lockState,
                           BooleanSupplier externalInputCaptured) {
        this.eventProcessor = eventProcessor;
        this.clock = clock;
        this.lockState = lockState;
        this.externalInputCaptured = externalInputCaptured;
    }

    /** Called with the true momentary state reported by the physical HID device. */
    void physicalEvent(boolean press) {
        if (press)
            physicalPress();
        else
            physicalRelease();
    }

    private void physicalPress() {
        Press press;
        synchronized (lock) {
            if (currentPress != null && !currentPress.released) {
                // Quartz can occasionally reach its run loop before IOHID. In that case it
                // already created and processed this press while waiting for us.
                currentPress.physicalSeen = true;
                if (!currentPress.bypassed && currentPress.originalLockState == null)
                    currentPress.originalLockState = lockState.read();
                lock.notifyAll();
                return;
            }
            press = new Press();
            press.bypassed = externalInputCaptured.getAsBoolean();
            if (!press.bypassed)
                press.originalLockState = lockState.read();
            press.physicalSeen = true;
            currentPress = press;
            lock.notifyAll();
        }
        if (press.bypassed)
            press.eaten.complete(false);
        else
            processPress(press);
    }

    private void physicalRelease() {
        Press press;
        synchronized (lock) {
            press = currentPress;
            if (press == null || press.released)
                return;
            press.released = true;
            lock.notifyAll();
        }
        boolean eaten = awaitDecision(press);
        if (eaten)
            restoreLockState(press);
        if (!press.bypassed)
            process(new ReleaseKeyEvent(clock.get(), Key.capslock));
        synchronized (lock) {
            if (currentPress == press && press.quartzSeen)
                currentPress = null;
        }
    }

    /**
     * Returns whether the original Quartz event must be discarded. A physical press normally
     * arrives first; the short wait covers inverted run-loop scheduling without faking a tap.
     */
    boolean quartzEvent() {
        Press press;
        boolean processPress = false;
        long deadline = System.nanoTime() + physicalPressWaitNanos;
        synchronized (lock) {
            while (currentPress == null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0)
                    break;
                try {
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            press = currentPress;
            if (press == null) {
                // Keep the keyboard usable if IOHID is merely late. Its subsequent press
                // attaches to this object and its release still supplies the missing key-up.
                press = new Press();
                press.bypassed = externalInputCaptured.getAsBoolean();
                if (press.bypassed)
                    press.eaten.complete(false);
                currentPress = press;
                processPress = !press.bypassed;
            }
            press.quartzSeen = true;
        }
        if (processPress)
            processPress(press);
        boolean eaten = awaitDecision(press);
        if (eaten)
            restoreLockState(press);
        synchronized (lock) {
            if (currentPress == press && press.released)
                currentPress = null;
        }
        return eaten;
    }

    private void restoreLockState(Press press) {
        if (press.originalLockState != null)
            lockState.set(press.originalLockState);
    }

    private void processPress(Press press) {
        try {
            press.eaten.complete(
                    eventProcessor.apply(new PressKeyEvent(clock.get(), Key.capslock)));
        }
        catch (Throwable e) {
            press.eaten.complete(false);
            logger.error("Unable to process a physical Caps Lock press", e);
        }
    }

    private boolean awaitDecision(Press press) {
        try {
            return press.eaten.get(decisionWaitMillis, TimeUnit.MILLISECONDS);
        }
        catch (Exception e) {
            logger.warn("Timed out deciding whether to consume Caps Lock; passing it through");
            return false;
        }
    }

    private void process(KeyEvent event) {
        try {
            eventProcessor.apply(event);
        }
        catch (Throwable e) {
            logger.error("Unable to process a physical Caps Lock release", e);
        }
    }
}
