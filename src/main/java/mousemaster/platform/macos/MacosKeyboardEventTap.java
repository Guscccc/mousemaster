package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import mousemaster.App;
import mousemaster.InputCaptureConfiguration;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import mousemaster.KeyboardLayout;
import mousemaster.LeftButtonPressListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Conditional Quartz keyboard taps. Ordinary keys are filtered before delivery to the foreground
 * application, unless documented relative-mouse events show that application has captured input.
 * Caps Lock alone is filtered at HID level so an eaten slow-modifier press cannot alter macOS
 * state.
 */
public final class MacosKeyboardEventTap {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosKeyboardEventTap.class);
    /** Marks Core Graphics events emitted by Mousemaster so the tap passes them through. */
    public static final long mousemasterEventMarker = 0x4D4F5553454D4D4CL;

    private final Supplier<KeyboardLayout> keyboardLayout;
    private final Function<KeyEvent, Boolean> eventProcessor;
    private final Supplier<Instant> clock;
    private final LeftButtonPressListener leftButtonPressListener;
    private final MacosInputCaptureState inputCaptureState =
            new MacosInputCaptureState();
    private final MacosKeyRouting keyRouting = new MacosKeyRouting();
    private final MacosCapsLockProcessor capsLockProcessor;
    private final MacosCapsLockMonitor capsLockMonitor;
    private volatile Set<Key> passThroughShortcutModifiers = Set.of();
    /** A consumed press also requires consuming its repeats and matching physical release. */
    private final Set<Key> eatenPressedKeys = new HashSet<>();
    private final CoreGraphics.CGEventTapCallback callback = this::callback;
    private final CoreGraphics.CGEventTapCallback capsLockCallback = this::capsLockCallback;
    private volatile Pointer eventTap;
    private volatile Pointer capsLockEventTap;
    private volatile Pointer runLoop;
    private volatile Pointer runLoopSource;
    private volatile Pointer capsLockRunLoopSource;
    private boolean capsLockMonitorWarningLogged;
    private Thread thread;

    public MacosKeyboardEventTap(Supplier<KeyboardLayout> keyboardLayout,
                                 Function<KeyEvent, Boolean> eventProcessor,
                                 Supplier<Instant> clock,
                                 LeftButtonPressListener leftButtonPressListener) {
        this.keyboardLayout = keyboardLayout;
        this.eventProcessor = eventProcessor;
        this.clock = clock;
        this.leftButtonPressListener = leftButtonPressListener;
        capsLockProcessor = new MacosCapsLockProcessor(
                eventProcessor, clock, new MacosCapsLockState(),
                inputCaptureState::captured);
        capsLockMonitor = new MacosCapsLockMonitor(capsLockProcessor::physicalEvent);
    }

    public void start() {
        if (thread != null)
            return;
        capsLockMonitor.start();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        thread = new Thread(() -> {
            try {
                long mask = eventMask();
                capsLockEventTap = CoreGraphics.INSTANCE.CGEventTapCreate(
                        CoreGraphics.hidEventTap, CoreGraphics.headInsertEventTap,
                        CoreGraphics.eventTapOptionDefault,
                        CoreGraphics.eventMaskBit(CoreGraphics.flagsChanged),
                        capsLockCallback, null);
                if (capsLockEventTap == null)
                    throw new IllegalStateException(
                            "Unable to create the macOS Caps Lock event tap. Run mousemaster " +
                            "as root and grant Input Monitoring permission.");
                eventTap = CoreGraphics.INSTANCE.CGEventTapCreate(
                        CoreGraphics.annotatedSessionEventTap,
                        CoreGraphics.headInsertEventTap,
                        CoreGraphics.eventTapOptionDefault, mask, callback, null);
                if (eventTap == null)
                    throw new IllegalStateException(
                            "Unable to create a macOS keyboard event tap. Grant Input " +
                            "Monitoring and Accessibility permission to the terminal or app.");
                runLoopSource = CoreFoundation.INSTANCE.CFMachPortCreateRunLoopSource(
                        null, eventTap, 0);
                capsLockRunLoopSource = CoreFoundation.INSTANCE.CFMachPortCreateRunLoopSource(
                        null, capsLockEventTap, 0);
                runLoop = CoreFoundation.INSTANCE.CFRunLoopGetCurrent();
                CoreFoundation.INSTANCE.CFRunLoopAddSource(runLoop, runLoopSource,
                        CoreFoundation.commonModes);
                CoreFoundation.INSTANCE.CFRunLoopAddSource(runLoop, capsLockRunLoopSource,
                        CoreFoundation.commonModes);
                CoreGraphics.INSTANCE.CGEventTapEnable(eventTap, true);
                CoreGraphics.INSTANCE.CGEventTapEnable(capsLockEventTap, true);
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
        if (failure.get() != null) {
            stop();
            throw new IllegalStateException("Unable to start the macOS keyboard event tap",
                    failure.get());
        }
    }

    private Pointer callback(Pointer proxy, int type, Pointer event, Pointer userInfo) {
        try {
            if (type == CoreGraphics.tapDisabledByTimeout ||
                type == CoreGraphics.tapDisabledByUserInput) {
                logger.warn("The macOS keyboard event tap was disabled; enabling it again");
                CoreGraphics.INSTANCE.CGEventTapEnable(eventTap, true);
                return event;
            }
            if (type == CoreGraphics.leftMouseDown) {
                CoreGraphics.CGPoint.ByValue location =
                        CoreGraphics.INSTANCE.CGEventGetLocation(event);
                leftButtonPressListener.pressed((int) Math.round(location.x),
                        (int) Math.round(location.y), System.nanoTime());
                return event;
            }
            if (CoreGraphics.INSTANCE.CGEventGetIntegerValueField(event,
                    CoreGraphics.eventSourceUserData) == mousemasterEventMarker)
                return event;
            if (mouseMove(type)) {
                CoreGraphics.CGPoint.ByValue location =
                        CoreGraphics.INSTANCE.CGEventGetLocation(event);
                long deltaX = CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                        event, CoreGraphics.mouseEventDeltaX);
                long deltaY = CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                        event, CoreGraphics.mouseEventDeltaY);
                inputCaptureState.mouseMoved(location.x, location.y, deltaX, deltaY);
                return event;
            }
            int virtualKey = (int) CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                    event, CoreGraphics.keyboardEventKeycode);
            Key key = MacosVirtualKey.keyFromVirtualKey(virtualKey, keyboardLayout.get());
            if (key == null)
                return event;
            // The earlier HID tap and physical monitor jointly provide Caps Lock down/up.
            if (key.equals(Key.capslock))
                return event;
            boolean passThroughShortcut = passThroughShortcut(key,
                    CoreGraphics.INSTANCE.CGEventGetFlags(event),
                    passThroughShortcutModifiers);

            boolean eaten;
            if (type == CoreGraphics.keyDown) {
                boolean autoRepeat = CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                        event, CoreGraphics.keyboardEventAutorepeat) != 0;
                MacosKeyRouting.Route route = autoRepeat ?
                        keyRouting.repeat(key, inputCaptureState.captured() ||
                                passThroughShortcut) :
                        keyRouting.press(key, inputCaptureState.captured() ||
                                passThroughShortcut);
                if (!autoRepeat)
                    inputCaptureState.keyPressed(key);
                if (route == MacosKeyRouting.Route.OPERATING_SYSTEM)
                    return event;
                if (autoRepeat)
                    return eatenPressedKeys.contains(key) ? null : event;
                eaten = eventProcessor.apply(new PressKeyEvent(clock.get(), key));
                if (eaten)
                    eatenPressedKeys.add(key);
            }
            else if (type == CoreGraphics.keyUp) {
                MacosKeyRouting.Route route =
                        keyRouting.release(key, inputCaptureState.captured() ||
                                passThroughShortcut);
                inputCaptureState.keyReleased(key);
                if (route == MacosKeyRouting.Route.OPERATING_SYSTEM)
                    return event;
                eaten = eventProcessor.apply(new ReleaseKeyEvent(clock.get(), key));
                eaten |= eatenPressedKeys.remove(key);
            }
            else if (type == CoreGraphics.flagsChanged && MacosVirtualKey.isModifier(key)) {
                boolean press = MacosVirtualKey.modifierPressed(key,
                        CoreGraphics.INSTANCE.CGEventGetFlags(event));
                MacosKeyRouting.Route route = press ?
                        keyRouting.press(key, inputCaptureState.captured() ||
                                passThroughShortcut) :
                        keyRouting.release(key, inputCaptureState.captured() ||
                                passThroughShortcut);
                if (press)
                    inputCaptureState.keyPressed(key);
                else
                    inputCaptureState.keyReleased(key);
                if (route == MacosKeyRouting.Route.OPERATING_SYSTEM)
                    return event;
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

    private static boolean mouseMove(int type) {
        return type == CoreGraphics.mouseMoved ||
               type == CoreGraphics.leftMouseDragged ||
               type == CoreGraphics.rightMouseDragged ||
               type == CoreGraphics.otherMouseDragged;
    }

    static long eventMask() {
        return CoreGraphics.eventMaskBit(CoreGraphics.keyDown) |
               CoreGraphics.eventMaskBit(CoreGraphics.keyUp) |
               CoreGraphics.eventMaskBit(CoreGraphics.flagsChanged) |
               CoreGraphics.eventMaskBit(CoreGraphics.leftMouseDown) |
               CoreGraphics.eventMaskBit(CoreGraphics.mouseMoved) |
               CoreGraphics.eventMaskBit(CoreGraphics.leftMouseDragged) |
               CoreGraphics.eventMaskBit(CoreGraphics.rightMouseDragged) |
               CoreGraphics.eventMaskBit(CoreGraphics.otherMouseDragged);
    }

    static boolean passThroughShortcut(Key eventKey, long eventFlags,
                                       Set<Key> modifiers) {
        if (modifiers.isEmpty() || modifiers.contains(eventKey))
            return false;
        return modifiers.stream().anyMatch(
                modifier -> MacosVirtualKey.modifierPressed(modifier, eventFlags));
    }

    void setPassThroughShortcutModifiers(Set<Key> modifiers) {
        Set<Key> copiedModifiers = Set.copyOf(modifiers);
        List<Key> invalidModifiers = copiedModifiers.stream()
                                                     .filter(key ->
                                                             !MacosVirtualKey.isModifier(key))
                                                     .toList();
        if (!invalidModifiers.isEmpty())
            throw new IllegalArgumentException(
                    "macos.pass-through-shortcut-modifiers contains non-modifier keys: " +
                    invalidModifiers);
        passThroughShortcutModifiers = copiedModifiers;
    }

    void configureInputCapture(InputCaptureConfiguration configuration, App activeApp,
                               boolean mousemasterIdle) {
        inputCaptureState.configure(configuration, activeApp, mousemasterIdle);
    }

    void activeAppChanged(App activeApp) {
        inputCaptureState.activeAppChanged(activeApp);
    }

    void mousemasterModeChanged(boolean idle) {
        inputCaptureState.mousemasterModeChanged(idle);
    }

    private Pointer capsLockCallback(Pointer proxy, int type, Pointer event,
                                     Pointer userInfo) {
        try {
            if (type == CoreGraphics.tapDisabledByTimeout ||
                type == CoreGraphics.tapDisabledByUserInput) {
                logger.warn("The macOS Caps Lock event tap was disabled; enabling it again");
                CoreGraphics.INSTANCE.CGEventTapEnable(capsLockEventTap, true);
                return event;
            }
            if (type != CoreGraphics.flagsChanged ||
                CoreGraphics.INSTANCE.CGEventGetIntegerValueField(event,
                        CoreGraphics.eventSourceUserData) == mousemasterEventMarker)
                return event;
            int virtualKey = (int) CoreGraphics.INSTANCE.CGEventGetIntegerValueField(
                    event, CoreGraphics.keyboardEventKeycode);
            Key key = MacosVirtualKey.keyFromVirtualKey(virtualKey, keyboardLayout.get());
            if (!Key.capslock.equals(key))
                return event;
            if (!capsLockMonitor.monitoringKeyboard()) {
                if (!capsLockMonitorWarningLogged) {
                    logger.warn("No physical keyboard is available to monitor Caps Lock; " +
                            "passing Caps Lock through natively");
                    capsLockMonitorWarningLogged = true;
                }
                return event;
            }
            capsLockMonitorWarningLogged = false;
            return capsLockProcessor.quartzEvent() ? null : event;
        }
        catch (Throwable e) {
            logger.error("Unable to process a macOS Caps Lock event", e);
            return event;
        }
    }

    public void stop() {
        Pointer tap = eventTap;
        Pointer capsTap = capsLockEventTap;
        if (tap != null)
            CoreFoundation.INSTANCE.CFMachPortInvalidate(tap);
        if (capsTap != null)
            CoreFoundation.INSTANCE.CFMachPortInvalidate(capsTap);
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
        if (capsLockRunLoopSource != null) {
            CoreFoundation.INSTANCE.CFRelease(capsLockRunLoopSource);
            capsLockRunLoopSource = null;
        }
        if (tap != null) {
            CoreFoundation.INSTANCE.CFRelease(tap);
            eventTap = null;
        }
        if (capsTap != null) {
            CoreFoundation.INSTANCE.CFRelease(capsTap);
            capsLockEventTap = null;
        }
        capsLockMonitor.stop();
        runLoop = null;
        eatenPressedKeys.clear();
        keyRouting.clear();
        thread = null;
    }
}
