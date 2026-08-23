package mousemaster;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InputCaptureConfigurationTest {

    @Test
    void appAndKeyAliasesExpandInInputCapturePolicy() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                "key-alias.mod=leftalt rightalt",
                "app-alias.remote=RemoteOne RemoteTwo",
                "input-capture.apps=remote",
                "input-capture.release-combo=leftctrl mod enter",
                "idle-mode.to.normal-mode=+f1",
                "normal-mode.to.idle-mode=+f1"),
                KeyboardLayout.keyboardLayoutByShortName.get("us-qwerty"));

        assertEquals(Set.of(new App("RemoteOne"), new App("RemoteTwo")),
                configuration.inputCapture().apps());
        assertEquals(List.of(Set.of(Key.leftctrl),
                        Set.of(Key.leftalt, Key.rightalt), Set.of(Key.enter)),
                configuration.inputCapture().releaseComboKeyGroups());
    }
}
