package mousemaster.platform.macos;

import mousemaster.Key;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosTimedOutKeyEventTest {

    @Test
    void latePressIsIgnoredAfterFailingOpenToMacos() {
        assertFalse(MacosPlatform.shouldReconcileTimedOutEvent(
                new PressKeyEvent(Instant.EPOCH, Key.capslock), true));
    }

    @Test
    void lateReleaseClearsAnAcceptedInternalPress() {
        assertTrue(MacosPlatform.shouldReconcileTimedOutEvent(
                new ReleaseKeyEvent(Instant.EPOCH, Key.ofName("p")), true));
    }

    @Test
    void lateReleaseWithoutAnInternalPressIsIgnored() {
        assertFalse(MacosPlatform.shouldReconcileTimedOutEvent(
                new ReleaseKeyEvent(Instant.EPOCH, Key.leftshift), false));
    }
}
