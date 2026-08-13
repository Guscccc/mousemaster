package mousemaster;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeMacroConfigurationTest {

    @Test
    void parsesFixedAndDynamicVimMacroCommands() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                        "idle-mode.toggle-macro-recording.a=+f8",
                        "idle-mode.start-macro-recording=+q -q +a",
                        "idle-mode.stop-macro-recording=+q",
                        "idle-mode.replay-macro=+f9 +a",
                        "idle-mode.replay-macro.a=+f9",
                        "idle-mode.replay-last-macro=+f10"),
                KeyboardLayout.keyboardLayout("00000409", null));

        List<Command> commands = configuration.modeMap().get(Mode.IDLE_MODE_NAME)
                .comboMap().commandsByCombo().values().stream()
                .flatMap(List::stream).toList();

        assertTrue(commands.contains(new Command.ToggleMacroRecording("a")));
        assertTrue(commands.contains(new Command.StartMacroRecording()));
        assertTrue(commands.contains(new Command.StopMacroRecording()));
        assertTrue(commands.contains(new Command.ReplayMacroFromKey()));
        assertTrue(commands.contains(new Command.ReplayMacro("a")));
        assertTrue(commands.contains(new Command.ReplayLastMacro()));
    }

    @Test
    void registerNameIsRequired() {
        IllegalArgumentException recording = assertThrows(IllegalArgumentException.class,
                () -> ConfigurationParser.parse(
                        List.of("idle-mode.toggle-macro-recording=+f8"),
                        KeyboardLayout.keyboardLayout("00000409", null)));
        assertTrue(recording.getMessage().contains("register name"));

    }

    @Test
    void recordingStateIsABuiltInVirtualKey() {
        Configuration configuration = ConfigurationParser.parse(
                List.of("idle-mode.noop.recording=_{ismacrorecording} +a",
                        "idle-mode.noop.replaying=_{ismacroreplaying} +b"),
                KeyboardLayout.keyboardLayout("00000409", null));

        assertTrue(configuration.virtualKeys()
                                .contains(BuiltInVirtualKey.IS_MACRO_RECORDING));
        assertTrue(configuration.virtualKeys()
                                .contains(BuiltInVirtualKey.IS_MACRO_REPLAYING));
    }
}
