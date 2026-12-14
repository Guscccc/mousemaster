package mousemaster;

import mousemaster.platform.ActiveAppFinder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        return watcher(configuration, runCommands);
    }

    private ComboWatcher watcher(Configuration configuration,
                                 List<Command> runCommands) {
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

    private ComboWatcher modeSwitchingWatcher(List<String> configurationLines,
                                              List<Command> runCommands) {
        Configuration configuration = ConfigurationParser.parse(configurationLines,
                KeyboardLayout.keyboardLayout("00000409", null));
        ModeMap modeMap = configuration.modeMap();
        AtomicReference<ComboWatcher> watcherReference = new AtomicReference<>();
        CommandRunner commandRunner = new CommandRunner(null, null, null, null) {
            @Override
            public boolean runningAtomicCommand() {
                return false;
            }

            @Override
            public void run(Command command, Key eventKey) {
                runCommands.add(command);
                if (command instanceof Command.SwitchMode switchMode)
                    watcherReference.get().modeChanged(modeMap.get(switchMode.modeName()));
            }
        };
        ComboWatcher watcher = new ComboWatcher(commandRunner, null,
                () -> new App("test.exe"), () -> now[0], Set.of(), Set.of(), false,
                modeMap, configuration.initiallySetVariables(), configuration.virtualKeys(),
                configuration.initiallyPressedVirtualKeys());
        watcherReference.set(watcher);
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
    void hintAdjustmentEnterIsNotReplayedAcrossModeBoundary() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = modeSwitchingWatcher(List.of(
                "idle-mode.start-hint-adjustment=+enter",
                "idle-mode.to.adjust-mode=+enter",
                "adjust-mode.lock-hint-adjustment=+enter",
                "adjust-mode.to.idle-mode=+enter"
        ), runCommands);

        press(watcher, "enter");

        assertEquals(1, runCommands.stream()
                .filter(Command.StartHintAdjustment.class::isInstance).count());
        assertEquals(0, runCommands.stream()
                .filter(Command.LockHintAdjustment.class::isInstance).count());

        release(watcher, "enter");
        press(watcher, "enter");

        assertEquals(1, runCommands.stream()
                .filter(Command.StartHintAdjustment.class::isInstance).count());
        assertEquals(1, runCommands.stream()
                .filter(Command.LockHintAdjustment.class::isInstance).count());
    }

    @Test
    void bareWaitFiresWithoutAnotherKeyEvent() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(
                List.of("idle-mode.noop.test=#{*}-2000"), runCommands);

        watcher.update(0);
        now[0] = now[0].plusMillis(1999);
        watcher.update(1.999);
        assertTrue(runCommands.isEmpty());

        now[0] = now[0].plusMillis(2);
        watcher.update(0.002);
        assertEquals(1, runCommands.size());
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

    @Test
    void replayRegisterSelectionBreaksStaleRecordingPrefix() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(List.of(
                "key-alias.macroregister.us-qwerty=q w",
                "idle-mode.start-macro-recording=+q -q +macroregister",
                "idle-mode.replay-macro=+r -r +macroregister"), runCommands);

        press(watcher, "r");
        release(watcher, "r");
        PressKeyEventProcessingSet replaySelection = press(watcher, "q");

        assertTrue(runCommands.contains(new Command.ReplayMacroFromKey()));
        assertTrue(replaySelection.isComboPreparationBreaker());

        // KeyboardManager resets the watcher for a breaker and does not feed it
        // the selector release. The first replayed register-like key must then
        // start from a clean combo preparation.
        watcher.reset(Key.ofCharacter("q"));
        press(watcher, "w");

        assertFalse(runCommands.contains(new Command.StartMacroRecording()));
    }

    @Test
    void stoppingMacroRecordingDoesNotStartAnotherRegisterSelection() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                        "key-alias.macroregister.us-qwerty=q w",
                        "idle-mode.start-macro-recording=" +
                                "^{ismacrorecording} +q -q +macroregister",
                        "idle-mode.stop-macro-recording=_{ismacrorecording} +q"),
                KeyboardLayout.keyboardLayout("00000409", null));
        ModeMap modeMap = configuration.modeMap();
        List<Command> runCommands = new ArrayList<>();
        AtomicReference<ComboWatcher> watcherReference = new AtomicReference<>();
        CommandRunner commandRunner = new CommandRunner(null, null, null, null) {
            @Override
            public boolean runningAtomicCommand() {
                return false;
            }

            @Override
            public void run(Command command, Key eventKey) {
                runCommands.add(command);
                if (command instanceof Command.StartMacroRecording)
                    watcherReference.get().setMacroRecording(true);
                else if (command instanceof Command.StopMacroRecording)
                    watcherReference.get().setMacroRecording(false);
            }
        };
        ComboWatcher watcher = new ComboWatcher(commandRunner, null,
                () -> new App("test.exe"), () -> now[0], Set.of(), Set.of(), false,
                modeMap, configuration.initiallySetVariables(),
                configuration.virtualKeys(), configuration.initiallyPressedVirtualKeys());
        watcherReference.set(watcher);
        watcher.setModeListeners(List.of(new ModeListener() {
            @Override
            public void modeChanged(Mode ignored) {
            }

            @Override
            public void modeTimedOut() {
            }
        }));
        watcher.modeChanged(modeMap.get(Mode.IDLE_MODE_NAME));

        press(watcher, "q");
        release(watcher, "q");
        press(watcher, "q");
        release(watcher, "q");
        press(watcher, "q");
        release(watcher, "q");
        press(watcher, "w");

        assertEquals(1, runCommands.stream()
                .filter(Command.StartMacroRecording.class::isInstance).count());
        assertEquals(1, runCommands.stream()
                .filter(Command.StopMacroRecording.class::isInstance).count());
    }

    @Test
    void shiftedTargetPracticeChordLaunchesOnlyBenchmark() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(List.of(
                "idle-mode.target-practice=_{leftalt} +capslock",
                "idle-mode.target-benchmark={#leftalt #leftshift} +capslock | " +
                        "_{leftalt leftshift} +capslock"), runCommands);

        press(watcher, "leftalt");
        press(watcher, "leftshift");
        press(watcher, "capslock");

        List<Command.LaunchTargetPractice> launches =
                runCommands.stream()
                           .filter(Command.LaunchTargetPractice.class::isInstance)
                           .map(Command.LaunchTargetPractice.class::cast)
                           .toList();
        assertEquals(List.of(new Command.LaunchTargetPractice(true)), launches);
    }

    @Test
    void unshiftedTargetPracticeChordLaunchesOnlyOrdinaryPractice() {
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(List.of(
                "idle-mode.target-practice=_{leftalt} +capslock",
                "idle-mode.target-benchmark={#leftalt #leftshift} +capslock | " +
                        "_{leftalt leftshift} +capslock"), runCommands);

        press(watcher, "leftalt");
        press(watcher, "capslock");

        List<Command.LaunchTargetPractice> launches =
                runCommands.stream()
                           .filter(Command.LaunchTargetPractice.class::isInstance)
                           .map(Command.LaunchTargetPractice.class::cast)
                           .toList();
        assertEquals(List.of(new Command.LaunchTargetPractice(false)), launches);
    }

    @Test
    void doubleGSurvivesUpdatesBetweenTapsAndExpiresAfter400Millis() throws Exception {
        Configuration configuration;
        try (var reader = Files.newBufferedReader(Path.of("configuration/user-custom.properties"))) {
            configuration = ConfigurationParser.parse(PropertiesReader.readPropertiesFile(reader),
                    KeyboardLayout.keyboardLayout("00000409", null));
        }
        List<Command> commands = new ArrayList<>();
        ComboWatcher watcher = watcher(configuration, commands);
        watcher.modeChanged(configuration.modeMap().get("normal-mode"));

        assertTrue(press(watcher, "g").mustBeEaten());
        release(watcher, "g");
        now[0] = now[0].plusMillis(401);
        watcher.update(0.401);
        assertTrue(press(watcher, "g").mustBeEaten());
        release(watcher, "g");
        assertFalse(commands.stream().anyMatch(Command.MacroCommand.class::isInstance));

        now[0] = now[0].plusMillis(80);
        watcher.update(0.080);
        assertTrue(press(watcher, "g").mustBeEaten());
        release(watcher, "g");
        assertEquals(List.of("gotop"), commands.stream()
                .filter(Command.MacroCommand.class::isInstance)
                .map(Command.MacroCommand.class::cast)
                .map(command -> command.macro().name())
                .toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"user-custom.properties", "user-custom-macos.properties"})
    void tabAndPBoostOnlyScrollingWhileBothAreHeld(String profile) throws Exception {
        Configuration configuration = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration", profile))),
                KeyboardLayout.keyboardLayout("00000409", null));
        ComboWatcher watcher = watcher(configuration, new ArrayList<>());
        Mode normal = configuration.modeMap().get("normal-mode");
        watcher.modeChanged(normal);

        press(watcher, "j");
        press(watcher, "tab");
        Mode fast = watcher.getMutatedMode();
        press(watcher, "p");
        Mode fastest = watcher.getMutatedMode();
        assertEquals(fast.mouse(), fastest.mouse());
        VelocityConfiguration wheel = fast.wheel().velocity();
        VelocityConfiguration boosted = fastest.wheel().velocity();
        assertEquals(2 * wheel.initialVelocity(), boosted.initialVelocity());
        assertEquals(2 * wheel.maxVelocity(), boosted.maxVelocity());
        assertEquals(2 * wheel.acceleration(), boosted.acceleration());

        release(watcher, "tab");
        assertEquals(fast.wheel(), watcher.getMutatedMode().wheel());
        press(watcher, "tab");
        assertEquals(fastest.wheel(), watcher.getMutatedMode().wheel());
        release(watcher, "p");
        assertEquals(fast.wheel(), watcher.getMutatedMode().wheel());
        release(watcher, "tab");
        assertEquals(normal.wheel(), watcher.getMutatedMode().wheel());
    }

    @Test
    void macConfigurationDoesNotAlsoLaunchOrdinaryPracticeForBenchmarkChord()
            throws Exception {
        Configuration configuration = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration/user-custom-macos.properties"))),
                KeyboardLayout.keyboardLayout("00000409", null));
        List<Command> runCommands = new ArrayList<>();
        ComboWatcher watcher = watcher(configuration, runCommands);

        press(watcher, "leftalt");
        press(watcher, "leftshift");
        press(watcher, "capslock");

        List<Command.LaunchTargetPractice> launches =
                runCommands.stream()
                           .filter(Command.LaunchTargetPractice.class::isInstance)
                           .map(Command.LaunchTargetPractice.class::cast)
                           .toList();
        assertEquals(List.of(new Command.LaunchTargetPractice(true)), launches);
    }
}
