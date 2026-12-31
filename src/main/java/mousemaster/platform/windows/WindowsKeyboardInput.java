package mousemaster.platform.windows;

import com.sun.jna.platform.win32.BaseTSD;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import mousemaster.KeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.function.Predicate;

/** Serialize operator input when Windows calls the keyboard hook recursively. */
final class WindowsKeyboardInput {

    private static final Logger logger = LoggerFactory.getLogger(WindowsKeyboardInput.class);

    // Only store values. The native hook structure expires when its callback returns.
    record Stroke(KeyEvent event, int vkCode, int scanCode, int flags, boolean altgrLeftctrl) {
        boolean injected() {
            return (flags & ExtendedUser32.LLKHF_INJECTED) != 0;
        }

        void writeTo(WinUser.INPUT input) {
            int keyFlags = flags & WinUser.KEYBDINPUT.KEYEVENTF_EXTENDEDKEY;
            if (event.isRelease())
                keyFlags |= WinUser.KEYBDINPUT.KEYEVENTF_KEYUP;
            keyboardInput(input, vkCode, scanCode, keyFlags);
        }
    }

    private final Predicate<Stroke> consume;
    private final WindowsKeyboardController keyboard;
    private final ArrayDeque<Stroke> pending = new ArrayDeque<>();
    private boolean dispatching;

    WindowsKeyboardInput(Predicate<Stroke> consume, WindowsKeyboardController keyboard) {
        this.consume = consume;
        this.keyboard = keyboard;
    }

    /** True if the original hook event must be suppressed. */
    boolean dispatch(Stroke stroke) {
        if (dispatching) {
            // Forwarding even an unbound key here can put it ahead of Alt.
            pending.addLast(stroke);
            return true;
        }
        dispatching = true;
        try {
            boolean alreadyDown = keyboard.userHolding(stroke.event().key());
            boolean eaten = consume.test(stroke);
            if (pending.isEmpty())
                return eaten;
            // The outer event cannot reach Windows until this callback
            // returns. Replay it first if it too belongs in the output.
            if (!eaten)
                eaten = replay(stroke, alreadyDown);
            while (!pending.isEmpty()) {
                Stroke next = pending.removeFirst();
                boolean held = keyboard.userHolding(next.event().key());
                if (!consume.test(next) && !replay(next, held)) {
                    // An intercepted nested release has no physical fallback.
                    if (next.event().isRelease() && !replay(next, held))
                        logger.warn("Unable to forward deferred keyboard release");
                }
            }
            return eaten;
        }
        finally {
            pending.clear();
            dispatching = false;
        }
    }

    private boolean replay(Stroke stroke, boolean alreadyDown) {
        WinUser.INPUT input = new WinUser.INPUT();
        stroke.writeTo(input);
        if (keyboard.sendInputs(new WinUser.INPUT[]{input}) == 1)
            return true;
        // Never let a queued shortcut overtake a missing modifier. Only
        // suppress a matching up if the initial down really was lost.
        if (stroke.event().isPress() && !alreadyDown) {
            keyboard.altShortcuts.rejectPress(stroke.event().key());
            return true;
        }
        return false;
    }

    static void keyboardInput(WinUser.INPUT input, int vkCode, int scanCode, int flags) {
        input.type = new WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD);
        input.input.setType(WinUser.KEYBDINPUT.class);
        input.input.ki.wVk = new WinDef.WORD(vkCode);
        input.input.ki.wScan = new WinDef.WORD(scanCode);
        input.input.ki.dwFlags = new WinDef.DWORD(flags);
        input.input.ki.dwExtraInfo = new BaseTSD.ULONG_PTR(
                WindowsKeyboardController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
    }
}
