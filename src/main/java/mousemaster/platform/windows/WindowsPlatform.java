package mousemaster.platform.windows;

import mousemaster.*;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.*;
import mousemaster.platform.ActiveAppFinder;
import mousemaster.platform.Console;
import mousemaster.KeyRegurgitator;

import mousemaster.platform.KeyboardController;
import mousemaster.platform.Overlay;
import mousemaster.platform.UiAutomation;
import mousemaster.platform.Screens;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public class WindowsPlatform implements Platform {

    private static final Logger logger = LoggerFactory.getLogger(WindowsPlatform.class);
    private static final int HIGH_PRIORITY_CLASS = 0x00000080;
    private static final int THREAD_PRIORITY_HIGHEST = 2;
    private static final int WM_SETTINGCHANGE = 0x001A;
    private static final int WM_DISPLAYCHANGE = 0x007E;
    private static final int WM_DPICHANGED = 0x02E0;
    private static final int QS_ALLINPUT = 0x04FF;
    private static final int MWMO_INPUTAVAILABLE = 0x0004;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int WM_RUN_INPUT_STATE_UPDATE = 0x8000 + 0x4D;
    private static final int MAX_INPUT_STATE_UPDATES_PER_WAKE = 8;
    private static final long INPUT_STATE_UPDATE_WAIT_MILLIS = 50L;
    private static final long INPUT_STATE_DELAY_LOG_INTERVAL_NANOS =
            Duration.ofSeconds(30).toNanos();
    private static final long NO_MOUSE_POSITION = Long.MIN_VALUE;
    private static final long SLOW_KEYBOARD_HOOK_NANOS = 50_000_000L;
    private static final long INJECTED_UNHANDLED_KEY_TIMEOUT_NANOS = 2_000_000_000L;

    private final boolean keyRegurgitationEnabled;
    private final boolean ignoreInjectedEvents;
    private final Thread uiThread = Thread.currentThread();
    private final WindowsKeyboardController keyboard = new WindowsKeyboardController();
    private final WindowsMouseController mouse = new WindowsMouseController(this::mousePositionSet);
    private final Screens screens = new WindowsScreens();
    private Thread keyboardHookThread;
    private final ThreadLocal<Boolean> updatingInputState =
            ThreadLocal.withInitial(() -> false);
    private final WindowsOverlay overlay =
            new WindowsOverlay(mouse, () -> Thread.currentThread().equals(uiThread) &&
                    !updatingInputState.get());
    private final UiAutomation uiAutomation = new WindowsUiAutomation();
    private final ActiveAppFinder activeAppFinder = new WindowsActiveAppFinder();
    private final Console console = new WindowsConsole();
    private final KeyRegurgitator keyRegurgitator = new KeyRegurgitator(keyboard);
    private final WindowsClock clock = new WindowsClock();

    private MouseManager mouseManager;
    private KeyboardManager keyboardManager;
    private List<MousePositionListener> mousePositionListeners;
    private ModeMap modeMap;
    private ZoomManager zoomManager;
    private RuntimeMacroManager runtimeMacroManager;
    private volatile LeftButtonPressListener leftButtonPressListener =
            LeftButtonPressListener.NOOP;
    private final Map<Key, AtomicReference<Double>> currentlyPressedNotEatenKeys = new HashMap<>();
    private WinUser.HHOOK keyboardHook;
    private WinUser.HHOOK mouseHook;
    private volatile int keyboardHookThreadId;
    private final Queue<FutureTask<Void>> inputStateUpdates =
            new ConcurrentLinkedQueue<>();
    private final AtomicLong latestMousePosition = new AtomicLong(NO_MOUSE_POSITION);
    private final AtomicLong pendingSlowKeyboardHookNanos = new AtomicLong();
    private final AtomicLong nextInputStateDelayLogNanos = new AtomicLong();
    private WinDef.POINT lastMousePosition;
    /**
     * Keep a reference of the Windows callback.
     * Without these references, they seem to be garbage collected and are not called
     * anymore after about 30 minutes.
     */
    private WinUser.LowLevelMouseProc mouseHookCallback;
    private WinUser.LowLevelKeyboardProc keyboardHookCallback;
    private WinNT.HANDLE singleInstanceMutex;
    private final WinUser.MSG msg = new WinUser.MSG();
    private final Object lifecycleLock = new Object();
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
    private final Map<Key, Long> injectedUnhandledKeys = new HashMap<>();
    private Mode currentMode;
    private double stuckKeyCheckTimer;
    private ExtendedKernel32.PhandlerRoutine consoleCtrlHandler;
    private volatile boolean killProcessRequested;
    private final boolean startedWithAConsole =
            Kernel32.INSTANCE.GetConsoleWindow() != null;
    private double consoleCheckTimer;

    public WindowsPlatform(boolean multipleInstancesAllowed, boolean keyRegurgitationEnabled,
                           boolean ignoreInjectedEvents) {
        this.keyRegurgitationEnabled = keyRegurgitationEnabled;
        this.ignoreInjectedEvents = ignoreInjectedEvents;
        WindowsUiAccess.checkAndTryToGetUiAccess(); // Done before acquiring the single instance mutex.
        if (!multipleInstancesAllowed && !acquireSingleInstanceMutex())
            throw new IllegalStateException("Another instance is already running");
        setDpiAwareness();
        configureLatencyPriority();
        // Set timer resolution to 1ms so Thread.sleep(1) actually sleeps ~1ms
        // instead of the default ~15.6ms. The JVM does this internally, but
        // GraalVM native image does not.
        Winmm.INSTANCE.timeBeginPeriod(1);
        WindowsMouseController.preWarmInputWorkers();
    }

    @Override
    public void update(double delta) {
        if (killProcessRequested)
            killProcess(0);
        long slowKeyboardHookNanos = pendingSlowKeyboardHookNanos.getAndSet(0);
        if (slowKeyboardHookNanos != 0)
            // Console/file I/O must not extend the low-level hook callback.
            logger.warn("Keyboard hook callback took " +
                        slowKeyboardHookNanos / 1_000_000 + "ms");
        killProcessIfConsoleIsGone(delta);
        overlay.setWaitForZoomBeforeRepainting(false);
        runInputStateUpdate(() -> {
            keyboard.update(delta);
            recoverStaleInjectedUnhandledKeys();
            sanityCheckCurrentlyPressedKeys(delta);
        });
        enforceWindowsTopmostTimer -= delta;
        // Every 200ms, but not during an animation: SetWindowPos would cost it a frame.
        if (enforceWindowsTopmostTimer < 0 && !overlay.hintTransitionAnimating() &&
            !zoomManager.animating()) {
            enforceWindowsTopmostTimer = 0.2;
            overlay.setTopmost();
        }
        overlay.update(delta);
    }

    @Override
    public void runInputStateUpdate(Runnable update) {
        if (keyboardHookThread == null ||
            Thread.currentThread().equals(keyboardHookThread)) {
            runInputStateUpdateDirect(update);
            return;
        }
        FutureTask<Void> task = new FutureTask<>(() -> {
            runInputStateUpdateDirect(update);
            return null;
        });
        postInputStateUpdate(task);
        awaitInputStateUpdate(task);
    }

    @Override
    public void deferInputStateUpdate(Runnable update) {
        if (keyboardHookThread == null ||
            Thread.currentThread().equals(keyboardHookThread)) {
            runInputStateUpdateDirect(update);
            return;
        }
        FutureTask<Void> task = new FutureTask<>(() -> {
            try {
                runInputStateUpdateDirect(update);
            }
            catch (Throwable error) {
                logger.error("Deferred input state update failed", error);
            }
            return null;
        });
        postInputStateUpdate(task);
    }

    private void postInputStateUpdate(FutureTask<Void> task) {
        inputStateUpdates.add(task);
        if (!wakeInputStateThread()) {
            inputStateUpdates.remove(task);
            throw new IllegalStateException("Unable to post input state update " +
                                            Native.getLastError());
        }
    }

    private boolean wakeInputStateThread() {
        return ExtendedUser32.INSTANCE.PostThreadMessage(keyboardHookThreadId,
                WM_RUN_INPUT_STATE_UPDATE, new WinDef.WPARAM(),
                new WinDef.LPARAM()) != 0;
    }

    private void awaitInputStateUpdate(FutureTask<Void> task) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                task.get(INPUT_STATE_UPDATE_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                return;
            }
            catch (TimeoutException e) {
                if (attempt == 0) {
                    wakeInputStateThread();
                    continue;
                }
                task.cancel(false);
                inputStateUpdates.remove(task);
                logDelayedInputStateUpdate();
                return;
            }
            catch (CancellationException e) {
                if (!shutdown)
                    throw new IllegalStateException("Input state update was cancelled", e);
                return;
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for input state update", e);
            }
            catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException runtimeException)
                    throw runtimeException;
                if (e.getCause() instanceof Error error)
                    throw error;
                throw new IllegalStateException("Input state update failed", e.getCause());
            }
        }
    }

    private void logDelayedInputStateUpdate() {
        long now = System.nanoTime();
        long nextLog = nextInputStateDelayLogNanos.get();
        if (now < nextLog ||
            !nextInputStateDelayLogNanos.compareAndSet(nextLog,
                    now + INPUT_STATE_DELAY_LOG_INTERVAL_NANOS))
            return;
        logger.warn("Input state update was delayed for " +
                    (2 * INPUT_STATE_UPDATE_WAIT_MILLIS) +
                    "ms; dropped it to keep the main loop responsive");
    }

    private void runInputStateUpdateDirect(Runnable update) {
        boolean alreadyUpdating = updatingInputState.get();
        updatingInputState.set(true);
        try {
            update.run();
        }
        finally {
            updatingInputState.set(alreadyUpdating);
        }
    }

    @Override
    public void pumpEvents() {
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
        pumpEvents();
        long encodedMousePosition = latestMousePosition.getAndSet(NO_MOUSE_POSITION);
        WinDef.POINT mousePosition = encodedMousePosition == NO_MOUSE_POSITION ? null :
                decodeMousePosition(encodedMousePosition);
        if (mousePosition == null)
            mousePosition = mouse.tryFindMousePosition();
        if (mousePosition != null &&
            (lastMousePosition == null || mousePosition.x != lastMousePosition.x ||
             mousePosition.y != lastMousePosition.y)) {
            lastMousePosition = mousePosition;
            overlay.mouseMoved(mousePosition);
            WinDef.POINT listenerPosition = mousePosition;
            runInputStateUpdate(() -> {
                for (MousePositionListener listener : mousePositionListeners)
                    listener.mouseMoved(listenerPosition.x, listenerPosition.y);
            });
        }
        else if (lastMousePosition != null) {
            // Mouse position hasn't changed, but the cursor shape may have changed
            // (e.g., arrow to hand after keyboard-driven movement stopped).
            // Reposition the indicator with the updated cursor visual center.
            overlay.mouseMoved(lastMousePosition);
        }
        pumpEvents();
        // A hint transition's and a zoom animation's frames are painted once per iteration,
        // so this sleep is what their first frame waits on.
        long sleepMillis =
                overlay.hintTransitionAnimating() || zoomManager.animating() ? 1 : 10;
        long deadline = System.nanoTime() + sleepMillis * 1_000_000L;
        while (true) {
            pumpEvents();
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0)
                break;
            int remainingMillis = (int) Math.max(1,
                    (remainingNanos + 999_999L) / 1_000_000L);
            int waitResult = ExtendedUser32.INSTANCE.MsgWaitForMultipleObjectsEx(
                    0, null, remainingMillis, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
            if (waitResult == WAIT_TIMEOUT)
                break;
            pumpEvents();
            break;
        }
    }

    @Override
    public void reset(MouseManager mouseManager, KeyboardManager keyboardManager,
                      ModeMap newModeMap,
                      ZoomManager zoomManager,
                      List<MousePositionListener> mousePositionListeners,
                      KeyboardLayout activeKeyboardLayout,
                      InputCaptureConfiguration inputCapture) {
        ModeMap oldModeMap = this.modeMap;
        Set<HintMeshConfiguration> oldHintMeshConfigurations = new HashSet<>();
        if (oldModeMap != null) {
            oldModeMap.modes()
                      .stream()
                      .map(Mode::hintMesh)
                      .forEach(oldHintMeshConfigurations::add);
        }
        this.mouseManager = mouseManager;
        this.keyboardManager = keyboardManager;
        this.zoomManager = zoomManager;
        this.mousePositionListeners = mousePositionListeners;
        if (keyboard.activeKeyboardLayout != null &&
            !keyboard.activeKeyboardLayout.equals(activeKeyboardLayout)) {
            keyboardManager.reset();
            keyboard.reset();
        }
        keyboard.activeKeyboardLayout = activeKeyboardLayout;
        Set<HintMeshConfiguration> newHintMeshConfigurations = new HashSet<>();
        for (Mode mode : newModeMap.modes()) {
            newHintMeshConfigurations.add(mode.hintMesh());
        }
        if (oldModeMap != null) {
            logger.debug("Flushing overlay cache because the configuration was reloaded");
            overlay.flushCache();
        }
        if (!newHintMeshConfigurations.equals(oldHintMeshConfigurations))
            overlay.preWarmFontsAndWindows(newHintMeshConfigurations);
        this.modeMap = newModeMap;
        WinDef.POINT mousePosition = mouse.findMousePosition();
        mousePositionListeners.forEach(
                mousePositionListener -> mousePositionListener.mouseMoved(mousePosition.x,
                        mousePosition.y));
        overlay.setMessagePump(this::pumpEvents);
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
        installKeyboardHook();
        // Run mouse hook in a separate thread to avoid lags:
        // https://www.linkedin.com/pulse/windows-mouse-hook-lagging-simone-galleni
        // https://stackoverflow.com/a/52201983
        Thread mouseHookThread = new Thread(this::mouseHook);
        mouseHookThread.setName("mouse-hook");
        mouseHookThread.setPriority(Thread.MAX_PRIORITY);
        mouseHookThread.start();
        addConsoleCtrlHandler();
        addJvmShutdownHook();
    }

    private void installKeyboardHook() {
        CountDownLatch installed = new CountDownLatch(1);
        AtomicReference<RuntimeException> installFailure = new AtomicReference<>();
        keyboardHookThread = new Thread(() -> {
            try {
                configureCurrentThreadPriority();
                keyboardHookThreadId = ExtendedKernel32.INSTANCE.GetCurrentThreadId();
                // Force creation of this thread's message queue before the main thread
                // is allowed to call PostThreadMessage.
                User32.INSTANCE.PeekMessage(new WinUser.MSG(), null, 0, 0, 0);
                WinDef.HMODULE hMod = Kernel32.INSTANCE.GetModuleHandle(null);
                keyboardHookCallback = WindowsPlatform.this::keyboardHookCallback;
                keyboardHook = User32.INSTANCE.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL,
                        keyboardHookCallback, hMod, 0);
                if (keyboardHook == null)
                    throw new IllegalStateException(
                            "Unable to install keyboard hook " + Native.getLastError());
                logger.trace("Installed keyboard hook successfully");
            }
            catch (RuntimeException e) {
                installFailure.set(e);
                return;
            }
            finally {
                installed.countDown();
            }
            WinUser.MSG hookMessage = new WinUser.MSG();
            while (User32.INSTANCE.GetMessage(hookMessage, null, 0, 0) > 0) {
                if (hookMessage.message == WM_RUN_INPUT_STATE_UPDATE) {
                    // Usually there is one task per message. A bounded drain also
                    // recovers a task if Windows failed to wake us for an earlier post.
                    for (int taskCount = 0;
                         taskCount < MAX_INPUT_STATE_UPDATES_PER_WAKE;
                         taskCount++) {
                        FutureTask<Void> task = inputStateUpdates.poll();
                        if (task == null)
                            break;
                        task.run();
                    }
                    continue;
                }
                User32.INSTANCE.TranslateMessage(hookMessage);
                User32.INSTANCE.DispatchMessage(hookMessage);
            }
        }, "keyboard-hook");
        keyboardHookThread.setPriority(Thread.MAX_PRIORITY);
        keyboardHookThread.start();
        try {
            if (!installed.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("Timed out installing keyboard hook");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while installing keyboard hook", e);
        }
        if (installFailure.get() != null)
            throw installFailure.get();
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

    @Override
    public void setRuntimeMacroManager(RuntimeMacroManager runtimeMacroManager) {
        this.runtimeMacroManager = runtimeMacroManager;
    }

    @Override
    public void setLeftButtonPressListener(LeftButtonPressListener listener) {
        leftButtonPressListener = listener;
    }

    @Override
    public void replayRuntimeMacroInput(RuntimeMacroManager.Input input) {
        runInputStateUpdate(() -> {
            switch (input) {
                case RuntimeMacroManager.KeyInput(Key key, boolean press) -> {
                    KeyEvent event = press ? new PressKeyEvent(clock.now(), key) :
                            new ReleaseKeyEvent(clock.now(), key);
                    if (!processKeyEvent(event, 0, false))
                        keyboard.sendInputMoves(List.of(new ResolvedKeyMacroMove(key, press,
                                MacroMoveDestination.OS)), false);
                }
                case RuntimeMacroManager.MouseButtonInput(
                        RuntimeMacroManager.MouseButton button, boolean press) -> {
                    switch (button) {
                        case LEFT -> {
                            if (press) mouse.pressLeft(); else mouse.releaseLeft();
                        }
                        case MIDDLE -> {
                            if (press) mouse.pressMiddle(); else mouse.releaseMiddle();
                        }
                        case RIGHT -> {
                            if (press) mouse.pressRight(); else mouse.releaseRight();
                        }
                    }
                }
                case RuntimeMacroManager.MouseWheelInput(boolean horizontal, int delta) -> {
                    if (horizontal)
                        mouse.wheelHorizontallyBy(delta > 0, Math.abs(delta));
                    else
                        mouse.wheelVerticallyBy(delta < 0, Math.abs(delta));
                }
                case RuntimeMacroManager.MouseMoveInput(int x, int y) ->
                        mouseManager.moveTo(x, y);
            }
        });
    }

    private static void configureLatencyPriority() {
        Thread.currentThread().setPriority(Thread.MAX_PRIORITY);
        if (!ExtendedKernel32.INSTANCE.SetPriorityClass(
                ExtendedKernel32.INSTANCE.GetCurrentProcess(),
                HIGH_PRIORITY_CLASS))
            logger.warn("Unable to raise Mousemaster process priority");
        configureCurrentThreadPriority();
    }

    private static void configureCurrentThreadPriority() {
        if (!ExtendedKernel32.INSTANCE.SetThreadPriority(
                ExtendedKernel32.INSTANCE.GetCurrentThread(),
                THREAD_PRIORITY_HIGHEST))
            logger.warn("Unable to raise Mousemaster input thread priority");
    }

    private void addJvmShutdownHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));
    }

    /**
     * Closing the console window (alt+f4), Ctrl+C, and a logoff all terminate the process
     * through Qt's and the CRT's teardown, which runs on the thread that received the event.
     * Qt then destroys its objects off the main thread ("QObject::killTimer: Timers cannot be
     * stopped from another thread") and can wait on a lock the terminated main thread held,
     * until Windows kills the process seconds later. So we shut down (SetSystemCursor also
     * outlives the process) and kill the process ourselves, before that teardown starts.
     */
    private void addConsoleCtrlHandler() {
        consoleCtrlHandler = this::consoleCtrlEvent;
        boolean registered =
                ExtendedKernel32.INSTANCE.SetConsoleCtrlHandler(consoleCtrlHandler, true);
        if (registered)
            logger.trace("Registered console control handler");
        else
            logger.warn("Unable to register the console control handler (error " +
                        Native.getLastError() + ")");
    }

    private boolean consoleCtrlEvent(int dwCtrlType) {
        logger.debug("Received console control event " + dwCtrlType);
        // The main thread does the killing: SPI_SETCURSORS (cursor restore) from this
        // OS-created thread is unreliable. The process normally dies during the wait below.
        killProcessRequested = true;
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (System.nanoTime() < deadlineNanos) {
            try {
                Thread.sleep(5);
            }
            catch (InterruptedException e) {
                break;
            }
        }
        logger.warn("Main thread is not responding, killing the process from the console control handler");
        killProcess(0);
        return false; // Only reached if TerminateProcess failed: let the default handler proceed.
    }

    private void killProcessIfConsoleIsGone(double delta) {
        if (!startedWithAConsole)
            return;
        consoleCheckTimer -= delta;
        if (consoleCheckTimer > 0)
            return;
        consoleCheckTimer = 1;
        if (Kernel32.INSTANCE.GetConsoleWindow() != null)
            return;
        logger.info("Killing the process because its console is gone");
        killProcess(0);
    }

    private static volatile boolean shutdown = false;

    @Override
    public void killProcess(int exitCode) {
        shutdown();
        Kernel32.INSTANCE.TerminateProcess(Kernel32.INSTANCE.GetCurrentProcess(), exitCode);
    }

    @Override
    public void shutdown() {
        synchronized (lifecycleLock) {
            if (shutdown)
                return;
            shutdown = true;
        }
        mouse.showCursor(); // Just in case we are shutting down while cursor is hidden.
        boolean keyboardHookUnhooked =
                User32.INSTANCE.UnhookWindowsHookEx(keyboardHook);
        boolean mouseHookUnhooked = User32.INSTANCE.UnhookWindowsHookEx(mouseHook);
        for (FutureTask<Void> task; (task = inputStateUpdates.poll()) != null;)
            task.cancel(false);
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
    public Clock clock() {
        return clock;
    }

    @Override
    public KeyboardLayout activeKeyboardLayout() {
        return WindowsVirtualKey.activeKeyboardLayout();
    }

    @Override
    public KeyboardController keyboard() {
        return keyboard;
    }

    @Override
    public mousemaster.platform.MouseController mouse() {
        return mouse;
    }

    @Override
    public Screens screens() {
        return screens;
    }

    @Override
    public Overlay overlay() {
        return overlay;
    }

    @Override
    public UiAutomation uiAutomation() {
        return uiAutomation;
    }

    @Override
    public ActiveAppFinder activeAppFinder() {
        return activeAppFinder;
    }

    @Override
    public Console console() {
        return console;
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
        for (AtomicReference<Double> pressDuration : currentlyPressedNotEatenKeys.values())
            pressDuration.set(pressDuration.get() + delta);
        Set<Key> keysThatDoNotSeemToBePressedAnymore = new HashSet<>();
        for (Map.Entry<Key, AtomicReference<Double>> entry : currentlyPressedNotEatenKeys.entrySet()) {
            Key key = entry.getKey();
            AtomicReference<Double> pressDuration = entry.getValue();
            if (pressDuration.get() < 10)
                continue;
            WindowsVirtualKey windowsVirtualKey =
                    WindowsVirtualKey.windowsVirtualKeyFromKey(key,
                            keyboard.activeKeyboardLayout);
            if (windowsVirtualKey == null) {
                // Can be null if key was added to currentlyPressedNotEatenKeys
                // then the layout changed. The following crash has happened:
                // java.lang.IllegalStateException: Unable to map key 0 to a Windows virtual key
                //	at mousemaster.WindowsVirtualKey.windowsVirtualKeyFromKey(WindowsVirtualKey.java:487)
                //	at mousemaster.WindowsPlatform.sanityCheckCurrentlyPressedKeys(WindowsPlatform.java:255)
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
                    pressDuration.set(0d);
            }
        }
        if (!keysThatDoNotSeemToBePressedAnymore.isEmpty()) {
            logger.info(
                    "Resetting KeyboardManager and MouseController because the following currentlyPressedKeys are not pressed anymore according to GetAsyncKeyState: " +
                    keysThatDoNotSeemToBePressedAnymore);
            currentlyPressedNotEatenKeys.clear();
            keyboardManager.reset();
            mouseManager.reset();
        }
        stuckKeyCheckTimer += delta;
        if (stuckKeyCheckTimer >= 1) {
            stuckKeyCheckTimer = 0;
            KeyboardLayout layout = keyboard.activeKeyboardLayout;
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
                    keyboard.sendInputKeyRelease(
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
        long callbackStartNanos = System.nanoTime();
        clock.setLastKeyboardHookEventRelativeTimeMillis(info.time);
        boolean alreadyUpdating = updatingInputState.get();
        updatingInputState.set(true);
        try {
            return keyboardHookCallbackLocked(nCode, wParam, info);
        }
        finally {
            updatingInputState.set(alreadyUpdating);
            clock.keyboardHookEventHandled();
            long durationNanos = System.nanoTime() - callbackStartNanos;
            if (durationNanos >= SLOW_KEYBOARD_HOOK_NANOS)
                pendingSlowKeyboardHookNanos.set(durationNanos);
        }
    }

    private WinDef.LRESULT keyboardHookCallbackLocked(int nCode,
                                                       WinDef.WPARAM wParam,
                                                       WinUser.KBDLLHOOKSTRUCT info) {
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
                    logger.trace("Reentrant keyboard hook callback, skipping KeyboardManager: " +
                                keyEventString(info, wParamString(wParam), keyEvent, injected, altgrLeftctrl));
                    keyboard.keyboardHookCallback(info, wParam, null,
                            keyEvent, injected, altgrLeftctrl);
                    if (injected && keyEvent != null) {
                        if (keyboard.shouldSuppressExternalLeftalt(keyEvent, true)) {
                            logger.trace("Suppressing external +leftalt (reentrant)");
                            return new WinDef.LRESULT(1);
                        }
                        trackNotEatenKey(keyEvent);
                    }
                    // Queue for deferred KeyboardManager state tracking, applying the
                    // same filters as the normal path: skip injected events (already
                    // acknowledged above), skip duplicate alt, skip unmapped keys.
                    if (!injected &&
                        !(info.vkCode == WindowsVirtualKey.VK_LMENU.virtualKeyCode &&
                          (info.flags & 0b10000) == 0b10000) &&
                        keyEvent != null) {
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
                            String wParamString = wParamString(wParam);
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
                            // mousemaster's own injected events (macros, regurgitation,
                            // key repeat) are tagged with a dwExtraInfo signature. They
                            // must never be fed back into combo/macro processing,
                            // regardless of --ignore-injected-events: doing so would let
                            // a macro's output re-trigger combos and corrupt MacroPlayer's
                            // press/release bookkeeping.
                            boolean mousemasterInjected = injected &&
                                    info.dwExtraInfo != null &&
                                    info.dwExtraInfo.longValue() ==
                                    WindowsKeyboardController.MOUSEMASTER_INJECTED_EVENT_SIGNATURE;
                            logKeyEvent(info, wParamString, keyEvent, injected, altgrLeftctrl);
                            keyboard.keyboardHookCallback(info, wParam, wParamString,
                                    keyEvent, injected, altgrLeftctrl);
                            if (injected && (ignoreInjectedEvents || mousemasterInjected)) {
                                if (keyEvent != null) {
                                    if (keyboard.shouldSuppressExternalLeftalt(keyEvent, true)) {
                                        logger.trace("Suppressing external +leftalt");
                                        eaten = true;
                                    }
                                    else
                                        trackNotEatenKey(keyEvent);
                                }
                            }
                            else if (info.vkCode == WindowsVirtualKey.VK_LMENU.virtualKeyCode &&
                                (info.flags & 0b10000) == 0b10000) {
                                // 0b10000 means alt is pressed. This avoids getting two consecutive duplicate alt press,release events.
                            }
                            else {
                                if (keyEvent != null) {
                                    if (!injected && keyEvent.isPress())
                                        recoverStaleInjectedUnhandledKeys();
                                    boolean playbackBreakerEaten = runtimeMacroManager != null &&
                                            runtimeMacroManager.beforePhysicalKeyEvent(keyEvent);
                                    if (playbackBreakerEaten) {
                                        eaten = true;
                                        break;
                                    }
                                    boolean processEaten = processKeyEvent(keyEvent,
                                            info.flags, altgrLeftctrl);
                                    if (processEaten) {
                                        // Track if the real VK_RMENU press was eaten by the hook.
                                        // If it wasn't (hook timeout from slow rendering),
                                        // we must not eat the VK_RMENU release later.
                                        if (!altgrLeftctrl && keyEvent.isPress() &&
                                            keyEvent.key().equals(Key.rightalt))
                                            altgrRightaltPressEaten = true;
                                        eaten = true;
                                    }
                                    trackInjectedUnhandledKey(keyEvent, injected,
                                            mousemasterInjected, processEaten);
                                    if (runtimeMacroManager != null)
                                        runtimeMacroManager.physicalKeyEvent(keyEvent);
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
            currentlyPressedNotEatenKeys.computeIfAbsent(keyEvent.key(),
                    key -> new AtomicReference<>(0d)).set(0d);
        else
            currentlyPressedNotEatenKeys.remove(keyEvent.key());
    }

    private void trackInjectedUnhandledKey(KeyEvent keyEvent, boolean injected,
                                           boolean mousemasterInjected,
                                           boolean eventEaten) {
        if (keyEvent.isRelease()) {
            injectedUnhandledKeys.remove(keyEvent.key());
        }
        else if (injected && !mousemasterInjected && !eventEaten &&
                 keyboardManager.isPressedUnhandledKey(keyEvent.key())) {
            injectedUnhandledKeys.putIfAbsent(keyEvent.key(), System.nanoTime());
        }
    }

    private void recoverStaleInjectedUnhandledKeys() {
        if (injectedUnhandledKeys.isEmpty())
            return;
        long now = System.nanoTime();
        Set<Key> staleKeys = new HashSet<>();
        for (Map.Entry<Key, Long> entry : injectedUnhandledKeys.entrySet()) {
            Key key = entry.getKey();
            WindowsVirtualKey virtualKey = WindowsVirtualKey.windowsVirtualKeyFromKey(
                    key, keyboard.activeKeyboardLayout);
            boolean expired = now - entry.getValue() >=
                              INJECTED_UNHANDLED_KEY_TIMEOUT_NANOS;
            if (virtualKey == null || expired ||
                (User32.INSTANCE.GetAsyncKeyState(virtualKey.virtualKeyCode) & 0x8000) == 0)
                staleKeys.add(key);
        }
        for (Key staleKey : staleKeys) {
            injectedUnhandledKeys.remove(staleKey);
            currentlyPressedNotEatenKeys.remove(staleKey);
            keyboardManager.forgetPressedUnhandledKey(staleKey);
        }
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
                    WindowsVirtualKey.values.get(info.vkCode), info.scanCode, info.flags,
                    keyboard.activeKeyboardLayout);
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
            currentlyPressedNotEatenKeys.computeIfAbsent(keyEvent.key(),
                    key -> new AtomicReference<>(0d)).set(0d);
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
                    currentlyPressedNotEatenKeys.computeIfAbsent(regurgitate.key(),
                            key -> new AtomicReference<>(0d)).set(0d);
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
        return eventMustBeEaten;
    }

    private static String keyEventString(WinUser.KBDLLHOOKSTRUCT info,
                                         String wParamString, KeyEvent keyEvent,
                                         boolean injected, boolean altgrLeftctrl) {
        return keyEvent +
               ", altgrLeftctrl = " + altgrLeftctrl +
               ", injected = " + injected +
               ", dwExtraInfo = 0x" +
               (info.dwExtraInfo == null ? "0" :
                       Long.toHexString(info.dwExtraInfo.longValue())) +
               ", vkCode = 0x" + Integer.toHexString(info.vkCode) +
               " (" + WindowsVirtualKey.values.get(info.vkCode) +
               "), scanCode = 0x" + Integer.toHexString(info.scanCode) +
               ", flags = 0x" + Integer.toHexString(info.flags) + ", wParam = " +
               wParamString;
    }

    private static void logKeyEvent(WinUser.KBDLLHOOKSTRUCT info,
                                    String wParamString, KeyEvent keyEvent,
                                    boolean injected, boolean altgrLeftctrl) {
        if (logger.isTraceEnabled())
            logger.trace(
                    "Received key event: " +
                    keyEventString(info, wParamString, keyEvent, injected, altgrLeftctrl));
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
            if (wParam.intValue() == 0x0201)
                leftButtonPressListener.pressed(mousePosition.x, mousePosition.y,
                        System.nanoTime());
            boolean injected = (info.flags & ExtendedUser32.LLMHF_INJECTED) ==
                               ExtendedUser32.LLMHF_INJECTED;
            if (!injected) {
                if (runtimeMacroManager != null)
                    recordPhysicalMouseInput(wParam.intValue(), info.mouseData);
                int WM_MOUSEMOVE = 0x0200;
                if (wParam.intValue() != WM_MOUSEMOVE) {
                    // This is racy, but regurgitating from the event loop (where
                    // mousePositionQueue is consumed) is too late and a shift click
                    // cannot be done if shift is the key being eaten.
                    runInputStateUpdate(() -> {
                        if (keyboardManager.pressingKeys()) {
                            logger.info(
                                    "Regurgitating pressed keys because physical mouse buttons are being used");
                            keyboardManager.regurgitatePressedKeys();
                        }
                    });
                }
            }
        }
        return ExtendedUser32.INSTANCE.CallNextHookEx(mouseHook, nCode, wParam, info);
    }

    public void mousePositionSet(WinDef.POINT mousePosition) {
        latestMousePosition.set(encodeMousePosition(mousePosition.x,
                mousePosition.y));
    }

    private void recordPhysicalMouseInput(int message, int mouseData) {
        switch (message) {
            case 0x0201 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.LEFT, true);
            case 0x0202 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.LEFT, false);
            case 0x0207 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.MIDDLE, true);
            case 0x0208 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.MIDDLE, false);
            case 0x0204 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.RIGHT, true);
            case 0x0205 -> runtimeMacroManager.physicalMouseButton(
                    RuntimeMacroManager.MouseButton.RIGHT, false);
            case 0x020A -> runtimeMacroManager.physicalMouseWheel(false,
                    (short) ((mouseData >>> 16) & 0xFFFF));
            case 0x020E -> runtimeMacroManager.physicalMouseWheel(true,
                    (short) ((mouseData >>> 16) & 0xFFFF));
            default -> { }
        }
    }

    private static long encodeMousePosition(int x, int y) {
        return ((long) x << 32) | (y & 0xFFFF_FFFFL);
    }

    private static WinDef.POINT decodeMousePosition(long encodedPosition) {
        return new WinDef.POINT((int) (encodedPosition >> 32),
                (int) encodedPosition);
    }

    @Override
    public void modeChanged(Mode newMode) {
        // If zoom is going to change, WindowsOverlay.setZoom() will repaint the hint mesh
        // after the zoom window is initialized.
        overlay.setWaitForZoomBeforeRepainting(
                currentMode != null && !currentMode.zoom().equals(newMode.zoom()));
        currentMode = newMode;
    }

    @Override
    public void modeTimedOut() {
        // No op.
    }
}
