package mousemaster;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.*;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

public class WindowsPlatform implements Platform {

    private static final Logger logger = LoggerFactory.getLogger(WindowsPlatform.class);
    private static final int ABOVE_NORMAL_PRIORITY_CLASS = 0x00008000;
    private static final int THREAD_PRIORITY_HIGHEST = 2;
    private static final int WM_SETTINGCHANGE = 0x001A;
    private static final int WM_DISPLAYCHANGE = 0x007E;
    private static final int WM_DPICHANGED = 0x02E0;
    private static final int QS_ALLINPUT = 0x04FF;
    private static final int MWMO_INPUTAVAILABLE = 0x0004;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final long ACTIVE_UPDATE_INTERVAL_NANOS = 8_000_000L;
    private static final long IDLE_UPDATE_INTERVAL_NANOS = 12_000_000L;
    private static final long NO_MOUSE_POSITION = Long.MIN_VALUE;
    private static final long CURSOR_POSITION_POLL_INTERVAL_NANOS = 100_000_000L;

    private final boolean keyRegurgitationEnabled;
    private final KeyRegurgitator keyRegurgitator = new KeyRegurgitator();
    private final WindowsClock clock = new WindowsClock();

    private MouseController mouseController;
    private KeyboardManager keyboardManager;
    private List<MousePositionListener> mousePositionListeners;
    private ModeMap modeMap;
    private final Map<Key, Long> currentlyPressedNotEatenKeys = new HashMap<>();
    private WinUser.HHOOK keyboardHook;
    private WinUser.HHOOK mouseHook;
    private final AtomicLong latestMousePosition = new AtomicLong(NO_MOUSE_POSITION);
    private WinDef.POINT lastMousePosition;
    private long nextCursorPositionPollNanos;
    private KeyEvent lastKeyEvent;
    /**
     * Keep a reference of the Windows callback.
     * Without these references, they seem to be garbage collected and are not called
     * anymore after about 30 minutes.
     */
    private WinUser.LowLevelMouseProc mouseHookCallback;
    private WinUser.LowLevelKeyboardProc keyboardHookCallback;
    private WinNT.HANDLE singleInstanceMutex;
    private final WinUser.MSG msg = new WinUser.MSG();
    private double enforceWindowsTopmostTimer;
    private boolean mustEatNextReleaseOfRightalt;
    private boolean altgrLeftctrlPressEaten;
    private boolean altgrRightaltPressEaten;
    private boolean inKeyboardHookCallback = false;

    private record ReentrantKeyEvent(KeyEvent keyEvent, int infoFlags,
                                     boolean altgrLeftctrl, boolean eaten) {
    }
    private final List<ReentrantKeyEvent> reentrantKeyEvents = new ArrayList<>();
    private Set<Key> extendedKeys = new HashSet<>();
    private final Set<Key> keysPressedInHook = new HashSet<>();
    private Mode currentMode;
    private double stuckKeyCheckTimer;

    public WindowsPlatform(boolean multipleInstancesAllowed, boolean keyRegurgitationEnabled) {
        this.keyRegurgitationEnabled = keyRegurgitationEnabled;
        WindowsMouse.windowsPlatform = this; // TODO Get rid of this.
        WindowsUiAccess.checkAndTryToGetUiAccess(); // Done before acquiring the single instance mutex.
        if (!multipleInstancesAllowed && !acquireSingleInstanceMutex())
            throw new IllegalStateException("Another instance is already running");
        setDpiAwareness();
        // Set timer resolution to 1ms so Thread.sleep(1) actually sleeps ~1ms
        // instead of the default ~15.6ms. The JVM does this internally, but
        // GraalVM native image does not.
        Winmm.INSTANCE.timeBeginPeriod(1);
        configureLatencyPriority();
        WindowsMouse.preWarmInputWorkers();
    }

    @Override
    public void update(double delta) {
        WindowsOverlay.waitForZoomBeforeRepainting = false;
        WindowsKeyboard.update(delta);
        sanityCheckCurrentlyPressedKeys(delta);
        enforceWindowsTopmostTimer -= delta;
        if (enforceWindowsTopmostTimer < 0) {
            // Every 200ms.
            enforceWindowsTopmostTimer = 0.2;
            WindowsOverlay.setTopmost();
        }
        WindowsOverlay.update(delta);
    }

