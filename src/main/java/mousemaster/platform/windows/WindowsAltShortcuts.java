package mousemaster.platform.windows;

import com.sun.jna.platform.win32.BaseTSD;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyboardManager;
import mousemaster.ResolvedKeyMacroMove;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Windows gives Alt alone a meaning (menu focus). Keep the physical state in
 * KeyboardManager, but wait for the binding decision before exposing Alt to
 * Windows. A single hold can include several remaps and native shortcuts.
 */
final class WindowsAltShortcuts {
    enum State { PENDING, CONSUMED, VISIBLE }

    private final Map<Key, State> held = new LinkedHashMap<>();
    private final ToIntFunction<WinUser.INPUT[]> send;

    WindowsAltShortcuts(ToIntFunction<WinUser.INPUT[]> send) {
        this.send = send;
    }

    void reset() {
        held.clear();
    }

    // Called before the matcher sees the press. AltGr's companion Ctrl and
    // its following (duplicate) Right Alt must stay in the native input stream.
    State initialState(KeyEvent event, KeyboardManager manager, boolean altgrLeftctrl) {
        // A lock screen or long pause can reset the matcher without a key-up.
        if (!held.isEmpty())
            held.keySet().removeIf(key -> !manager.isPressed(key));
        Key key = event.key();
        if ((!key.equals(Key.leftalt) && !key.equals(Key.rightalt)) ||
            !event.isPress() || altgrLeftctrl || manager.isPressed(key) ||
            !manager.isCurrentModePressedPreconditionKey(key) || manager.pressingUnhandledKey())
            return null;
        // Existing native chords keep their original Alt press. Track it in
        // case the other modifier comes up and a bound shortcut follows.
        if (manager.isPressed(Key.leftctrl) || manager.isPressed(Key.rightctrl) ||
            manager.isPressed(Key.leftshift) || manager.isPressed(Key.rightshift) ||
            manager.isPressed(Key.leftwin) || manager.isPressed(Key.rightwin))
            return State.VISIBLE;
        return State.PENDING;
    }

    boolean hidden(Key key) {
        State state = held.get(key);
        return state != null && state != State.VISIBLE;
    }

    // Remaps often lift a physical modifier before their output and restore
    // it afterwards. Never release an unseen Alt or restore it speculatively.
    // Once visible, lift it once and defer it again for the next shortcut.
    boolean skipModifierMove(ResolvedKeyMacroMove move) {
        State state = held.get(move.key());
        if (state == null)
            return false;
        if (move.press())
            return true;
        held.put(move.key(), State.CONSUMED);
        return state != State.VISIBLE;
    }

    /** Returns true if the original hook event must be suppressed. */
    boolean handle(KeyEvent event, WinUser.KBDLLHOOKSTRUCT info, State initial, boolean consumed) {
        Key key = event.key();
        if (initial != null && !consumed)
            held.put(key, initial);
        if (held.isEmpty())
            return consumed;
        if (event.isRelease()) {
            State state = held.remove(key);
            if (state == null)
                return consumed;
            if (state == State.PENDING && !consumed) {
                WinUser.INPUT[] tap = inputs(2);
                alt(tap[0], key, true);
                alt(tap[1], key, false);
                // If only the down was accepted, let the real release through.
                return send.applyAsInt(tap) != 1;
            }
            return state != State.VISIBLE;
        }
        if (held.containsKey(key))
            return hidden(key) || consumed;
        if (consumed) {
            held.replaceAll((alt, state) -> state == State.PENDING ? State.CONSUMED : state);
            return true;
        }
        // A pass-through key must not overtake the deferred modifier. Replay
        // both in one SendInput batch, retaining the original scan code and side.
        WinUser.INPUT[] batch = nativeChord();
        if (batch == null)
            return false;
        keyboardInput(batch[batch.length - 1], info.vkCode, info.scanCode, info.flags & 1);
        int sent = send.applyAsInt(batch);
        if (sent != batch.length)
            unsubmittedModifiers(batch, sent);
        return sent == batch.length;
    }

