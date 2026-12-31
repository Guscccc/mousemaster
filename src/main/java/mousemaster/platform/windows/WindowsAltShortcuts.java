package mousemaster.platform.windows;

import com.sun.jna.platform.win32.BaseTSD;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyboardManager;
import mousemaster.MacroMoveDestination;
import mousemaster.ResolvedKeyMacroMove;
import mousemaster.ResolvedMacroMove;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * Windows gives Alt alone a meaning (menu focus). Keep the physical state in
 * KeyboardManager, but wait for the binding decision before exposing Alt to
 * Windows. A single hold can include several remaps and native shortcuts.
 */
final class WindowsAltShortcuts {
    private enum State { PENDING, CONSUMED, VISIBLE }

    private final Map<Key, State> held = new LinkedHashMap<>();
    private final Set<Key> injectedAlts = new HashSet<>();
    private final Set<Key> rejectedPresses = new HashSet<>();
    private final Set<Key> blockedUntilRelease = new HashSet<>();
    private final ToIntFunction<WinUser.INPUT[]> send;

    WindowsAltShortcuts(ToIntFunction<WinUser.INPUT[]> send) {
        this.send = send;
    }

    void reset() {
        held.clear();
        injectedAlts.clear();
        rejectedPresses.clear();
        blockedUntilRelease.clear();
    }

    private void consumePendingAlts() {
        held.replaceAll((alt, state) -> state == State.PENDING ? State.CONSUMED : state);
    }

    void rejectPress(Key key) {
        rejectedPresses.add(key);
        consumePendingAlts();
    }

    private boolean missingModifier() {
        return !rejectedPresses.isEmpty() &&
               rejectedPresses.stream().anyMatch(WindowsKeyboardController.modifierKeys::contains);
    }

    // A lost modifier can change a shortcut into a click, a different
    // shortcut, or a Mousemaster command. Discard new actions before matching.
    // Always process releases for keys that were already down.
    boolean blockAfterFailedModifier(KeyEvent event, KeyboardManager manager) {
        Key key = event.key();
        if (blockedUntilRelease.contains(key)) {
            if (event.isRelease())
                blockedUntilRelease.remove(key);
            return true;
        }
        if (rejectedPresses.isEmpty())
            return false;
        rejectedPresses.removeIf(pressed -> !manager.isPressed(pressed));
        if (event.isPress() && !manager.isPressed(key) && missingModifier() &&
            !WindowsKeyboardController.modifierKeys.contains(key)) {
            blockedUntilRelease.add(key);
            consumePendingAlts();
            return true;
        }
        return false;
    }

    // Called before the matcher sees the press. AltGr's companion Ctrl and
    // its following (duplicate) Right Alt must stay in the native input stream.
    boolean shouldDefer(WindowsKeyboardInput.Stroke stroke, KeyboardManager manager) {
        KeyEvent event = stroke.event();
        // A lock screen or long pause can reset the matcher without a key-up.
        if (!held.isEmpty() && held.keySet().removeIf(key -> !manager.isPressed(key)))
            injectedAlts.retainAll(held.keySet());
        Key key = event.key();
        if ((!key.equals(Key.leftalt) && !key.equals(Key.rightalt)) ||
            !event.isPress() || stroke.altgrLeftctrl() || manager.isPressed(key) ||
            !manager.isCurrentModePressedPreconditionKey(key))
            return false;
        // A remapper can report the other half of this hold while an
        // application shortcut is still down. Track it as a modifier so it
        // cannot disable all later bindings until the user releases Alt.
        boolean firstInjected = !injectedAlts.isEmpty();
        boolean replacement = held.size() == 1 && stroke.injected() != firstInjected;
        return replacement || !manager.pressingUnhandledKey();
    }

    boolean tracks(Key key) {
        return held.containsKey(key);
    }

    boolean hidden(Key key) {
        State state = held.get(key);
        return rejectedPresses.contains(key) || (state != null && state != State.VISIBLE);
    }

    // A physical Alt plus a remapper's injected replacement is just one hold.
    // Two remote (injected) Alts are as valid as two local ones.
    private boolean remappedPair() {
        return held.size() == 2 && injectedAlts.size() == 1;
    }