    @Override
    public void windowsMessagePump() {
        while (User32.INSTANCE.PeekMessage(msg, null, 0, 0, 1)) {
            if (msg.message == WM_DISPLAYCHANGE || msg.message == WM_DPICHANGED ||
                msg.message == WM_SETTINGCHANGE)
                WindowsScreen.invalidateCache();
            User32.INSTANCE.TranslateMessage(msg);
            User32.INSTANCE.DispatchMessage(msg);
        }
    }


    @Override
    public void sleep() throws InterruptedException {
        windowsMessagePump();
        long encodedMousePosition = latestMousePosition.getAndSet(NO_MOUSE_POSITION);
        WinDef.POINT mousePosition = encodedMousePosition == NO_MOUSE_POSITION ? null :
                decodeMousePosition(encodedMousePosition);
        long now = System.nanoTime();
        boolean cursorPositionPollDue = now >= nextCursorPositionPollNanos;
        if (cursorPositionPollDue)
            nextCursorPositionPollNanos = now + CURSOR_POSITION_POLL_INTERVAL_NANOS;
        if (mousePosition == null && cursorPositionPollDue)
            mousePosition = WindowsMouse.tryFindMousePosition();
        if (mousePosition != null &&
            (lastMousePosition == null || mousePosition.x != lastMousePosition.x ||
             mousePosition.y != lastMousePosition.y)) {
            lastMousePosition = mousePosition;
            WindowsOverlay.mouseMoved(mousePosition);
            for (MousePositionListener listener : mousePositionListeners) {
                // ZoomListener can take up to 30ms.
                listener.mouseMoved(mousePosition.x, mousePosition.y);
            }
        }
        else if (lastMousePosition != null && cursorPositionPollDue) {
            // Mouse position hasn't changed, but the cursor shape may have changed
            // (e.g., arrow to hand after keyboard-driven movement stopped).
            // Reposition the indicator with the updated cursor visual center.
            WindowsOverlay.mouseMoved(lastMousePosition);
        }
        boolean inputActive = mouseController != null &&
                              (mouseController.moving() ||
                               mouseController.wheeling() ||
                               mouseController.jumping());
        long deadline = System.nanoTime() +
                        (inputActive ? ACTIVE_UPDATE_INTERVAL_NANOS :
                                IDLE_UPDATE_INTERVAL_NANOS);
        while (true) {
            windowsMessagePump();
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0)
                break;
            int remainingMillis = (int) Math.max(1,
                    (remainingNanos + 999_999L) / 1_000_000L);
            int waitResult = ExtendedUser32.INSTANCE.MsgWaitForMultipleObjectsEx(
                    0, null, remainingMillis, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
            if (waitResult == WAIT_TIMEOUT)
                break;
            windowsMessagePump();
            break;
        }
    }

    @Override
    public void reset(MouseController mouseController, KeyboardManager keyboardManager,
                      ModeMap newModeMap,
                      List<MousePositionListener> mousePositionListeners,
                      KeyboardLayout activeKeyboardLayout,
                      Runnable beforeKeyboardHookInstallation) {
        ModeMap oldModeMap = this.modeMap;
        Set<HintMeshConfiguration> oldHintMeshConfigurations = new HashSet<>();
        if (oldModeMap != null) {
            oldModeMap.modes()
                      .stream()
                      .map(Mode::hintMesh)
                      .forEach(oldHintMeshConfigurations::add);
        }
        this.mouseController = mouseController;
        this.keyboardManager = keyboardManager;
        this.mousePositionListeners = mousePositionListeners;
        if (WindowsKeyboard.activeKeyboardLayout != null &&
            !WindowsKeyboard.activeKeyboardLayout.equals(activeKeyboardLayout)) {
            keyboardManager.reset();
            WindowsKeyboard.reset();
        }
        WindowsKeyboard.activeKeyboardLayout = activeKeyboardLayout;
        Set<HintMeshConfiguration> newHintMeshConfigurations = new HashSet<>();
        for (Mode mode : newModeMap.modes()) {
            newHintMeshConfigurations.add(mode.hintMesh());
        }
        if (!newHintMeshConfigurations.equals(oldHintMeshConfigurations)) {
            if (oldModeMap != null) {
                logger.debug(
                        "Flushing overlay cache because hint mesh configurations have changed");
                WindowsOverlay.flushCache();
            }
            WindowsOverlay.preWarmFontStyles(newHintMeshConfigurations);
            WindowsOverlay.preWarmHintMeshWindows();
        }
        this.modeMap = newModeMap;
        WinDef.POINT mousePosition = WindowsMouse.findMousePosition();
        mousePositionListeners.forEach(
                mousePositionListener -> mousePositionListener.mouseMoved(mousePosition.x,
                        mousePosition.y));
        WindowsOverlay.setMessagePump(this::windowsMessagePump);
        // On first startup this runs before the keyboard hook is installed,
        // so the cold hint render cannot time out the hook. On configuration
        // reload the existing hook is already installed, but the same cache
        // refresh remains useful and occurs before normal input resumes.
        beforeKeyboardHookInstallation.run();
        if (keyboardHookCallback == null)
            installHooks();
    }

