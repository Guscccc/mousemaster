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