    // When a macro lifts one Alt, expose the other if it is a distinct
    // modifier. If the other is its replacement, both must be up instead.
    ResolvedKeyMacroMove adjustOtherAlt(List<ResolvedMacroMove> moves) {
        if (held.size() != 2)
            return null;
        boolean liftLeft = false, liftRight = false;
        for (ResolvedMacroMove move : moves) {
            if (!(move instanceof ResolvedKeyMacroMove keyMove))
                continue;
            if (!keyMove.press()) {
                liftLeft |= keyMove.key().equals(Key.leftalt);
                liftRight |= keyMove.key().equals(Key.rightalt);
            }
            else if (!WindowsKeyboardController.modifierKeys.contains(keyMove.key())) {
                if (liftLeft == liftRight)
                    return null;
                Key other = liftLeft ? Key.rightalt : Key.leftalt;
                boolean visible = held.get(other) == State.VISIBLE;
                boolean keepDown = !remappedPair();
                if (visible == keepDown)
                    return null;
                held.put(other, keepDown ? State.VISIBLE : State.CONSUMED);
                return new ResolvedKeyMacroMove(other, keepDown, MacroMoveDestination.OS);
            }
        }
        return null;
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
    boolean handle(WindowsKeyboardInput.Stroke stroke, boolean deferAlt, boolean consumed) {
        KeyEvent event = stroke.event();
        Key key = event.key();
        if (rejectedPresses.contains(key)) {
            if (event.isRelease())
                rejectedPresses.remove(key);
            return true;
        }
        if (deferAlt && !consumed) {
            // An Alt that joins an existing shortcut (including a remapper's
            // late replacement) is not a new standalone tap.
            boolean alreadyUsed = held.containsValue(State.CONSUMED) || held.containsValue(State.VISIBLE);
            held.put(key, alreadyUsed ? State.CONSUMED : State.PENDING);
            if (stroke.injected())
                injectedAlts.add(key);
            if (remappedPair()) {
                Key original = injectedAlts.contains(Key.leftalt) ? Key.rightalt : Key.leftalt;
                held.replace(original, State.PENDING, State.CONSUMED);
            }
        }
        if (held.isEmpty())
            return consumed;
        if (event.isRelease() && held.containsKey(key)) {
            State state = held.remove(key);
            injectedAlts.remove(key);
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
            if (event.isPress())
                consumePendingAlts();
            return true;
        }
        // A modifier can change during a repeating arrow. Only expose Alt
        // on a modifier release for a modifier-only chord (e.g. Alt+Shift).
        boolean modifier = WindowsKeyboardController.modifierKeys.contains(key);
        if (event.isPress() && modifier)
            return false;
        if (event.isRelease() && (!modifier || !held.containsValue(State.PENDING)))
            return false;
        // A pass-through key must not overtake the deferred modifier. Replay
        // both in one SendInput batch, retaining the original scan code and side.
        WinUser.INPUT[] batch = nativeChord();
        if (batch == null)
            return false;
        stroke.writeTo(batch[batch.length - 1]);
        int sent = send.applyAsInt(batch);
        if (sent == batch.length)
            return true;
        unsubmittedModifiers(batch, sent);
        // Never turn a failed Ctrl+Alt+W into Ctrl+W. Suppress repeats
        // even after Alt comes up, but always let a real modifier up.
        if (event.isRelease())
            return false;
        rejectPress(key);
        return true;
    }

    // Do not pass a later Alt release for a press that SendInput rejected.
    private void unsubmittedModifiers(WinUser.INPUT[] batch, int sent) {
        for (int i = sent; i < batch.length - 1; i++) {
            int vk = batch[i].input.ki.wVk.intValue();
            Key key = vk == WindowsVirtualKey.VK_RMENU.virtualKeyCode ? Key.rightalt : Key.leftalt;
            held.replace(key, State.VISIBLE, State.CONSUMED);
        }
    }

    // If Windows rejected a macro's Alt release, the eventual physical
    // release still needs to reach the app.
    void rejectedModifierMove(ResolvedKeyMacroMove move) {
        held.replace(move.key(), move.press() ? State.CONSUMED : State.VISIBLE);
    }

    // Only the mouse hook thread accesses this set, even during a reload.
    private final Set<Integer> rejectedButtons = new HashSet<>();

    /** Prepare on the input thread, then send from the mouse hook to avoid a deadlock. */
    boolean handleMouse(int message, int mouseData, Consumer<Runnable> onInputThread, Runnable beforeChord) {
        int button = switch (message) {
            case 0x0201, 0x0202 -> 1;
            case 0x0204, 0x0205 -> 2;
            case 0x0207, 0x0208 -> 3;
            case 0x020B, 0x020C -> 3 + (mouseData >>> 16);
            default -> 0;
        };
        // Discard the matching up, never an unrelated button or a fresh click.
        if (button != 0 && rejectedButtons.remove(button) &&
            (message == 0x0202 || message == 0x0205 || message == 0x0208 || message == 0x020C))
            return true;
        AtomicReference<WinUser.INPUT[]> chord = new AtomicReference<>();
        onInputThread.accept(() -> {
            beforeChord.run();
            chord.set(mouseChord(message, mouseData));
        });
        WinUser.INPUT[] batch = chord.get();
        if (batch == null)
            return false;
        int sent = batch.length == 0 ? 0 : send.applyAsInt(batch);
        if (batch.length == 0 || sent != batch.length) {
            if (button != 0)
                rejectedButtons.add(button);
            if (batch.length != 0)
                onInputThread.accept(() -> unsubmittedModifiers(batch, sent));
        }
        // A failed Alt+click must not become an ordinary click.
        return true;
    }

    private WinUser.INPUT[] mouseChord(int message, int mouseData) {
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
        if (missingModifier()) {
            consumePendingAlts();
            return new WinUser.INPUT[0]; // Suppress this action without sending any input.
        }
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
        // Forward only the replacement to avoid remapping the original again.
        if (remappedPair() && held.containsValue(State.VISIBLE))
            return null;
        Set<Key> keys = remappedPair() ? injectedAlts : held.keySet();
        int count = 0;
        for (Key key : keys)
            if (hidden(key))
                count++;
        if (count == 0)
            return null;
        WinUser.INPUT[] batch = inputs(count + 1);
        int index = 0;
        for (Key key : keys) {
            if (!hidden(key))
                continue;
            alt(batch[index++], key, true);
            held.put(key, State.VISIBLE);
        }
        return batch;
    }

    private static WinUser.INPUT[] inputs(int count) {
        return (WinUser.INPUT[]) new WinUser.INPUT().toArray(count);
    }

    private static void alt(WinUser.INPUT input, Key key, boolean press) {
        boolean right = key.equals(Key.rightalt);
        WindowsVirtualKey vk = right ? WindowsVirtualKey.VK_RMENU : WindowsVirtualKey.VK_LMENU;
        WindowsKeyboardInput.keyboardInput(input, vk.virtualKeyCode, 0x38,
                (right ? WinUser.KEYBDINPUT.KEYEVENTF_EXTENDEDKEY : 0) |
                (press ? 0 : WinUser.KEYBDINPUT.KEYEVENTF_KEYUP));
    }
}