    /**
     * When running as a graalvm native image, we need to set the DPI awareness
     * (otherwise mouse coordinates are wrong on scaled displays).
     * It is recommended to do it with a manifest file instead but I am unsure
     * how to include it in the native image.
     * When running as a java app (non-native image), the DPI awareness seems to
     * already be set, and SetProcessDpiAwarenessContext() returns error code 5.
     */
    private void setDpiAwareness() {
        boolean setProcessDpiAwarenessContextResult =
                ExtendedUser32.INSTANCE.SetProcessDpiAwarenessContext(new WinNT.HANDLE(
                        Pointer.createConstant(
                                ExtendedUser32.DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)));
        int dpiAwarenessErrorCode = Kernel32.INSTANCE.GetLastError();
        if (!setProcessDpiAwarenessContextResult)
            logger.info("Unable to SetProcessDpiAwarenessContext: error code = " +
                        dpiAwarenessErrorCode);
    }

    private void installHooks() {
        WinDef.HMODULE hMod = Kernel32.INSTANCE.GetModuleHandle(null);
        keyboardHookCallback = WindowsPlatform.this::keyboardHookCallback;
        keyboardHook = User32.INSTANCE.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL,
                keyboardHookCallback, hMod, 0);
        if (keyboardHook == null)
            throw new IllegalStateException(
                    "Unable to install keyboard hook " + Native.getLastError());
        logger.trace("Installed keyboard hook successfully");
        // Run mouse hook in a separate thread to avoid lags:
        // https://www.linkedin.com/pulse/windows-mouse-hook-lagging-simone-galleni
        // https://stackoverflow.com/a/52201983
        Thread mouseHookThread = new Thread(this::mouseHook);
        mouseHookThread.setName("mouse-hook");
        mouseHookThread.setPriority(Thread.MAX_PRIORITY);
        mouseHookThread.start();
        addJvmShutdownHook();
    }

    private void mouseHook() {
        configureCurrentThreadPriority();
        WinDef.HMODULE hMod = Kernel32.INSTANCE.GetModuleHandle(null);
        mouseHookCallback = WindowsPlatform.this::mouseHookCallback;
        mouseHook = User32.INSTANCE.SetWindowsHookEx(WinUser.WH_MOUSE_LL,
                mouseHookCallback, hMod, 0);
        if (mouseHook == null)
            throw new IllegalStateException(
                    "Unable to install mouse hook " + Native.getLastError());
        logger.trace("Installed mouse hook successfully");
        WinUser.MSG msg = new WinUser.MSG();
        while (User32.INSTANCE.GetMessage(msg, null, 0, 0) > 0) {
            User32.INSTANCE.TranslateMessage(msg);
            User32.INSTANCE.DispatchMessage(msg);
        }
    }

    private void addJvmShutdownHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));
    }

    private static boolean shutdown = false;

    @Override
    public void shutdown() {
        if (shutdown)
            return;
        shutdown = true;
        WindowsMouse.showCursor(); // Just in case we are shutting down while cursor is hidden.
        boolean keyboardHookUnhooked =
                User32.INSTANCE.UnhookWindowsHookEx(keyboardHook);
        boolean mouseHookUnhooked = User32.INSTANCE.UnhookWindowsHookEx(mouseHook);
        logger.info(
                "Uninstalled Keyboard and mouse hooks " +
                (keyboardHookUnhooked && mouseHookUnhooked ? "successfully" : "unsuccessfully"));
        releaseSingleInstanceMutex();
        logger.trace("Released single instance mutex");
    }

    @Override
    public KeyRegurgitator keyRegurgitator() {
        return keyRegurgitator;
    }

    @Override
    public PlatformClock clock() {
        return clock;
    }

    @Override
    public KeyboardLayout activeKeyboardLayout() {
        return WindowsVirtualKey.activeKeyboardLayout();
    }


    /**
     * On the Windows lock screen, hit space then enter the pin. Space press is recorded by the app but the
     * corresponding release is never received. That is why we need to double-check if the key is still pressed
     * with GetAsyncKeyState.
     * Sometimes, it is the Win key (from Win + L) for which we do not receive the release event.
     * getAsyncKeyStateResult is not working the way I expected: it returns not pressed for keys pressed
     * after other keys: press left button, then move mouse: the key for press left shows as not pressed
     * according to getAsyncKeyStateResult. That is why we consider not eaten keys only.
     * The getAsyncKeyStateResult call could probably be taken out (it is useless) and replaced with
     * a simple 10s expiration time.
     */
    private void sanityCheckCurrentlyPressedKeys(double delta) {
        long now = System.nanoTime();
        if (!currentlyPressedNotEatenKeys.isEmpty()) {
            Set<Key> keysThatDoNotSeemToBePressedAnymore = new HashSet<>();
            for (Map.Entry<Key, Long> entry : currentlyPressedNotEatenKeys.entrySet()) {
                Key key = entry.getKey();
                if (now - entry.getValue() < 10_000_000_000L)
                    continue;
                WindowsVirtualKey windowsVirtualKey =
                        WindowsVirtualKey.windowsVirtualKeyFromKey(key,
                                WindowsKeyboard.activeKeyboardLayout);
                if (windowsVirtualKey == null) {
                    keysThatDoNotSeemToBePressedAnymore.add(key);
                }
                else {
                    short getAsyncKeyStateResult = User32.INSTANCE.GetAsyncKeyState(
                            windowsVirtualKey.virtualKeyCode);
                    boolean pressed = (getAsyncKeyStateResult & 0x8000) != 0;
                    if (!pressed)
                        keysThatDoNotSeemToBePressedAnymore.add(key);
                    else
                        // The key was legitimately pressed for 10s.
                        entry.setValue(now);
                }
            }
            if (!keysThatDoNotSeemToBePressedAnymore.isEmpty()) {
                logger.info(
                        "Resetting KeyboardManager and MouseController because the following currentlyPressedKeys are not pressed anymore according to GetAsyncKeyState: " +
                        keysThatDoNotSeemToBePressedAnymore);
                currentlyPressedNotEatenKeys.clear();
                keyboardManager.reset();
                mouseController.reset();
            }
        }
        stuckKeyCheckTimer += delta;
        if (stuckKeyCheckTimer >= 1) {
            stuckKeyCheckTimer = 0;
            KeyboardLayout layout = WindowsKeyboard.activeKeyboardLayout;
            for (WindowsVirtualKey virtualKey : WindowsVirtualKey.values()) {
                short state  = User32.INSTANCE.GetAsyncKeyState(virtualKey.virtualKeyCode);
                boolean pressedAccordingToOs = (state & 0x8000) != 0;
                if (!pressedAccordingToOs)
                    continue;
                Key key = layout.keyFromVirtualKey(virtualKey);
                if (key != null && keysPressedInHook.contains(key) &&
                    !currentlyPressedNotEatenKeys.containsKey(key)) {
                    if (key.equals(Key.leftctrl) &&
                        currentlyPressedNotEatenKeys.containsKey(Key.rightalt)) {
                        logger.debug("Skipping stuck leftctrl injection " +
                                     "while rightalt is held (AltGr active)");
                        continue;
                    }
                    logger.warn("Stuck key detected: " + key +
                                " is pressed according to GetAsyncKeyState" +
                                " but not in currentlyPressedNotEatenKeys" +
                                ", injecting release");
                    WindowsKeyboard.sendInputKeyRelease(
                            virtualKey.virtualKeyCode,
                            extendedKeys.contains(key));
                }
            }
        }
    }

    private boolean acquireSingleInstanceMutex() {
        singleInstanceMutex = Kernel32.INSTANCE.CreateMutex(null, true,
                "e133df8f8434f57e65f4276f6fc761ab356687b3");
        int lastError = Kernel32.INSTANCE.GetLastError();
        return lastError != 183; // ERROR_ALREADY_EXISTS
    }

    private void releaseSingleInstanceMutex() {
        Kernel32.INSTANCE.ReleaseMutex(singleInstanceMutex);
    }

    private WinDef.LRESULT keyboardHookCallback(int nCode, WinDef.WPARAM wParam,
                                                WinUser.KBDLLHOOKSTRUCT info) {
        clock.setLastKeyboardHookEventRelativeTimeMillis(info.time);
        try {
            if (nCode >= 0) {
                if (inKeyboardHookCallback) {
                    // Reentrant call: typically injected keys from regurgitation
                    // (SendInput triggers the hook synchronously).
                    // Pass through to OS, but still run WindowsKeyboard callback
                    // so injected-key acknowledgment works and userPressedKeys stays in sync.
                    boolean altgrLeftctrl = info.vkCode ==
                                            WindowsVirtualKey.VK_LCONTROL.virtualKeyCode &&
                                            info.scanCode == 0x21d;
                    KeyEvent keyEvent = buildKeyEvent(info, wParam, altgrLeftctrl);
                    boolean injected = (info.flags & ExtendedUser32.LLKHF_INJECTED) ==
                                       ExtendedUser32.LLKHF_INJECTED;
                    boolean mousemasterInjected =
                            injected && WindowsKeyboard.isMousemasterSendInput(info);
                    if (logger.isTraceEnabled())
                        logger.trace("Reentrant keyboard hook callback, skipping KeyboardManager: " +
                                    keyEventString(info, wParamString(wParam), keyEvent,
                                            injected, altgrLeftctrl));
                    WindowsKeyboard.keyboardHookCallback(info, keyEvent,
                            mousemasterInjected, altgrLeftctrl);
                    if (mousemasterInjected && keyEvent != null) {
                        if (WindowsKeyboard.shouldSuppressExternalLeftalt(keyEvent, true)) {
                            logger.trace("Suppressing external +leftalt (reentrant)");
                            return new WinDef.LRESULT(1);
                        }
                        trackNotEatenKey(keyEvent);
                    }
                    // Queue for deferred KeyboardManager state tracking, applying the
                    // same filters as the normal path: skip Mousemaster-injected
                    // events (already acknowledged above) and unmapped keys.
                    if (!mousemasterInjected && keyEvent != null) {
                        // If this is a repeat press for a key that was originally eaten,
                        // eat it here too. Otherwise CallNextHookEx would let it leak
                        // to the app (the reentrant handler cannot call processKeyEvent
                        // to decide, so we check the eaten state directly).
                        boolean eaten = keyEvent.isPress() &&
                            keysPressedInHook.contains(keyEvent.key()) &&
                            !currentlyPressedNotEatenKeys.containsKey(keyEvent.key());
                        reentrantKeyEvents.add(
                                new ReentrantKeyEvent(keyEvent, info.flags, altgrLeftctrl, eaten));
                        if (eaten) {
                            return new WinDef.LRESULT(1);
                        }
                    }
                    return ExtendedUser32.INSTANCE.CallNextHookEx(keyboardHook, nCode, wParam, info);
                }
                inKeyboardHookCallback = true;
                try {
                    boolean eaten = false;
                    switch (wParam.intValue()) {
                        case WinUser.WM_KEYUP:
                        case WinUser.WM_KEYDOWN:
                        case WinUser.WM_SYSKEYUP:
                        case WinUser.WM_SYSKEYDOWN:
                            // Pressing altgr corresponds to the following sequence
                            // vkCode = 0xa2 (VK_LCONTROL), scanCode = 0x21d, flags = 0x20, wParam = WM_SYSKEYDOWN
                            // vkCode = 0xa5 (VK_RMENU), scanCode = 0x38, flags = 0x21, wParam = WM_SYSKEYDOWN
                            // vkCode = 0xa2 (VK_LCONTROL), scanCode = 0x21d, flags = 0x80, wParam = WM_KEYUP
                            // vkCode = 0xa5 (VK_RMENU), scanCode = 0x38, flags = 0x81, wParam = WM_KEYUP
                            // Pressing leftctrl corresponds to:
                            // vkCode = 0xa2 (VK_LCONTROL), scanCode = 0x1d, flags = 0x0, wParam = WM_KEYDOWN
                            // vkCode = 0xa2 (VK_LCONTROL), scanCode = 0x1d, flags = 0x80, wParam = WM_KEYUP
                            // We ignore that leftctrl in altgr.
                            boolean altgrLeftctrl = info.vkCode ==
                                                    WindowsVirtualKey.VK_LCONTROL.virtualKeyCode &&
                                                    info.scanCode == 0x21d;
                            KeyEvent keyEvent = buildKeyEvent(info, wParam, altgrLeftctrl);
                            boolean injected = (info.flags & ExtendedUser32.LLKHF_INJECTED) == ExtendedUser32.LLKHF_INJECTED;
                            boolean mousemasterInjected =
                                    injected && WindowsKeyboard.isMousemasterSendInput(info);
                            logKeyEvent(info, wParam, keyEvent, injected, altgrLeftctrl);
                            WindowsKeyboard.keyboardHookCallback(info, keyEvent,
                                    mousemasterInjected, altgrLeftctrl);
                            if (mousemasterInjected) {
                                if (keyEvent != null) {
                                    if (WindowsKeyboard.shouldSuppressExternalLeftalt(keyEvent, true)) {
                                        logger.trace("Suppressing external +leftalt");
                                        eaten = true;
                                    }
                                    else
                                        trackNotEatenKey(keyEvent);
                                }
                            }
                            else {
                                if (keyEvent != null) {
                                    if (processKeyEvent(keyEvent, info.flags, altgrLeftctrl)) {
                                        // Track if the real VK_RMENU press was eaten by the hook.
                                        // If it wasn't (hook timeout from slow rendering),
                                        // we must not eat the VK_RMENU release later.
                                        if (!altgrLeftctrl && keyEvent.isPress() &&
                                            keyEvent.key().equals(Key.rightalt))
                                            altgrRightaltPressEaten = true;
                                        eaten = true;
                                    }
                                }
                            }
                            break;
                        default:
                            logger.debug("Received unexpected key event wParam: " + wParam.intValue());
                    }
                    // Process queued reentrant events for KeyboardManager state tracking.
                    // inKeyboardHookCallback is still true, so any hook callback
                    // triggered during replay will be queued and picked up by this loop.
                    while (!reentrantKeyEvents.isEmpty()) {
                        ReentrantKeyEvent reentrantKeyEvent = reentrantKeyEvents.remove(0);
                        if (processKeyEvent(reentrantKeyEvent.keyEvent, reentrantKeyEvent.infoFlags, reentrantKeyEvent.altgrLeftctrl)
                            && !reentrantKeyEvent.eaten)
                            logger.warn("Reentrant event would have been eaten but already passed through: " + reentrantKeyEvent.keyEvent);
                    }
                    if (eaten)
                        return new WinDef.LRESULT(1);
                    WinDef.LRESULT result =
                            ExtendedUser32.INSTANCE.CallNextHookEx(
                                    keyboardHook, nCode, wParam, info);
                    // Process reentrant events that arrived during CallNextHookEx.
                    while (!reentrantKeyEvents.isEmpty()) {
                        ReentrantKeyEvent reentrantKeyEvent = reentrantKeyEvents.remove(0);
                        if (processKeyEvent(reentrantKeyEvent.keyEvent, reentrantKeyEvent.infoFlags, reentrantKeyEvent.altgrLeftctrl)
                            && !reentrantKeyEvent.eaten)
                            logger.warn("Reentrant event would have been eaten but already passed through: " + reentrantKeyEvent.keyEvent);
                    }
                    return result;
                }
                finally {
                    inKeyboardHookCallback = false;
                }
            }
            return ExtendedUser32.INSTANCE.CallNextHookEx(keyboardHook, nCode, wParam, info);
        }
        finally {
            clock.keyboardHookEventHandled();
        }
    }

    private static String wParamString(WinDef.WPARAM wParam) {
        return switch (wParam.intValue()) {
            case WinUser.WM_KEYUP -> "WM_KEYUP";
            case WinUser.WM_KEYDOWN -> "WM_KEYDOWN";
            case WinUser.WM_SYSKEYUP -> "WM_SYSKEYUP";
            case WinUser.WM_SYSKEYDOWN -> "WM_SYSKEYDOWN";
            default -> "0x" + Integer.toHexString(wParam.intValue());
        };
    }

    private void trackNotEatenKey(KeyEvent keyEvent) {
        if (keyEvent.isPress())
            currentlyPressedNotEatenKeys.put(keyEvent.key(), System.nanoTime());
        else
            currentlyPressedNotEatenKeys.remove(keyEvent.key());
    }

    private KeyEvent buildKeyEvent(WinUser.KBDLLHOOKSTRUCT info, WinDef.WPARAM wParam,
                                   boolean altgrLeftctrl) {
        boolean release = wParam.intValue() == WinUser.WM_KEYUP ||
                          wParam.intValue() == WinUser.WM_SYSKEYUP;
        Key key;
        if (altgrLeftctrl)
            // Consider altgr's leftctrl and altgr's rightalt as the same key: Key.rightalt.
            key = Key.rightalt;
        else
            key = WindowsVirtualKey.keyFromWindowsEvent(
                    WindowsVirtualKey.values.get(info.vkCode), info.scanCode, info.flags);
        if (key == null)
            return null;
        Instant time = clock.now();
        return release ? new ReleaseKeyEvent(time, key) : new PressKeyEvent(time, key);
    }

    private boolean keyEvent(KeyEvent keyEvent, int infoFlags) {
        if (!keyEvent.isPress())
            currentlyPressedNotEatenKeys.remove(keyEvent.key());
        KeyboardManager.EatAndRegurgitates eatAndRegurgitates = keyboardManager.keyEvent(keyEvent);
        if (keyEvent.isPress() && !eatAndRegurgitates.mustBeEaten()) {
            currentlyPressedNotEatenKeys.put(keyEvent.key(), System.nanoTime());
        }
        boolean keyEventIsExtendedKey = (infoFlags & 1) == 1;
        if (keyEventIsExtendedKey)
            // The Windows callback tells us if a key is an extended key.
            // This is a simple way to keep that knowledge, which we might need later (regurgitation).
            // Another way could be to hardcode the virtual codes corresponding to extended keys.
            extendedKeys.add(keyEvent.key());
        boolean eventKeyReleasedByRegurgitation = false;
        if (keyRegurgitationEnabled && !eatAndRegurgitates.regurgitates().isEmpty()) {
            for (KeyboardManager.Regurgitate regurgitate : eatAndRegurgitates.regurgitates()) {
                if (regurgitate.alsoRelease() &&
                    regurgitate.key().equals(keyEvent.key()) && keyEvent.isRelease()) {
                    eventKeyReleasedByRegurgitation = true;
                }
                // If the following combo is defined: +leftwin-0 +e,
                // Then, when pressing leftwin + v,
                // And if non-eaten key (v) is pressed then regurgitation should not start repeating.
                boolean startRepeat = !regurgitate.alsoRelease() &&
                                      !keyEvent.isRelease() &&
                                      currentlyPressedNotEatenKeys.isEmpty();
                keyRegurgitator.regurgitate(regurgitate, startRepeat);
                if (!regurgitate.alsoRelease()) {
                    // Press-only regurgitation: the key is now visible to the OS,
                    // so track it as not-eaten for stuck-key diagnostics.
                    currentlyPressedNotEatenKeys.put(regurgitate.key(),
                            System.nanoTime());
                }
            }
        }
        // Eat the user key release if regurgitation is going to later generate a release.
        return eatAndRegurgitates.mustBeEaten() || eventKeyReleasedByRegurgitation;
    }

    /**
     * @return true if the event should be eaten.
     */
    private boolean processKeyEvent(KeyEvent keyEvent, int infoFlags, boolean altgrLeftctrl) {
        Key key = keyEvent.key();
        boolean release = keyEvent.isRelease();
        if (!release) {
            keysPressedInHook.add(key);
            if (altgrLeftctrl)
                keysPressedInHook.add(Key.leftctrl);
        }
        if (lastKeyEvent != null && lastKeyEvent.equals(keyEvent)) {
            logger.info("Key event ignored because it is equal to the last event: " + keyEvent);
            lastKeyEvent = keyEvent;
            return false;
        }
        boolean eventMustBeEaten = keyEvent(keyEvent, infoFlags);
        if (!release && altgrLeftctrl) {
            altgrLeftctrlPressEaten = eventMustBeEaten;
        }
        else if (release && altgrLeftctrl) {
            if (eventMustBeEaten && !altgrLeftctrlPressEaten) {
                // The phantom VK_LCONTROL press was not eaten, either because
                // it was not received by the hook or because it was passed
                // through (e.g. reentrant callback). Either way the OS may have
                // VK_LCONTROL pressed, so pass the release through to avoid
                // stuck ctrl.
                logger.warn("Phantom VK_LCONTROL release would be eaten but " +
                            "the press was not eaten, passing through");
                eventMustBeEaten = false;
            }
            if (eventMustBeEaten)
                mustEatNextReleaseOfRightalt = true;
            altgrLeftctrlPressEaten = false;
        }
        else if (release && key.equals(Key.rightalt) &&
                 mustEatNextReleaseOfRightalt) {
            if (altgrRightaltPressEaten) {
                eventMustBeEaten = true;
            }
            else {
                logger.warn("VK_RMENU release would be eaten but the real " +
                            "VK_RMENU press was not eaten, passing through");
            }
            mustEatNextReleaseOfRightalt = false;
            altgrRightaltPressEaten = false;
        }
        if (!eventMustBeEaten)
            lastKeyEvent = keyEvent;
        return eventMustBeEaten;
    }

    private static String keyEventString(WinUser.KBDLLHOOKSTRUCT info,
                                         String wParamString, KeyEvent keyEvent,
                                         boolean injected, boolean altgrLeftctrl) {
        return keyEvent +
               ", altgrLeftctrl = " + altgrLeftctrl +
               ", injected = " + injected +
               ", vkCode = 0x" + Integer.toHexString(info.vkCode) +
               " (" + WindowsVirtualKey.values.get(info.vkCode) +
               "), scanCode = 0x" + Integer.toHexString(info.scanCode) +
               ", flags = 0x" + Integer.toHexString(info.flags) + ", wParam = " +
               wParamString;
    }

    private static void logKeyEvent(WinUser.KBDLLHOOKSTRUCT info,
                                    WinDef.WPARAM wParam, KeyEvent keyEvent,
                                    boolean injected, boolean altgrLeftctrl) {
        if (logger.isTraceEnabled())
            logger.trace(
                    "Received key event: " +
                    keyEventString(info, wParamString(wParam), keyEvent, injected,
                            altgrLeftctrl));
    }

    /**
     * Note: this method is called from the mouse-hook thread.
     */
    private WinDef.LRESULT mouseHookCallback(int nCode, WinDef.WPARAM wParam,
                                             WinUser.MSLLHOOKSTRUCT info) {
        if (nCode >= 0) {
            WinDef.POINT mousePosition = info.pt;
            latestMousePosition.set(encodeMousePosition(mousePosition.x,
                    mousePosition.y));
            if ((info.flags & ExtendedUser32.LLMHF_INJECTED) ==
                ExtendedUser32.LLMHF_INJECTED) {
                // SendInput from another app (or from mousemaster).
            }
            else {
                int WM_MOUSEMOVE = 0x0200;
                if (wParam.intValue() != WM_MOUSEMOVE) {
                    // This is racy, but regurgitating from the event loop (where
                    // mousePositionQueue is consumed) is too late and a shift click
                    // cannot be done if shift is the key being eaten.
                    if (keyboardManager.pressingKeys()) {
                        logger.info(
                                "Regurgitating pressed keys because physical mouse buttons are being used");
                        keyboardManager.regurgitatePressedKeys();
                    }
                }
            }
        }
        return ExtendedUser32.INSTANCE.CallNextHookEx(mouseHook, nCode, wParam, info);
    }

    public void mousePositionSet(WinDef.POINT mousePosition) {
        latestMousePosition.set(encodeMousePosition(mousePosition.x,
                mousePosition.y));
    }

    private static long encodeMousePosition(int x, int y) {
        return ((long) x << 32) | (y & 0xFFFF_FFFFL);
    }

    private static WinDef.POINT decodeMousePosition(long encodedPosition) {
        return new WinDef.POINT((int) (encodedPosition >> 32),
                (int) encodedPosition);
    }

    private static void configureLatencyPriority() {
        Thread.currentThread().setPriority(Thread.MAX_PRIORITY);
        if (!ExtendedKernel32.INSTANCE.SetPriorityClass(
                ExtendedKernel32.INSTANCE.GetCurrentProcess(),
                ABOVE_NORMAL_PRIORITY_CLASS))
            logger.warn("Unable to raise Mousemaster process priority");
        configureCurrentThreadPriority();
    }

    private static void configureCurrentThreadPriority() {
        if (!ExtendedKernel32.INSTANCE.SetThreadPriority(
                ExtendedKernel32.INSTANCE.GetCurrentThread(),
                THREAD_PRIORITY_HIGHEST))
            logger.warn("Unable to raise Mousemaster input thread priority");
    }

    @Override
    public void modeChanged(Mode newMode) {
        // If zoom is going to change, WindowsOverlay.setZoom() will repaint the hint mesh
        // after the zoom window is initialized.
        WindowsOverlay.waitForZoomBeforeRepainting =
                currentMode != null && !currentMode.zoom().equals(newMode.zoom());
        currentMode = newMode;
    }

    @Override
    public void modeTimedOut() {
        // No op.
    }
}
