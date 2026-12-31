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
    private final WindowsKeyboardInput input = new WindowsKeyboardInput(this::consume, this);
    private KeyboardManager manager;
    private Runnable whileMatching;

    public SimulatedWindowsKeyboard(KeyboardLayout layout) {
        activeKeyboardLayout = layout;
    }

    public void type(KeyboardManager manager, String... events) {
        type(manager, 0, events);
    }

    public void injected(KeyboardManager manager, String... events) {
        type(manager, ExtendedUser32.LLKHF_INJECTED, events);
    }

    private void type(KeyboardManager manager, int flags, String... events) {
        this.manager = manager;
        for (String text : events) {
            if (!input.dispatch(stroke(text, flags)))
                visible.add(text);
            update(0.01);
        }
    }

    /** Windows can deliver a second operator event before the first hook has returned. */
    public void overlap(KeyboardManager manager, String first, String... nested) {
        whileMatching = () -> {
            for (String text : nested)
                assertTrue(input.dispatch(stroke(text, 0)), text);
        };
        type(manager, first);
    }

    private WindowsKeyboardInput.Stroke stroke(String text, int flags) {
        Key key = Key.ofName(text.substring(1));
        return new WindowsKeyboardInput.Stroke(event(key, text.startsWith("+")),
                activeKeyboardLayout.virtualKey(key).virtualKeyCode,
                activeKeyboardLayout.scanCode(key) & 0xff,
                flags | (extendedKeys.contains(key) ? 1 : 0), false);
    }

    private boolean consume(WindowsKeyboardInput.Stroke stroke) {
        KeyEvent event = stroke.event();
        if (altShortcuts.blockAfterFailedModifier(event, manager))
            return true;
        boolean deferAlt = altShortcuts.shouldDefer(stroke, manager);
        if (whileMatching != null) {
            Runnable nested = whileMatching;
            whileMatching = null;
            nested.run();
        }
        var result = manager.keyEvent(event, deferAlt);
        userKeyEvent(event, manager);
        assertTrue(result.regurgitates().isEmpty(), event.toString());
        return altShortcuts.handle(stroke, deferAlt, result.mustBeEaten());
    }

    public void mouse(int message, int data) {
        if (!altShortcuts.handleMouse(message, data, Runnable::run, () -> {}))
            visible.add("physical mouse");
    }

    private int accepted = Integer.MAX_VALUE;

    public void limitNextSend(int count) {
        accepted = count;
    }

    private KeyEvent event(Key key, boolean press) {
        return press ? new KeyEvent.PressKeyEvent(Instant.EPOCH, key)
                     : new KeyEvent.ReleaseKeyEvent(Instant.EPOCH, key);
    }

    @Override
    int sendInputs(WinUser.INPUT[] inputs) {
        int sent = Math.min(inputs.length, accepted);
        accepted = Integer.MAX_VALUE;
        for (int i = 0; i < sent; i++) {
            WinUser.INPUT input = inputs[i];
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
            acknowledge(event, stroke.wScan.intValue());
        }
        return sent;
    }
}
