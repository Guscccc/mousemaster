package mousemaster;

import mousemaster.platform.KeyboardController;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CapsLockSlowComboTest {

    @Test
    void capsLockTapIsEatenThenRegurgitated() {
        KeyboardManager keyboard = keyboardManager();

        KeyboardManager.EatAndRegurgitates press = keyboard.keyEvent(press("capslock"));
        assertTrue(keyboard.isPressed(Key.capslock));
        KeyboardManager.EatAndRegurgitates release = keyboard.keyEvent(release("capslock"));

        assertTrue(press.mustBeEaten());
        // The physical monitor supplies this release internally; there is no Quartz
        // release event to filter, and the replay carries both halves of the tap.
        assertFalse(release.mustBeEaten());
        assertEquals(List.of(new KeyboardManager.Regurgitate(Key.capslock, true)),
                release.regurgitates());
        assertFalse(keyboard.isPressed(Key.capslock));
    }

    @Test
    void capsLockUsedWithAnotherKeyIsNotRegurgitated() {
        KeyboardManager keyboard = keyboardManager();

        assertTrue(keyboard.keyEvent(press("capslock")).mustBeEaten());
        KeyboardManager.EatAndRegurgitates otherPress = keyboard.keyEvent(press("w"));
        keyboard.keyEvent(release("w"));
        KeyboardManager.EatAndRegurgitates capsRelease =
                keyboard.keyEvent(release("capslock"));

        assertFalse(otherPress.mustBeEaten());
        assertTrue(capsRelease.mustBeEaten());
        assertTrue(capsRelease.regurgitates().isEmpty());
    }

    private static KeyboardManager keyboardManager() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                "idle-mode.to.normal-mode=#f1",
                "normal-mode.noop.capslockslow=+capslock #!capslock"),
                KeyboardLayout.keyboardLayout("00000409", null));
        ModeMap modeMap = configuration.modeMap();
        CommandRunner commandRunner = new CommandRunner(null, null, null, null) {
            @Override
            public boolean runningAtomicCommand() {
                return false;
            }

            @Override
            public void run(Command command, Key eventKey) {
            }
        };
        ComboWatcher watcher = new ComboWatcher(commandRunner, null,
                () -> new App("test"), () -> Instant.EPOCH, Set.of(), Set.of(), false,
                modeMap, configuration.initiallySetVariables(), configuration.virtualKeys(),
                configuration.initiallyPressedVirtualKeys());
        watcher.setModeListeners(List.of(new ModeListener() {
            @Override
            public void modeChanged(Mode newMode) {
            }

            @Override
            public void modeTimedOut() {
            }
        }));
        watcher.modeChanged(modeMap.get("normal-mode"));
        KeyboardController controller = new NoopKeyboardController();
        KeyboardManager keyboard = new KeyboardManager(watcher, null,
                new KeyRegurgitator(controller));
        keyboard.setMacroPlayer(new MacroPlayer(() -> Instant.EPOCH, watcher, keyboard,
                controller));
        return keyboard;
    }

    private static KeyEvent press(String key) {
        return new KeyEvent.PressKeyEvent(Instant.EPOCH, Key.ofName(key));
    }

    private static KeyEvent release(String key) {
        return new KeyEvent.ReleaseKeyEvent(Instant.EPOCH, Key.ofName(key));
    }

    private static final class NoopKeyboardController implements KeyboardController {
        @Override public void update(double delta) {}
        @Override public void reset() {}
        @Override public void sendInputMoves(List<ResolvedMacroMove> moves,
                                             boolean startRepeat) {}
        @Override public void keyPressedNotEaten(Key key) {}
        @Override public void keyReleasedNotEaten(Key key) {}
        @Override public void recordEarlyReleaseForQueuedPress(Key key) {}
        @Override public void clearEarlyReleaseForQueuedPress(Key key) {}
    }
}
