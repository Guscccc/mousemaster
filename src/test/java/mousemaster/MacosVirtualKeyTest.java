package mousemaster;

import mousemaster.platform.macos.CoreGraphics;
import mousemaster.platform.macos.MacosVirtualKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosVirtualKeyTest {

    @Test
    void configuredUsKeysRoundTripThroughQuartz() {
        KeyboardLayout layout = KeyboardLayout.keyboardLayout("00000409", null);
        String[] names = {
                "`", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "=",
                "tab", "q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "[", "]",
                "backslash", "a", "s", "d", "f", "g", "h", "j", "k", "l", ";", "'",
                "z", "x", "c", "v", "b", "n", "m", ",", ".", "/", "space",
                "leftctrl", "rightctrl", "leftalt", "rightalt", "enter", "capslock"
        };
        for (String name : names) {
            Key key = Key.ofName(name);
            Integer virtualKey = MacosVirtualKey.virtualKeyFromKey(key, layout);
            assertNotNull(virtualKey, name);
            assertEquals(key, MacosVirtualKey.keyFromVirtualKey(virtualKey, layout), name);
        }
    }

    @Test
    void modifierStateComesFromEventFlagsInsteadOfEventOrder() {
        assertTrue(MacosVirtualKey.modifierPressed(Key.leftalt, 0x00000020L));
        assertFalse(MacosVirtualKey.modifierPressed(Key.rightalt, 0x00000020L));
        assertTrue(MacosVirtualKey.modifierPressed(Key.rightalt, 0x00000040L));
        assertFalse(MacosVirtualKey.modifierPressed(Key.leftalt, 0x00000040L));
        assertTrue(MacosVirtualKey.modifierPressed(Key.leftalt,
                CoreGraphics.eventFlagMaskAlternate));
        assertFalse(MacosVirtualKey.modifierPressed(Key.leftalt, 0));
    }

    @Test
    void suppressingOneModifierSidePreservesTheOther() {
        long genericAndLeftOption = CoreGraphics.eventFlagMaskAlternate | 0x00000020L;
        assertEquals(0, MacosVirtualKey.flagsWithoutModifier(
                Key.leftalt, genericAndLeftOption));

        long bothOptions = genericAndLeftOption | 0x00000040L;
        assertEquals(CoreGraphics.eventFlagMaskAlternate | 0x00000040L,
                MacosVirtualKey.flagsWithoutModifier(Key.leftalt, bothOptions));
    }
}
