package mousemaster.platform.windows;

import mousemaster.Key;
import mousemaster.KeyboardLayout;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static mousemaster.platform.windows.WindowsKeyboardController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE;
import static mousemaster.platform.windows.WindowsPlatform.bypassKeyboardManager;
import static org.junit.jupiter.api.Assertions.*;

class WindowsShortcutInputTest {

    @Test
    void remoteDesktopModifierIsOperatorInputUnlessExplicitlyIgnored() {
        assertFalse(bypassKeyboardManager(true, 0, false));
        assertFalse(bypassKeyboardManager(true, 0x1234, false));
        assertTrue(bypassKeyboardManager(true, 0, true));
        assertFalse(bypassKeyboardManager(false, 0, true));
    }

    @Test
    void mousemasterMacroOutputNeverReentersShortcutMatching() {
        assertTrue(bypassKeyboardManager(true, MOUSEMASTER_INJECTED_EVENT_SIGNATURE, false));
        assertTrue(bypassKeyboardManager(true, MOUSEMASTER_INJECTED_EVENT_SIGNATURE, true));
    }

    @Test
    void altRemapsUseTheirWindowsSideEvenWithAMixedOrMissingScanCode() {
        KeyboardLayout us = KeyboardLayout.keyboardLayout("00000409", null);
        assertEquals(Key.rightalt, WindowsVirtualKey.keyFromWindowsEvent(
                WindowsVirtualKey.VK_RMENU, 0x38, 0x10, us));
        assertEquals(Key.rightalt, WindowsVirtualKey.keyFromWindowsEvent(
                WindowsVirtualKey.VK_RMENU, 0x38, 0x91, us));
        assertEquals(Key.leftalt, WindowsVirtualKey.keyFromWindowsEvent(
                WindowsVirtualKey.VK_LMENU, 0, 0x10, us));
    }

    @Test
    void heldOrPreviouslyReleasedAltNeverTriggersAWatchdogRelease() {
        WindowsReleaseChecks checks = new WindowsReleaseChecks();
        checks.record(Key.rightalt, false, false);
        checks.record(Key.rightalt, true, false);
        checks.record(Key.leftalt, false, false);
        assertTrue(checks.takePending().isEmpty());
        checks.record(Key.rightalt, false, true);
        assertTrue(checks.takePending().isEmpty());
        checks.record(Key.rightalt, true, true);
        checks.record(Key.rightalt, false, false);
        assertTrue(checks.takePending().isEmpty());
        checks.record(Key.leftctrl, true, true);
        assertEquals(Set.of(Key.leftctrl), checks.takePending());
        assertTrue(checks.takePending().isEmpty());
    }
}
