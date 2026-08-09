package mousemaster;

import mousemaster.platform.ActiveAppFinder;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComboWatcherEventIndexTest {

    private final Instant[] now = {Instant.EPOCH};

    private ComboWatcher watcher(String combo) {
        Configuration configuration = ConfigurationParser.parse(
                List.of("idle-mode.noop.test=" + combo),
                KeyboardLayout.keyboardLayout("00000409", null));
        ModeMap modeMap = configuration.modeMap();
        ActiveAppFinder activeAppFinder = () -> new App("test.exe");
        ComboWatcher watcher = new ComboWatcher(null, null, activeAppFinder,
                () -> now[0], Set.of(), Set.of(), false, modeMap,
                configuration.initiallySetVariables(), configuration.virtualKeys(),
                configuration.initiallyPressedVirtualKeys());
        watcher.setModeListeners(List.of(new ModeListener() {
            @Override
            public void modeChanged(Mode ignored) {
            }

            @Override
            public void modeTimedOut() {
            }
        }));
        watcher.modeChanged(modeMap.get(Mode.IDLE_MODE_NAME));
        return watcher;
    }

    private PressKeyEventProcessingSet press(ComboWatcher watcher, String key) {
        now[0] = now[0].plusMillis(1);
        return watcher.keyEvent(new KeyEvent.PressKeyEvent(now[0], Key.ofName(key)));
    }

    private PressKeyEventProcessingSet release(ComboWatcher watcher, String key) {
        now[0] = now[0].plusMillis(1);
        return watcher.keyEvent(new KeyEvent.ReleaseKeyEvent(now[0], Key.ofName(key)));
    }

    @Test
    void regularAndReleaseMovesAreIndexed() {
        ComboWatcher pressWatcher = watcher("+a +b");
        assertFalse(press(pressWatcher, "c").isPartOfComboSequence());
        assertTrue(press(pressWatcher, "a").isPartOfComboSequence());

        ComboWatcher releaseWatcher = watcher("-a +b");
        assertTrue(release(releaseWatcher, "a").isPartOfComboSequence());
    }

    @Test
    void negatedMoveAcceptsKeysOutsideItsNamedSet() {
        ComboWatcher watcher = watcher("#!a +b");
        assertTrue(press(watcher, "c").isPartOfComboSequence());
    }

    @Test
    void absorbingKeyMoveSetRetainsInterleavedEvents() {
        ComboWatcher watcher = watcher("{+a +b #{x}-0-1000} +c");
        assertTrue(press(watcher, "a").isPartOfComboSequence());
        press(watcher, "x");
        assertTrue(press(watcher, "b").isPartOfComboSequence());
    }

    @Test
    void leadingWaitStillHandlesItsIgnoredKey() {
        ComboWatcher watcher = watcher("#{x}-0-1000 +a +b");
        assertTrue(press(watcher, "x").isIgnoredByLeadingWait());
        assertTrue(press(watcher, "a").isPartOfComboSequence());
    }
}
