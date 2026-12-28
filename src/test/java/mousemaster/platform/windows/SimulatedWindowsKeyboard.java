package mousemaster.platform.windows;

import com.sun.jna.platform.win32.WinUser;
import mousemaster.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the Windows translator and SendInput queue without sending desktop input. */
public final class SimulatedWindowsKeyboard extends WindowsKeyboardController {

    public final List<String> visible = new ArrayList<>();

    public SimulatedWindowsKeyboard(KeyboardLayout layout) {
        activeKeyboardLayout = layout;
    }

    public void type(KeyboardManager manager, String... events) {
        for (String text : events) {
            Key key = Key.ofName(text.substring(1));
            KeyEvent event = event(key, text.startsWith("+"));
            WinUser.KBDLLHOOKSTRUCT info = new WinUser.KBDLLHOOKSTRUCT();
            info.vkCode = activeKeyboardLayout.virtualKey(key).virtualKeyCode;
            info.scanCode = activeKeyboardLayout.scanCode(key) & 0xff;
            info.flags = extendedKeys.contains(key) ? 1 : 0;
            keyboardHookCallback(info, null, null, event, false, false);
            var initialAlt = altShortcuts.initialState(event, manager, false);
            var result = manager.keyEvent(event);
            assertTrue(result.regurgitates().isEmpty(), text);
            if (!altShortcuts.handle(event, info, initialAlt, result.mustBeEaten()))
                visible.add(text);
            update(0.01);
        }
    }

    public void mouse(int message, int data) {
        WinUser.INPUT[] batch = altShortcuts.mouseChord(message, data);
        if (batch != null)
            sendInputs(batch);
        else
            visible.add("physical mouse");
    }

    private KeyEvent event(Key key, boolean press) {
        return press ? new KeyEvent.PressKeyEvent(Instant.EPOCH, key)
                     : new KeyEvent.ReleaseKeyEvent(Instant.EPOCH, key);
    }

    @Override
    int sendInputs(WinUser.INPUT[] inputs) {
        for (WinUser.INPUT input : inputs) {
            if (input.type.intValue() == WinUser.INPUT.INPUT_MOUSE) {
                var mouse = input.input.mi;
                assertEquals(WindowsMouseController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE,
                        mouse.dwExtraInfo.longValue());
                visible.add("mouse " + mouse.dwFlags.intValue() + " " + mouse.mouseData.intValue());
                continue;
            }
            var stroke = input.input.ki;
            assertEquals(MOUSEMASTER_INJECTED_EVENT_SIGNATURE, stroke.dwExtraInfo.longValue());
            Key key = activeKeyboardLayout.keyFromVirtualKey(WindowsVirtualKey.values.get(stroke.wVk.intValue()));
            assertNotNull(key);
            assertEquals(extendedKeys.contains(key), (stroke.dwFlags.intValue() & 1) != 0);
            KeyEvent event = event(key, (stroke.dwFlags.intValue() & WinUser.KEYBDINPUT.KEYEVENTF_KEYUP) == 0);
            visible.add(event.toString());
            WinUser.KBDLLHOOKSTRUCT info = new WinUser.KBDLLHOOKSTRUCT();
            info.scanCode = stroke.wScan.intValue();
            keyboardHookCallback(info, null, null, event, true, false);
        }
        return inputs.length;
    }
}
