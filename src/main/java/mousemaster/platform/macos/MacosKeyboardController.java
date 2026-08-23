package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyboardLayout;
import mousemaster.MacroMoveDestination;
import mousemaster.ResolvedKeyMacroMove;
import mousemaster.ResolvedMacroMove;
import mousemaster.StringMacroMove;
import mousemaster.platform.KeyboardController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MacosKeyboardController implements KeyboardController {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosKeyboardController.class);

    public KeyboardLayout activeKeyboardLayout;

    private record SendInputMove(ResolvedMacroMove move, boolean startRepeat) {}

    private final List<SendInputMove> sendInputQueue = new ArrayList<>();
    private final Set<Key> earlyReleasedQueuedKeys = new HashSet<>();
    private final Set<Key> physicallyPressedModifiers = new HashSet<>();
    /**
     * Macro modifier releases must not change a modifier the user is physically holding.
     * They instead remove that modifier only from subsequently generated event flags.
     */
    private final Set<Key> suppressedPhysicalModifiers = new HashSet<>();
    private Key pressedKeyToRepeat;
    private double durationUntilNextKeyPressRepeat;
    private boolean repeatStartedDuringCurrentTick;
    private final double keyRepeatDelay;
    private final double keyRepeatInterval;

    public MacosKeyboardController() {
        MacosKeyboardPreferences.Repeat repeat = MacosKeyboardPreferences.repeat();
        keyRepeatDelay = repeat.delaySeconds();
        keyRepeatInterval = repeat.intervalSeconds();
    }

    @Override
    public void reset() {
        sendInputQueue.clear();
        earlyReleasedQueuedKeys.clear();
        suppressedPhysicalModifiers.clear();
        pressedKeyToRepeat = null;
        durationUntilNextKeyPressRepeat = 0;
        repeatStartedDuringCurrentTick = false;
    }

    @Override
    public void sendInputMoves(List<ResolvedMacroMove> moves, boolean startRepeat) {
        for (ResolvedMacroMove move : moves)
            sendInputQueue.add(new SendInputMove(move, startRepeat));
    }

    @Override
    public void keyPressedNotEaten(Key key) {
        if (!repeatStartedDuringCurrentTick || !key.equals(pressedKeyToRepeat))
            pressedKeyToRepeat = null;
    }

    @Override
    public void keyReleasedNotEaten(Key key) {
        if (key.equals(pressedKeyToRepeat))
            pressedKeyToRepeat = null;
    }

    public void physicalKeyEvent(KeyEvent event) {
        Key key = event.key();
        if (!MacosVirtualKey.isModifier(key))
            return;
        if (event.isPress()) {
            physicallyPressedModifiers.add(key);
            suppressedPhysicalModifiers.remove(key);
        }
        else {
            physicallyPressedModifiers.remove(key);
            suppressedPhysicalModifiers.remove(key);
        }
    }

    @Override
    public void recordEarlyReleaseForQueuedPress(Key key) {
        for (SendInputMove sendInputMove : sendInputQueue) {
            if (sendInputMove.move instanceof ResolvedKeyMacroMove keyMove &&
                keyMove.press() && keyMove.key().equals(key) &&
                keyMove.destination() == MacroMoveDestination.OS) {
                earlyReleasedQueuedKeys.add(key);
                return;
            }
        }
    }

    /** Re-pressing the key means it is held after all, so the queued press stands. */
    @Override
    public void clearEarlyReleaseForQueuedPress(Key key) {
        earlyReleasedQueuedKeys.remove(key);
    }

    @Override
    public void update(double delta) {
        repeatStartedDuringCurrentTick = false;
        for (SendInputMove sendInputMove : sendInputQueue)
            send(sendInputMove);
        sendInputQueue.clear();
        if (pressedKeyToRepeat == null)
            return;
        durationUntilNextKeyPressRepeat -= delta;
        if (durationUntilNextKeyPressRepeat <= 0) {
            send(new SendInputMove(new ResolvedKeyMacroMove(pressedKeyToRepeat, true,
                    MacroMoveDestination.OS), true));
            durationUntilNextKeyPressRepeat = keyRepeatInterval;
        }
    }

    private void send(SendInputMove sendInputMove) {
        if (sendInputMove.move instanceof StringMacroMove stringMove) {
            type(stringMove.string());
            return;
        }
        ResolvedKeyMacroMove move = (ResolvedKeyMacroMove) sendInputMove.move;
        if (!send(move.key(), move.press()))
            return;
        // The user released the key while its press was still queued, so send the release
        // too: the key is tapped instead of left held down, and nothing repeats it.
        if (move.press() && earlyReleasedQueuedKeys.remove(move.key())) {
            send(move.key(), false);
            return;
        }
        if (sendInputMove.startRepeat && move.press()) {
            pressedKeyToRepeat = move.key();
            durationUntilNextKeyPressRepeat = keyRepeatDelay;
            repeatStartedDuringCurrentTick = true;
        }
        else if (!move.press() && move.key().equals(pressedKeyToRepeat))
            pressedKeyToRepeat = null;
    }

    /**
     * The virtual keyboard carries HID usages, which have no character, so typed text
     * goes out as Unicode Core Graphics events instead.
     */
    private void type(String string) {
        logger.trace("Typing " + string);
        for (int i = 0; i < string.length(); i++) {
            char[] characters = { string.charAt(i) };
            post(characters, true);
            post(characters, false);
        }
    }

    private void post(char[] characters, boolean press) {
        Pointer event = CoreGraphics.INSTANCE.CGEventCreateKeyboardEvent(null, (short) 0,
                press);
        CoreGraphics.INSTANCE.CGEventKeyboardSetUnicodeString(event, characters.length,
                characters);
        applySuppressedModifierFlags(event);
        CoreGraphics.INSTANCE.CGEventSetIntegerValueField(event,
                CoreGraphics.eventSourceUserData,
                MacosKeyboardEventTap.mousemasterEventMarker);
        CoreGraphics.INSTANCE.CGEventPost(CoreGraphics.hidEventTap, event);
        CoreFoundation.INSTANCE.CFRelease(event);
    }

    /** False when no event was sent, so nothing is left held that could repeat. */
    public boolean send(Key key, boolean press) {
        Integer virtualKey = MacosVirtualKey.virtualKeyFromKey(key, activeKeyboardLayout);
        if (virtualKey == null) {
            logger.debug("Unable to map key " + key + " to a macOS virtual key using " +
                         activeKeyboardLayout);
            return false;
        }
        if (MacosVirtualKey.isModifier(key)) {
            boolean physicallyPressed = physicallyPressedModifiers.contains(key);
            if (!press && physicallyPressed) {
                suppressedPhysicalModifiers.add(key);
                return true;
            }
            if (press && physicallyPressed && suppressedPhysicalModifiers.remove(key))
                return true;
        }
        Pointer event = CoreGraphics.INSTANCE.CGEventCreateKeyboardEvent(null,
                virtualKey.shortValue(), press);
        if (event == null) {
            logger.debug("Unable to create " + (press ? "+" : "-") + key);
            return false;
        }
        applySuppressedModifierFlags(event);
        CoreGraphics.INSTANCE.CGEventSetIntegerValueField(event,
                CoreGraphics.eventSourceUserData,
                MacosKeyboardEventTap.mousemasterEventMarker);
        CoreGraphics.INSTANCE.CGEventPost(CoreGraphics.hidEventTap, event);
        CoreFoundation.INSTANCE.CFRelease(event);
        return true;
    }

    private void applySuppressedModifierFlags(Pointer event) {
        long flags = CoreGraphics.INSTANCE.CGEventGetFlags(event);
        for (Key modifier : suppressedPhysicalModifiers)
            flags = MacosVirtualKey.flagsWithoutModifier(modifier, flags);
        CoreGraphics.INSTANCE.CGEventSetFlags(event, flags);
    }

}
