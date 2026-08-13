package mousemaster;

import mousemaster.platform.ActiveAppFinder;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComboWatcherEventIndexTest {

    private final Instant[] now = {Instant.EPOCH};

    private ComboWatcher watcher(String combo) {
        return watcher(List.of("idle-mode.noop.test=" + combo), new ArrayList<>());
    }

    private ComboWatcher watcher(List<String> configurationLines, List<Command> runCommands) {
        Configuration configuration = ConfigurationParser.parse(configurationLines,
                KeyboardLayout.keyboardLayout("00000409", null));
        ModeMap modeMap = configuration.modeMap();
        ActiveAppFinder activeAppFinder = () -> new App("test.exe");
        CommandRunner commandRunner = new CommandRunner(null, null, null, null) {
            @Override
            public boolean runningAtomicCommand() {
                return false;
            }

            @Override
            public void run(Command command, Key eventKey) {
                runCommands.add(command);
            }
        };
        ComboWatcher watcher = new ComboWatcher(commandRunner, null, activeAppFinder,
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

    @Test
    void replayLastMacroComboAcceptsShiftHeldAcrossBothAtCharacters() {
        ComboWatcher watcher = watcher("+leftshift +2 -2 +2");

        assertTrue(press(watcher, "leftshift").isPartOfComboSequence());
        assertTrue(press(watcher, "2").isPartOfComboSequence());
        assertTrue(release(watcher, "2").isPartOfComboSequence());
        assertTrue(press(watcher, "2").isPartOfCompletedComboSequence());
    }

    @Test
    void macroRegisterKeyDoesNotAlsoRunAnOrdinaryCombo() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(List.of(
                "idle-mode.start-move.left=+a",
                "idle-mode.start-macro-recording=+q -q +a"), runCommands);

        press(watcher, "q");
        release(watcher, "q");
        press(watcher, "a");

        assertTrue(runCommands.contains(new Command.StartMacroRecording()));
        assertFalse(runCommands.contains(new Command.StartMoveLeft()));
    }
}
