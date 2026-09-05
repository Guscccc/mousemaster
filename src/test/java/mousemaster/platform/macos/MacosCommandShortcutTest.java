package mousemaster.platform.macos;

import mousemaster.Configuration;
import mousemaster.ConfigurationParser;
import mousemaster.Key;
import mousemaster.KeyboardLayout;
import mousemaster.PropertiesReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosCommandShortcutTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void eventTapObservesLeftMousePresses() {
        assertNotEquals(0, MacosKeyboardEventTap.eventMask() &
                           CoreGraphics.eventMaskBit(CoreGraphics.leftMouseDown));
    }

    @Test
    void macConfigurationPassesEveryCommandLetterChordToTheOperatingSystem()
            throws Exception {
        Configuration configuration = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration/user-custom-macos.properties"))),
                KeyboardLayout.keyboardLayout("00000409", null));
        Set<Key> modifiers = configuration.passThroughShortcutModifiers();

        assertEquals(Set.of(Key.leftwin, Key.rightwin), modifiers);
        IntStream.rangeClosed('a', 'z')
                 .mapToObj(character -> Key.ofName(String.valueOf((char) character)))
                 .forEach(key -> assertTrue(
                         MacosKeyboardEventTap.passThroughShortcut(key,
                                 CoreGraphics.eventFlagMaskCommand, modifiers),
                         "Command+" + key.name()));
    }

    @Test
    void commandEventsRemainVisibleToMousemasterButTheirChordKeysDoNot() {
        Set<Key> modifiers = Set.of(Key.leftwin, Key.rightwin);

        assertFalse(MacosKeyboardEventTap.passThroughShortcut(Key.leftwin,
                CoreGraphics.eventFlagMaskCommand, modifiers));
        assertFalse(MacosKeyboardEventTap.passThroughShortcut(Key.rightwin,
                CoreGraphics.eventFlagMaskCommand, modifiers));
        assertTrue(MacosKeyboardEventTap.passThroughShortcut(Key.leftshift,
                CoreGraphics.eventFlagMaskCommand | CoreGraphics.eventFlagMaskShift,
                modifiers));
        assertFalse(MacosKeyboardEventTap.passThroughShortcut(Key.ofName("c"),
                0, modifiers));
    }
}