    // Do not pass a later Alt release for a press that SendInput rejected.
    void unsubmittedModifiers(WinUser.INPUT[] batch, int sent) {
        for (int i = sent; i < batch.length - 1; i++) {
            int vk = batch[i].input.ki.wVk.intValue();
            Key key = vk == WindowsVirtualKey.VK_RMENU.virtualKeyCode ? Key.rightalt : Key.leftalt;
            held.replace(key, State.VISIBLE, State.CONSUMED);
        }
    }

    /** Prepare on the input thread, then send from the mouse hook. */
    WinUser.INPUT[] mouseChord(int message, int mouseData) {
        int flag = switch (message) {
            case 0x0201 -> ExtendedUser32.MOUSEEVENTF_LEFTDOWN;
            case 0x0204 -> ExtendedUser32.MOUSEEVENTF_RIGHTDOWN;
            case 0x0207 -> ExtendedUser32.MOUSEEVENTF_MIDDLEDOWN;
            case 0x020A -> ExtendedUser32.MOUSEEVENTF_WHEEL;
            case 0x020B -> 0x0080; // WM_XBUTTONDOWN -> MOUSEEVENTF_XDOWN
            case 0x020E -> ExtendedUser32.MOUSEEVENTF_HWHEEL;
            default -> 0;
        };
        if (flag == 0)
            return null;
        WinUser.INPUT[] batch = nativeChord();
        if (batch == null)
            return null;
        WinUser.INPUT input = batch[batch.length - 1];
        input.type = new WinDef.DWORD(WinUser.INPUT.INPUT_MOUSE);
        input.input.setType(WinUser.MOUSEINPUT.class);
        input.input.mi.dwFlags = new WinDef.DWORD(flag);
        input.input.mi.mouseData = new WinDef.DWORD(Integer.toUnsignedLong(mouseData >> 16));
        input.input.mi.dwExtraInfo = new BaseTSD.ULONG_PTR(
                WindowsMouseController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
        return batch;
    }

    private WinUser.INPUT[] nativeChord() {
        int count = 0;
        for (State state : held.values())
            if (state != State.VISIBLE)
                count++;
        if (count == 0)
            return null;
        WinUser.INPUT[] batch = inputs(count + 1);
        int index = 0;
        for (var entry : held.entrySet()) {
            if (entry.getValue() == State.VISIBLE)
                continue;
            alt(batch[index++], entry.getKey(), true);
            entry.setValue(State.VISIBLE);
        }
        return batch;
    }

    private static WinUser.INPUT[] inputs(int count) {
        return (WinUser.INPUT[]) new WinUser.INPUT().toArray(count);
    }

    private static void alt(WinUser.INPUT input, Key key, boolean press) {
        boolean right = key.equals(Key.rightalt);
        WindowsVirtualKey vk = right ? WindowsVirtualKey.VK_RMENU : WindowsVirtualKey.VK_LMENU;
        keyboardInput(input, vk.virtualKeyCode, 0x38,
                (right ? WinUser.KEYBDINPUT.KEYEVENTF_EXTENDEDKEY : 0) |
                (press ? 0 : WinUser.KEYBDINPUT.KEYEVENTF_KEYUP));
    }

    private static void keyboardInput(WinUser.INPUT input, int vkCode, int scanCode, int flags) {
        input.type = new WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD);
        input.input.setType(WinUser.KEYBDINPUT.class);
        input.input.ki.wVk = new WinDef.WORD(vkCode);
        input.input.ki.wScan = new WinDef.WORD(scanCode);
        input.input.ki.dwFlags = new WinDef.DWORD(flags);
        input.input.ki.dwExtraInfo = new BaseTSD.ULONG_PTR(
                WindowsKeyboardController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
    }
}
