package mousemaster.platform.windows;

import mousemaster.*;

import com.sun.jna.platform.win32.BaseTSD;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import mousemaster.platform.KeyboardController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public class WindowsKeyboardController implements KeyboardController {

    private static final Logger logger = LoggerFactory.getLogger(WindowsKeyboardController.class);

    /**
     * Written into dwExtraInfo of every keyboard event mousemaster injects via
     * SendInput. The low-level keyboard hook uses it to recognize mousemaster's
     * own injected events.
     * "MMKB" = mousemaster keyboard
     */
    public static final long MOUSEMASTER_INJECTED_EVENT_SIGNATURE = 0x4D4D4B42L;

    /**
     * https://learn.microsoft.com/en-us/windows/win32/inputdev/about-keyboard-input
     */
    public static Set<Key> extendedKeys = Set.of(
            Key.rightalt,
            Key.rightctrl,
            Key.leftwin,
            Key.rightwin,
            Key.insert,
            Key.del,
            Key.home,
            Key.end,
            Key.pageup,
            Key.pagedown,
            Key.leftarrow,
            Key.uparrow,
            Key.rightarrow,
            Key.downarrow,
            Key.numlock,
            Key.break_,
            Key.printscreen,
            Key.numpaddivide, // No numpadmultiply?
            Key.enter // Only enter from numpad?
    );

    public KeyboardLayout activeKeyboardLayout;
    final WindowsAltShortcuts altShortcuts = new WindowsAltShortcuts(this::sendInputs);

    int sendInputs(WinUser.INPUT[] inputs) {
        return User32.INSTANCE.SendInput(new WinDef.DWORD(inputs.length), inputs, inputs[0].size()).intValue();
    }

    @Override
    public void reset() {
        sendInputQueue.clear();
        earlyReleasedQueuedKeys.clear();
        userPressedKeys.clear();
        rejectedMacroPresses.clear();
        moveWaitingForKeyboardHookCallbackAcknowledgment = null;
        ticksWaitingForAcknowledgment = 0;
        pressedKeyToRepeat = null;
        durationUntilNextKeyPressRepeat = 0;
        repeatStartedDuringCurrentTick = false;
        altShortcuts.reset();
    }

    /**
     * When sending -leftalt +uparrow, leftalt is interleaved with uparrow,
     * and that prevent leftalt from being properly released:
     * 2026-02-21T23:30:38.338 [main] DEBUG mousemaster.MacroPlayer - Executing macro parallel: -leftalt +uparrow PT0S
     * 2026-02-21T23:30:38.338 [main] TRACE mousemaster.WindowsPlatform - Received key event: vkCode = 0xa4 (VK_LMENU), scanCode = 0x0, flags = 0x90, wParam = WM_KEYUP
     * 2026-02-21T23:30:38.339 [main] TRACE mousemaster.WindowsPlatform - Received key event: vkCode = 0x26 (VK_UP), scanCode = 0x0, flags = 0x11, wParam = WM_KEYDOWN
     * 2026-02-21T23:30:38.341 [main] TRACE mousemaster.WindowsPlatform - Received key event: vkCode = 0xa4 (VK_LMENU), scanCode = 0x38, flags = 0x30, wParam = WM_SYSKEYDOWN
     */
    private record SendInputMove(ResolvedMacroMove move, boolean startRepeat) {}
    private final List<SendInputMove> sendInputQueue = new LinkedList<>();
    /**
     * Keys where the user physically released the key while a pending +key
     * was sitting in the sendInputQueue. When the deferred +key is sent,
     * a -key is appended to the batch (tap instead of hold) to prevent
     * stuck repeat. This handles the case where leftalt batching splits
     * a single parallel's sends (e.g. [+leftalt, +i, -leftalt] becomes
     * [+leftalt] then deferred [+i, -leftalt]).
     */
    private final Set<Key> earlyReleasedQueuedKeys = new HashSet<>();
    private ResolvedKeyMacroMove moveWaitingForKeyboardHookCallbackAcknowledgment;
    private int ticksWaitingForAcknowledgment;

    @Override
    public void sendInputMoves(List<ResolvedMacroMove> moves, boolean startRepeat) {
        boolean sendInputQueueWasEmpty = sendInputQueue.isEmpty();
        ResolvedKeyMacroMove otherAlt = altShortcuts.adjustOtherAlt(moves);
        if (otherAlt != null)
            sendInputQueue.add(new SendInputMove(otherAlt, startRepeat));
        for (ResolvedMacroMove move : moves) {
            if (move instanceof ResolvedKeyMacroMove keyMove && altShortcuts.skipModifierMove(keyMove))
                continue;
            sendInputQueue.add(new SendInputMove(move, startRepeat));
        }
        if (moveWaitingForKeyboardHookCallbackAcknowledgment == null &&
            sendInputQueueWasEmpty)
            processOneSendInputMove();
    }

    private Key pressedKeyToRepeat;
    private double durationUntilNextKeyPressRepeat;
    /**
     * Used to prevent keyPressedNotEaten from killing a repeat that was just
     * started by a macro during the same event processing (e.g. combo triggers
     * macro +a which starts repeating, then keyPressedNotEaten is called for
     * the triggering key: we must not stop the repeat).
     */
    private boolean repeatStartedDuringCurrentTick;

    @Override
    public void keyPressedNotEaten(Key key) {
        // Ctrl and Shift can change selection during an arrow repeat. A
        // new Win or Alt press must not repeatedly move windows or navigate,
        // and a repeating letter must never turn into a shortcut.
        if (pressedKeyToRepeat != null && arrowKeys.contains(pressedKeyToRepeat) &&
            (key.equals(Key.leftshift) || key.equals(Key.rightshift) ||
             key.equals(Key.leftctrl) || key.equals(Key.rightctrl)))
            return;
        if (!repeatStartedDuringCurrentTick || !key.equals(pressedKeyToRepeat))
            pressedKeyToRepeat = null;
    }

    @Override
    public void keyReleasedNotEaten(Key key) {
        if (key.equals(pressedKeyToRepeat))
            pressedKeyToRepeat = null;
    }

    @Override
    public void recordEarlyReleaseForQueuedPress(Key key) {
        for (SendInputMove queued : sendInputQueue) {
            if (queued.move() instanceof ResolvedKeyMacroMove km &&
                km.press() && km.key().equals(key) &&
                km.destination() == MacroMoveDestination.OS) {
                earlyReleasedQueuedKeys.add(key);
                return;
            }
        }
    }

    @Override
    public void clearEarlyReleaseForQueuedPress(Key key) {
        earlyReleasedQueuedKeys.remove(key);
    }

    private final Set<Key> userPressedKeys = new HashSet<>();
    private final Set<Key> rejectedMacroPresses = new HashSet<>();

    private static final Set<Key> arrowKeys = Set.of(Key.leftarrow, Key.rightarrow, Key.uparrow, Key.downarrow);
    static final Set<Key> modifierKeys =
            Set.of(Key.leftshift, Key.rightshift, Key.leftctrl, Key.rightctrl,
                    Key.leftalt, Key.rightalt, Key.leftwin, Key.rightwin);

    boolean userHolding(Key key) {
        return userPressedKeys.contains(key);
    }

    void userKeyEvent(KeyEvent event, KeyboardManager manager) {
        // An explicitly bound physical arrow may have its release eaten
        // too. Only rely on a physical release if the matcher will pass it.
        if (event.isRelease() || (arrowKeys.contains(event.key()) && manager.isPressedKeyEaten(event.key())))
            userPressedKeys.remove(event.key());
        else {
            userPressedKeys.add(event.key());
            rejectedMacroPresses.remove(event.key());
        }
    }

    void acknowledge(KeyEvent keyEvent, int scanCode) {
        if (moveWaitingForKeyboardHookCallbackAcknowledgment == null)
            return;
        if (keyEvent.key()
                    .equals(moveWaitingForKeyboardHookCallbackAcknowledgment.key()) &&
            keyEvent.isPress() ==
            moveWaitingForKeyboardHookCallbackAcknowledgment.press()) {
            // When the user holds Left Alt, Windows can report a second
            // event for the release. Wait for the event with scan code 0x38.
            if (keyEvent.key().equals(Key.leftalt) && keyEvent.isRelease() &&
                userPressedKeys.contains(keyEvent.key()) && scanCode != 0x38)
                return;
            if (logger.isTraceEnabled())
                logger.trace("Received ackowledgment of " +
                             moveWaitingForKeyboardHookCallbackAcknowledgment +
                             ", scanCode = 0x" + Integer.toHexString(scanCode));
            moveWaitingForKeyboardHookCallbackAcknowledgment = null;
            // Continue processing next move (this is done synchronously before WindowsPlatform#keyboardHookCallback returns)
            // idle-mode.macro.gitc={+g +i -g -i} +c -> 'git checkout'
            // If user presses g, i, then a, the regurgitation of g then i will happen on
            // the +a event (and before WindowsPlatform#keyboardHookCallback returns, i.e. before 'a' will be typed)
            // User will see 'gia' (and not 'gai').
            // Process the next queued move immediately, unless it targets
            // the same modifier key (e.g. -leftwin after +leftwin): sending
            // a modifier release from inside the same modifier's press hook
            // callback can leave the key stuck because Windows hasn't fully
            // committed the press.
            boolean nextIsSameModifier = modifierKeys.contains(keyEvent.key())
 /*                   && !sendInputQueue.isEmpty()
                    && sendInputQueue.getFirst().move() instanceof ResolvedKeyMacroMove next
                    && next.key().equals(keyEvent.key())*/;
            if (!nextIsSameModifier)
                processOneSendInputMove();
        }
    }

    @Override
    public void update(double delta) {
        repeatStartedDuringCurrentTick = false;
        if (moveWaitingForKeyboardHookCallbackAcknowledgment != null) {
            ticksWaitingForAcknowledgment++;
            if (ticksWaitingForAcknowledgment >= 5) {
                logger.debug("Gave up waiting for keyboard hook acknowledgment of " +
                             moveWaitingForKeyboardHookCallbackAcknowledgment);
                moveWaitingForKeyboardHookCallbackAcknowledgment = null;
            }
            else
                return;
        }
        if (processOneSendInputMove())
            return;
        if (pressedKeyToRepeat == null)
            return;
        durationUntilNextKeyPressRepeat -= delta;
        if (durationUntilNextKeyPressRepeat <= 0) {
            sendInputMoves(List.of(new ResolvedKeyMacroMove(pressedKeyToRepeat, true, MacroMoveDestination.OS)), true);
            durationUntilNextKeyPressRepeat = 0.025d;
        }
    }

    private boolean processOneSendInputMove() {
        while (!sendInputQueue.isEmpty()) {
            SendInputMove sendInputMove = sendInputQueue.removeFirst();
            switch (sendInputMove.move()) {
                case ResolvedKeyMacroMove keyMove -> {
                    // Batch consecutive key moves into a single SendInput call. A single
                    // SendInput guarantees atomic, in-order insertion (no interleaving
                    // with user events). This also avoids nested hook callbacks: without
                    // batching, regurgitating +leftwin, +leftwin's ack handler would
                    // send -leftwin from inside +leftwin's hook callback, and Windows
                    // would not fully commit the press before seeing the release, leaving
                    // leftwin stuck.
                    List<ResolvedKeyMacroMove> batch = new ArrayList<>();
                    batch.add(keyMove);
                    // When we intercepted the physical Alt press we also own its
                    // release. Keep that transition in the same batch as the key
                    // it modifies so the next shortcut cannot overtake it.
                    boolean separateLeftAlt = !altShortcuts.tracks(Key.leftalt);
                    while (!(separateLeftAlt && keyMove.key().equals(Key.leftalt)) &&
                           !sendInputQueue.isEmpty() &&
                           sendInputQueue.getFirst().move() instanceof ResolvedKeyMacroMove next) {
                        batch.add(next);
                        sendInputQueue.removeFirst();
                        if (separateLeftAlt && next.key().equals(Key.leftalt))
                            break;
                    }
                    // If the user released a key while its +key was
                    // queued, append a -key so SendInput sends a tap
                    // (no OS-level stuck key, no mousemaster repeat).
                    for (ResolvedKeyMacroMove m : List.copyOf(batch)) {
                        if (m.press() &&
                            earlyReleasedQueuedKeys.remove(m.key())) {
                            batch.add(new ResolvedKeyMacroMove(
                                    m.key(), false, m.destination()));
                        }
                    }
                    batch.removeIf(this::skipRelease);
                    if (batch.isEmpty())
                        continue;
                    sendInputKeys(batch, sendInputMove.startRepeat());
                    return true;
                }
                case StringMacroMove stringMove -> {
                    // No acknowledgment needed for Unicode events.
                    sendInputString(stringMove.string());
                    // Continue processing the next queued move.
                }
            }
        }
        return false;
    }

    private boolean skipRelease(ResolvedKeyMacroMove move) {
        Key key = move.key();
        if (rejectedMacroPresses.remove(key) && !move.press())
            return true;
        // During a remap the OS sees one down even if the operator also
        // holds the same physical arrow. Let that physical up end the hold.
        if (!move.press() && arrowKeys.contains(key) && userPressedKeys.contains(key)) {
            keyReleasedNotEaten(key);
            return true;
        }
        return false;
    }

    private void sendInputKeys(List<ResolvedKeyMacroMove> moves, boolean triggerKeyRepeating) {
        Key previousRepeat = pressedKeyToRepeat;
        WinUser.INPUT[] pInputs =
                (WinUser.INPUT[]) new WinUser.INPUT().toArray(moves.size());
        if (moves.stream()
                 .map(move -> WindowsVirtualKey.windowsVirtualKeyFromKey(move.key(),
                         activeKeyboardLayout))
                 .anyMatch(Objects::isNull)) {
            // Happens when a macro output contains a key not in the active keyboard layout.
            return;
        }
        for (int moveIndex = 0; moveIndex < moves.size(); moveIndex++) {
            ResolvedKeyMacroMove move = moves.get(moveIndex);
            WindowsVirtualKey windowsVirtualKey =
                    WindowsVirtualKey.windowsVirtualKeyFromKey(move.key(),
                            activeKeyboardLayout);
            // Key already pressed.
            if (move.press()) {
                // Restoring a held modifier after a remap must not auto-repeat it.
                if (triggerKeyRepeating && !modifierKeys.contains(move.key())) {
                    pressedKeyToRepeat = move.key();
                    durationUntilNextKeyPressRepeat = 0.5d;
                    repeatStartedDuringCurrentTick = true;
                }
            }
            else if (move.key().equals(pressedKeyToRepeat)) {
                pressedKeyToRepeat = null;
            }
            int scanCode = activeKeyboardLayout.scanCode(move.key());
            int flags = (extendedKeys.contains(move.key()) ? WinUser.KEYBDINPUT.KEYEVENTF_EXTENDEDKEY : 0)
                        | (move.press() ? 0 : WinUser.KEYBDINPUT.KEYEVENTF_KEYUP);
            WindowsKeyboardInput.keyboardInput(pInputs[moveIndex], windowsVirtualKey.virtualKeyCode,
                    scanCode == -1 ? 0 : scanCode & 0xff, flags);
        }
        if (logger.isTraceEnabled()) {
            logger.trace("Sending " + moves + ", triggerKeyRepeating = " + triggerKeyRepeating);
            logger.trace("Waiting for ackowledgment of " + moves.getLast());
        }
        moveWaitingForKeyboardHookCallbackAcknowledgment = moves.getLast();
        ticksWaitingForAcknowledgment = 0;
        int sent = sendInputs(pInputs);
        if (sent != moves.size()) {
            logger.warn("Windows accepted {} of {} keyboard events, stopping repeat", sent, moves.size());
            cancelRejectedMoves(moves.subList(sent, moves.size()), previousRepeat);
        }
    }

    private void cancelRejectedMoves(List<ResolvedKeyMacroMove> missing, Key previousRepeat) {
        pressedKeyToRepeat = null;
        repeatStartedDuringCurrentTick = false;
        moveWaitingForKeyboardHookCallbackAcknowledgment = null;
        // A missing modifier invalidates subsequent queued presses, even
        // in the next batch. Never replay them without that modifier.
        List<ResolvedKeyMacroMove> canceled = new ArrayList<>(missing);
        for (SendInputMove item : sendInputQueue)
            if (item.move() instanceof ResolvedKeyMacroMove keyMove)
                canceled.add(keyMove);
        sendInputQueue.clear();
        earlyReleasedQueuedKeys.clear();
        for (ResolvedKeyMacroMove move : canceled.reversed())
            altShortcuts.rejectedModifierMove(move);
        for (ResolvedKeyMacroMove move : canceled) {
            Key key = move.key();
            if (userPressedKeys.contains(key))
                continue;
            if (move.press()) {
                // A rejected repeat still has a successful initial press.
                if (!key.equals(previousRepeat))
                    rejectedMacroPresses.add(key);
            }
            else if (!rejectedMacroPresses.remove(key)) {
                // Only retry a release, once, while it still belongs to us.
                WindowsVirtualKey vk = activeKeyboardLayout.virtualKey(key);
                if (vk != null)
                    sendInputKeyRelease(vk.virtualKeyCode, extendedKeys.contains(key));
            }
        }
    }

    public void sendInputString(String string) {
        logger.trace("Sending input string: " + string);
        int inputCount = string.length() * 2; // down + up per character
        WinUser.INPUT[] pInputs =
                (WinUser.INPUT[]) new WinUser.INPUT().toArray(inputCount);
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            int downIndex = i * 2;
            int upIndex = downIndex + 1;
            // Key down.
            pInputs[downIndex].type = new WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD);
            pInputs[downIndex].input.setType(WinUser.KEYBDINPUT.class);
            pInputs[downIndex].input.ki.wVk = new WinDef.WORD(0);
            pInputs[downIndex].input.ki.wScan = new WinDef.WORD(c);
            pInputs[downIndex].input.ki.dwFlags = new WinDef.DWORD(WinUser.KEYBDINPUT.KEYEVENTF_UNICODE);
            pInputs[downIndex].input.ki.dwExtraInfo =
                    new BaseTSD.ULONG_PTR(MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
            // Key up.
            pInputs[upIndex].type = new WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD);
            pInputs[upIndex].input.setType(WinUser.KEYBDINPUT.class);
            pInputs[upIndex].input.ki.wVk = new WinDef.WORD(0);
            pInputs[upIndex].input.ki.wScan = new WinDef.WORD(c);
            pInputs[upIndex].input.ki.dwFlags = new WinDef.DWORD(
                    WinUser.KEYBDINPUT.KEYEVENTF_UNICODE |
                    WinUser.KEYBDINPUT.KEYEVENTF_KEYUP);
            pInputs[upIndex].input.ki.dwExtraInfo =
                    new BaseTSD.ULONG_PTR(MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
        }
        User32.INSTANCE.SendInput(new WinDef.DWORD(inputCount), pInputs,
                pInputs[0].size());
    }

    public void sendInputKeyRelease(int virtualKeyCode, boolean extendedKey) {
        WinUser.INPUT[] pInputs =
                (WinUser.INPUT[]) new WinUser.INPUT().toArray(1);
        pInputs[0].type = new WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD);
        pInputs[0].input.setType(WinUser.KEYBDINPUT.class);
        pInputs[0].input.ki.wVk = new WinDef.WORD(virtualKeyCode);
        int flags = WinUser.KEYBDINPUT.KEYEVENTF_KEYUP;
        if (extendedKey)
            flags |= WinUser.KEYBDINPUT.KEYEVENTF_EXTENDEDKEY;
        pInputs[0].input.ki.dwFlags = new WinDef.DWORD(flags);
        pInputs[0].input.ki.dwExtraInfo =
                new BaseTSD.ULONG_PTR(MOUSEMASTER_INJECTED_EVENT_SIGNATURE);
        if (sendInputs(pInputs) != 1)
            logger.warn("Windows rejected a keyboard release");
    }

}
