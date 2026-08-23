package mousemaster.platform.macos;

import mousemaster.KeyEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosCapsLockProcessorTest {

    @Test
    void physicalDownAndUpBecomeOneInternalPressAndRelease() {
        List<KeyEvent> events = new ArrayList<>();
        MacosCapsLockProcessor processor = processor(events, true);

        processor.physicalEvent(true);
        assertTrue(processor.quartzEvent());
        assertPressOnly(events);

        processor.physicalEvent(false);
        assertPressAndRelease(events);
    }

    @Test
    void quickPhysicalTapCanFinishBeforeQuartzIsScheduled() {
        List<KeyEvent> events = new ArrayList<>();
        MacosCapsLockProcessor processor = processor(events, false);

        processor.physicalEvent(true);
        processor.physicalEvent(false);

        assertFalse(processor.quartzEvent());
        assertPressAndRelease(events);
    }

    @Test
    void quartzCanArriveBeforeThePhysicalMonitor() {
        List<KeyEvent> events = new ArrayList<>();
        MacosCapsLockProcessor processor = processor(events, true);

        assertTrue(processor.quartzEvent());
        processor.physicalEvent(true);
        processor.physicalEvent(false);

        assertPressAndRelease(events);
    }

    @Test
    void duplicatePhysicalValuesAreIgnored() {
        List<KeyEvent> events = new ArrayList<>();
        MacosCapsLockProcessor processor = processor(events, true);

        processor.physicalEvent(true);
        processor.physicalEvent(true);
        assertTrue(processor.quartzEvent());
        processor.physicalEvent(false);
        processor.physicalEvent(false);

        assertPressAndRelease(events);
    }

    @Test
    void eatenPressRestoresTheLockStateCapturedBeforeQuartzChangesIt() {
        List<KeyEvent> events = new ArrayList<>();
        AtomicBoolean lockEnabled = new AtomicBoolean(false);
        MacosCapsLockProcessor.LockState lockState = new MacosCapsLockProcessor.LockState() {
            @Override
            public Boolean read() {
                return lockEnabled.get();
            }

            @Override
            public void set(boolean enabled) {
                lockEnabled.set(enabled);
            }
        };
        MacosCapsLockProcessor processor = new MacosCapsLockProcessor(event -> {
            events.add(event);
            return true;
        }, () -> Instant.EPOCH, lockState);

        processor.physicalEvent(true);
        lockEnabled.set(true);
        assertTrue(processor.quartzEvent());
        assertFalse(lockEnabled.get());

        lockEnabled.set(true);
        processor.physicalEvent(false);
        assertFalse(lockEnabled.get());
        assertPressAndRelease(events);
    }

    @Test
    void capturedInputPassesCapsLockWithoutEnteringMousemaster() {
        List<KeyEvent> events = new ArrayList<>();
        MacosCapsLockProcessor.LockState lockState = new MacosCapsLockProcessor.LockState() {
            @Override public Boolean read() { return false; }
            @Override public void set(boolean enabled) {}
        };
        MacosCapsLockProcessor processor = new MacosCapsLockProcessor(event -> {
            events.add(event);
            return true;
        }, () -> Instant.EPOCH, lockState, () -> true);

        processor.physicalEvent(true);
        assertFalse(processor.quartzEvent());
        processor.physicalEvent(false);

        assertTrue(events.isEmpty());
    }

    private static MacosCapsLockProcessor processor(List<KeyEvent> events, boolean eaten) {
        return new MacosCapsLockProcessor(event -> {
            events.add(event);
            return eaten;
        }, () -> Instant.EPOCH);
    }

    private static void assertPressOnly(List<KeyEvent> events) {
        assertTrue(events.size() == 1 && events.getFirst().isPress());
    }

    private static void assertPressAndRelease(List<KeyEvent> events) {
        assertTrue(events.size() == 2 && events.getFirst().isPress() &&
                   events.getLast().isRelease());
    }
}
