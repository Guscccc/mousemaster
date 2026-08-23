package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import mousemaster.KeyboardLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A conditional Quartz keyboard hook. Unlike seizing an IOHID device, returning the supplied
 * event pointer preserves the original keyboard, timestamp, flags and source for the receiving
 * application. Only events which complete an eating Mousemaster combo return null.
 */
public final class MacosKeyboardEventTap {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosKeyboardEventTap.class);
    /** Marks Core Graphics events emitted by Mousemaster so the tap passes them through. */
    public static final long mousemasterEventMarker = 0x4D4F5553454D4D4CL;

    private final Supplier<KeyboardLayout> keyboardLayout;
    private final Function<KeyEvent, Boolean> eventProcessor;
    private final Supplier<Instant> clock;
    /** A consumed press also requires consuming its repeats and matching physical release. */
    private final Set<Key> eatenPressedKeys = new HashSet<>();
    private final CoreGraphics.CGEventTapCallback callback = this::callback;
    private volatile Pointer eventTap;
    private volatile Pointer runLoop;
    private volatile Pointer runLoopSource;
    private Thread thread;

    public MacosKeyboardEventTap(Supplier<KeyboardLayout> keyboardLayout,
                                 Function<KeyEvent, Boolean> eventProcessor,
                                 Supplier<Instant> clock) {
        this.keyboardLayout = keyboardLayout;
        this.eventProcessor = eventProcessor;
        this.clock = clock;
    }

    public void start() {
        if (thread != null)
            return;
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        thread = new Thread(() -> {
            try {
                long mask = CoreGraphics.eventMaskBit(CoreGraphics.keyDown) |
                            CoreGraphics.eventMaskBit(CoreGraphics.keyUp) |
                            CoreGraphics.eventMaskBit(CoreGraphics.flagsChanged);
                eventTap = CoreGraphics.INSTANCE.CGEventTapCreate(
                        CoreGraphics.hidEventTap, CoreGraphics.headInsertEventTap,
                        CoreGraphics.eventTapOptionDefault, mask, callback, null);
                if (eventTap == null)
                    throw new IllegalStateException(
                            "Unable to create a macOS keyboard event tap. Grant Input " +
                            "Monitoring and Accessibility permission to the terminal or app.");
                runLoopSource = CoreFoundation.INSTANCE.CFMachPortCreateRunLoopSource(
                        null, eventTap, 0);
                runLoop = CoreFoundation.INSTANCE.CFRunLoopGetCurrent();
                CoreFoundation.INSTANCE.CFRunLoopAddSource(runLoop, runLoopSource,
                        CoreFoundation.commonModes);
                CoreGraphics.INSTANCE.CGEventTapEnable(eventTap, true);
                started.countDown();
                CoreFoundation.INSTANCE.CFRunLoopRun();
            }
            catch (Throwable e) {
                failure.set(e);
                started.countDown();
            }
        });
        thread.setName("macos-keyboard-event-tap");
        thread.setDaemon(true);
        thread.start();
        try {
            if (!started.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("Timed out creating the macOS keyboard event tap");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted creating the macOS keyboard event tap", e);
        }
        if (failure.get() != null)
            throw new IllegalStateException("Unable to start the macOS keyboard event tap",
                    failure.get());
    }

    private Pointer callback(Pointer proxy, int type, Pointer event, Pointer userInfo) {
        try {
            if (type == CoreGraphics.tapDisabledByTimeout ||
                type == CoreGraphics.tapDisabledByUserInput) {
                logger.warn("The macOS keyboard event tap was disabled; enabling it again");
                CoreGraphics.INSTANCE.CGEventTapEnable(eventTap, true);
                return event;
            }
            if (CoreGraphics.INSTANCE.CGEventGetIntegerValueField(event,
                    CoreGraphics.eventSourceUserData) == mousemasterEventMarker)
                return event;
            int virtualKey = (int) CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                    event, CoreGraphics.keyboardEventKeycode);
            Key key = MacosVirtualKey.keyFromVirtualKey(virtualKey, keyboardLayout.get());
            if (key == null)
                return event;

            boolean eaten;
            if (type == CoreGraphics.keyDown) {
                boolean autoRepeat = CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                        event, CoreGraphics.keyboardEventAutorepeat) != 0;
                if (autoRepeat)
                    return eatenPressedKeys.contains(key) ? null : event;
                eaten = eventProcessor.apply(new PressKeyEvent(clock.get(), key));
                if (eaten)
                    eatenPressedKeys.add(key);
            }
            else if (type == CoreGraphics.keyUp) {
                eaten = eventProcessor.apply(new ReleaseKeyEvent(clock.get(), key));
                eaten |= eatenPressedKeys.remove(key);
            }
            else if (type == CoreGraphics.flagsChanged && key.equals(Key.capslock)) {
                // Quartz exposes Caps Lock as one state-change event, rather than a down/up pair.
                // Mousemaster needs both halves internally, while macOS must receive the original
                // state-change object unchanged when the press is not consumed.
                eaten = eventProcessor.apply(new PressKeyEvent(clock.get(), key));
                eventProcessor.apply(new ReleaseKeyEvent(clock.get(), key));
            }
            else if (type == CoreGraphics.flagsChanged && MacosVirtualKey.isModifier(key)) {
                boolean press = MacosVirtualKey.modifierPressed(key,
                        CoreGraphics.INSTANCE.CGEventGetFlags(event));
                eaten = eventProcessor.apply(press ?
                        new PressKeyEvent(clock.get(), key) :
                        new ReleaseKeyEvent(clock.get(), key));
                if (press && eaten)
                    eatenPressedKeys.add(key);
                else if (!press)
                    eaten |= eatenPressedKeys.remove(key);
            }
            else {
                return event;
            }
            return eaten ? null : event;
        }
        catch (Throwable e) {
            logger.error("Unable to process a macOS keyboard event", e);
            // Failing open is essential: a Mousemaster bug must not disable the keyboard.
            return event;
        }
    }

    public void stop() {
        Pointer tap = eventTap;
        if (tap != null)
            CoreFoundation.INSTANCE.CFMachPortInvalidate(tap);
        Pointer loop = runLoop;
        if (loop != null)
            CoreFoundation.INSTANCE.CFRunLoopStop(loop);
        Thread tapThread = thread;
        if (tapThread != null && tapThread != Thread.currentThread()) {
            try {
                tapThread.join(1_000);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (runLoopSource != null) {
            CoreFoundation.INSTANCE.CFRelease(runLoopSource);
            runLoopSource = null;
        }
        if (tap != null) {
            CoreFoundation.INSTANCE.CFRelease(tap);
            eventTap = null;
        }
        runLoop = null;
        eatenPressedKeys.clear();
        thread = null;
    }
}
