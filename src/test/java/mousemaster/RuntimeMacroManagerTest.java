package mousemaster;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeMacroManagerTest {

    private static class MutableClock implements Clock {
        private Instant now = Instant.EPOCH;

        @Override
        public Instant now() {
            return now;
        }

        void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }
    }

    @Test
    void recordsPhysicalInputWithTimingAndReplaysIt() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();

        manager.startRecording("a", Key.ofCharacter("a"));
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("a")));
        clock.advanceMillis(100);
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        clock.advanceMillis(250);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        manager.physicalMouseButton(RuntimeMacroManager.MouseButton.LEFT, true);
        manager.physicalMouseButton(RuntimeMacroManager.MouseButton.LEFT, false);
        manager.stopRecording();

        manager.replay("a");
        manager.update(0, replayed::add);
        assertEquals(new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), true),
                replayed.getFirst());
        manager.update(0.249, replayed::add);
        assertEquals(1, replayed.size());
        manager.update(0.001, replayed::add);
        assertEquals(4, replayed.size());
        assertFalse(manager.replaying());
    }

    @Test
    void firstRecordedInputReplaysImmediately() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();

        manager.startRecording("a", null);
        clock.advanceMillis(900);
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        manager.stopRecording();

        manager.replay("a");
        manager.update(0, replayed::add);

        assertEquals(new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), true),
                replayed.getFirst());
    }

    @Test
    void controlRegisterReleaseIsNotRecorded() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();
        Key register = Key.ofCharacter("a");

        manager.startRecording("a", register);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(), register));
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        manager.stopRecording();
        manager.replay("a");
        manager.update(0, replayed::add);

        assertEquals(List.of(
                new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), true),
                new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), false)),
                replayed);
    }

    @Test
    void emptyRecordingPreservesExistingMacro(@TempDir Path tempDir) {
        MutableClock clock = new MutableClock();
        Path storage = tempDir.resolve("mousemaster.macros");
        RuntimeMacroManager manager = new RuntimeMacroManager(clock, storage);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();
        Key register = Key.ofCharacter("q");

        manager.startRecording("q", null);
        manager.physicalMouseWheel(false, -120);
        manager.stopRecording();
        manager.flushPersistence();

        manager.toggleRecording("q", register);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(), register));
        manager.toggleRecording("q", register);
        manager.flushPersistence();

        RuntimeMacroManager reloaded = new RuntimeMacroManager(clock, storage);
        reloaded.replay("q");
        reloaded.update(0, replayed::add);

        assertEquals(List.of(new RuntimeMacroManager.MouseWheelInput(false, -120)),
                replayed);
    }

    @Test
    void emptyRecordingDoesNotCreateMacro() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);

        Key register = Key.ofCharacter("q");
        manager.toggleRecording("q", register);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(), register));
        manager.toggleRecording("q", register);

        assertFalse(manager.recording());
        assertFalse(manager.hasMacro("q"));
    }

    @Test
    void physicalAltEAbortsPlaybackAndReleasesHeldKeys() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();

        manager.startRecording("a", null);
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        clock.advanceMillis(1000);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        manager.stopRecording();
        manager.replay("a");
        manager.update(0, replayed::add);
        assertFalse(manager.beforePhysicalKeyEvent(
                new KeyEvent.PressKeyEvent(clock.now(), Key.leftalt)));
        assertFalse(manager.beforePhysicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("e"))));
        manager.update(0, replayed::add);

        assertFalse(manager.replaying());
        assertEquals(new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), false),
                replayed.getLast());
    }

    @Test
    void physicalEscapeAbortsPlaybackAndReleasesHeldKeys() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();

        manager.startRecording("a", null);
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        clock.advanceMillis(1000);
        manager.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("x")));
        manager.stopRecording();
        manager.replay("a");
        manager.update(0, replayed::add);
        KeyEvent escape = new KeyEvent.PressKeyEvent(clock.now(), Key.esc);

        assertFalse(manager.beforePhysicalKeyEvent(escape));
        manager.physicalKeyEvent(escape);
        manager.update(0, replayed::add);

        assertFalse(manager.replaying());
        assertEquals(new RuntimeMacroManager.KeyInput(Key.ofCharacter("x"), false),
                replayed.getLast());
    }

    @Test
    void hintNavigationReplaysAsDirectMoveWithoutHintDelay(@TempDir Path tempDir) {
        MutableClock clock = new MutableClock();
        Path storage = tempDir.resolve("mousemaster.macros");
        RuntimeMacroManager manager = new RuntimeMacroManager(clock, storage);
        Configuration configuration = ConfigurationParser.parse(List.of(
                        "idle-mode.to.hint-mode=+f",
                        "hint-mode.to.idle-mode=+a",
                        "hint-mode.hint.type=grid",
                        "hint-mode.hint.selection-keys=a b",
                        "hint-mode.hint.select=+a",
                        "hint-mode.hint.mouse-movement=mouse-follows-selected-hint"),
                KeyboardLayout.keyboardLayout("00000409", null));
        Mode idleMode = configuration.modeMap().get(Mode.IDLE_MODE_NAME);
        Mode hintMode = configuration.modeMap().get("hint-mode");
        manager.modeChanged(idleMode);
        manager.startRecording("h", null);
        manager.physicalMouseWheel(false, -120);

        clock.advanceMillis(200);
        KeyEvent fPress = new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("f"));
        manager.beforePhysicalKeyEvent(fPress);
        manager.modeChanged(hintMode);
        manager.physicalKeyEvent(fPress);
        KeyEvent fRelease = new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("f"));
        manager.beforePhysicalKeyEvent(fRelease);
        manager.physicalKeyEvent(fRelease);

        clock.advanceMillis(1000);
        KeyEvent selectionPress = new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("a"));
        manager.beforePhysicalKeyEvent(selectionPress);
        manager.hintSelected(640, 480);
        manager.modeChanged(idleMode);
        manager.physicalKeyEvent(selectionPress);
        KeyEvent selectionRelease = new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("a"));
        manager.beforePhysicalKeyEvent(selectionRelease);
        manager.physicalKeyEvent(selectionRelease);

        clock.advanceMillis(300);
        manager.physicalMouseButton(RuntimeMacroManager.MouseButton.LEFT, true);
        manager.stopRecording();
        manager.flushPersistence();

        RuntimeMacroManager reloaded = new RuntimeMacroManager(clock, storage);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();
        reloaded.replay("h");
        reloaded.update(0, replayed::add);
        assertEquals(List.of(new RuntimeMacroManager.MouseWheelInput(false, -120)),
                replayed);
        reloaded.update(0.199, replayed::add);
        assertEquals(1, replayed.size());
        reloaded.update(0.001, replayed::add);
        assertEquals(new RuntimeMacroManager.MouseMoveInput(640, 480),
                replayed.getLast());
        reloaded.update(0.299, replayed::add);
        assertEquals(2, replayed.size());
        reloaded.update(0.001, replayed::add);
        assertEquals(new RuntimeMacroManager.MouseButtonInput(
                RuntimeMacroManager.MouseButton.LEFT, true), replayed.get(2));
        assertFalse(replayed.stream().anyMatch(
                input -> input instanceof RuntimeMacroManager.KeyInput));
    }

    @Test
    void backspaceUndoRemovesCompletedHintStage() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        Configuration configuration = ConfigurationParser.parse(List.of(
                        "idle-mode.to.hint1-mode=+f",
                        "hint1-mode.to.hint2-mode=+a",
                        "hint1-mode.hint.type=grid",
                        "hint1-mode.hint.selection-keys=a b",
                        "hint1-mode.hint.select=+a",
                        "hint1-mode.hint.mouse-movement=mouse-follows-selected-hint",
                        "hint2-mode.to.hint1-mode=+backspace",
                        "hint2-mode.to.idle-mode=+esc",
                        "hint2-mode.hint=hint1-mode.hint"),
                KeyboardLayout.keyboardLayout("00000409", null));
        Mode idleMode = configuration.modeMap().get(Mode.IDLE_MODE_NAME);
        Mode hint1Mode = configuration.modeMap().get("hint1-mode");
        Mode hint2Mode = configuration.modeMap().get("hint2-mode");
        manager.modeChanged(idleMode);
        manager.startRecording("h", null);
        manager.physicalMouseWheel(false, -120);

        clock.advanceMillis(100);
        manager.modeChanged(hint1Mode);
        manager.hintSelected(320, 240);
        manager.modeChanged(hint2Mode);

        clock.advanceMillis(500);
        KeyEvent backspacePress = new KeyEvent.PressKeyEvent(clock.now(), Key.backspace);
        manager.beforePhysicalKeyEvent(backspacePress);
        manager.modeChanged(hint1Mode);
        manager.physicalKeyEvent(backspacePress);
        KeyEvent backspaceRelease = new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.backspace);
        manager.beforePhysicalKeyEvent(backspaceRelease);
        manager.physicalKeyEvent(backspaceRelease);

        clock.advanceMillis(100);
        KeyEvent escapePress = new KeyEvent.PressKeyEvent(clock.now(), Key.esc);
        manager.beforePhysicalKeyEvent(escapePress);
        manager.modeChanged(idleMode);
        manager.physicalKeyEvent(escapePress);
        KeyEvent escapeRelease = new KeyEvent.ReleaseKeyEvent(clock.now(), Key.esc);
        manager.beforePhysicalKeyEvent(escapeRelease);
        manager.physicalKeyEvent(escapeRelease);
        manager.stopRecording();

        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();
        manager.replay("h");
        manager.update(0, replayed::add);

        assertEquals(List.of(new RuntimeMacroManager.MouseWheelInput(false, -120)),
                replayed);
    }

    @Test
    void macrosPersistAcrossManagerRestarts(@TempDir Path tempDir) {
        MutableClock clock = new MutableClock();
        Path storage = tempDir.resolve("mousemaster.macros");
        RuntimeMacroManager first = new RuntimeMacroManager(clock, storage);
        first.startRecording("b", null);
        first.physicalMouseWheel(false, -120);
        first.stopRecording();
        first.flushPersistence();

        RuntimeMacroManager second = new RuntimeMacroManager(clock, storage);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();
        assertTrue(second.hasMacro("b"));
        second.replay("b");
        second.update(0, replayed::add);

        assertEquals(List.of(new RuntimeMacroManager.MouseWheelInput(false, -120)),
                replayed);
    }

    @Test
    void replayLastUsesMostRecentlyReplayedRegister() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        List<RuntimeMacroManager.Input> replayed = new ArrayList<>();

        manager.startRecording("a", null);
        manager.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("z")));
        manager.stopRecording();
        manager.replay("a");
        manager.update(0, replayed::add);
        manager.replayLast();
        manager.update(0, replayed::add);

        assertEquals(4, replayed.size());
    }

    @Test
    void physicalCtrlCIsEatenWhileItAbortsPlayback() {
        MutableClock clock = new MutableClock();
        RuntimeMacroManager manager = new RuntimeMacroManager(clock);
        manager.startRecording("a", null);
        manager.physicalMouseButton(RuntimeMacroManager.MouseButton.LEFT, true);
        manager.stopRecording();
        manager.replay("a");

        assertFalse(manager.beforePhysicalKeyEvent(
                new KeyEvent.PressKeyEvent(clock.now(), Key.leftctrl)));
        assertTrue(manager.beforePhysicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(),
                Key.ofCharacter("c"))));
        assertTrue(manager.beforePhysicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(),
                Key.ofCharacter("c"))));
        assertFalse(manager.replaying());
    }
}
