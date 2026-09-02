package mousemaster.platform.macos;

import mousemaster.Clock;
import mousemaster.DiagnosticLogger;
import mousemaster.Key;
import mousemaster.KeyEvent;
import mousemaster.KeyEvent.PressKeyEvent;
import mousemaster.KeyEvent.ReleaseKeyEvent;
import mousemaster.KeyRegurgitator;
import mousemaster.KeyboardLayout;
import mousemaster.LeftButtonPressListener;
import mousemaster.InputCaptureConfiguration;
import mousemaster.HintMeshConfiguration;
import mousemaster.KeyboardManager;
import mousemaster.Mode;
import mousemaster.ModeMap;
import mousemaster.MouseManager;
import mousemaster.MousePositionListener;
import mousemaster.Platform;
import mousemaster.ProcessMemorySnapshot;
import mousemaster.Point;
import mousemaster.QtManager;
import mousemaster.ResolvedKeyMacroMove;
import mousemaster.RuntimeMacroManager;
import mousemaster.RuntimeDiagnostics;
import mousemaster.ZoomManager;
import mousemaster.MacroMoveDestination;
import mousemaster.platform.ActiveAppFinder;
import mousemaster.platform.Console;
import mousemaster.platform.KeyboardController;
import mousemaster.platform.MouseController;
import mousemaster.platform.Overlay;
import mousemaster.platform.Screens;
import mousemaster.platform.UiAutomation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sun.misc.Signal;
import sun.misc.SignalHandler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class MacosPlatform implements Platform {

    private static final Logger logger = LoggerFactory.getLogger(MacosPlatform.class);

    private final MacosKeyboardController keyboard = new MacosKeyboardController();
    private final MacosMouseController mouse = new MacosMouseController();
    private final MacosScreens screens = new MacosScreens();
    private final MacosOverlay overlay = new MacosOverlay(mouse);
    private final MacosUiAutomation uiAutomation = new MacosUiAutomation();
    private final MacosActiveAppFinder activeAppFinder = new MacosActiveAppFinder();
    private final MacosConsole console = new MacosConsole();
    private final KeyRegurgitator keyRegurgitator = new KeyRegurgitator(keyboard);
    private static final Instant clockBase = Instant.now();
    private static final long clockBaseNanos = System.nanoTime();
    /** Monotonic: a wall clock correction must not change how long a key looks held. */
    private final Clock clock =
            () -> clockBase.plusNanos(System.nanoTime() - clockBaseNanos);

    private final boolean keyRegurgitationEnabled;
    private final String simulationKeyEvents;
    private final MacosKeyboardEventTap keyboardEventTap;
    private volatile LeftButtonPressListener leftButtonPressListener =
            LeftButtonPressListener.NOOP;
    /** The tap waits for the main thread to decide whether the original event is eaten. */
    private final LinkedBlockingDeque<QueuedKeyEvent> keyEventQueue =
            new LinkedBlockingDeque<>();
    private record QueuedKeyEvent(KeyEvent event, CompletableFuture<Boolean> eaten) {}
    private KeyboardManager keyboardManager;
    private RuntimeMacroManager runtimeMacroManager;
    private MouseManager mouseManager;
    private List<MousePositionListener> mousePositionListeners;
    private ModeMap modeMap;
    private ZoomManager zoomManager;
    private Point lastMousePosition;
    private boolean wasPressingPhysicalButton;
    private Thread simulationThread;
    private volatile boolean shutdown;
    private volatile boolean killProcessRequested;
    private boolean mousemasterIdle;
    private FileChannel singleInstanceChannel;
    private final MacosProcessMemory processMemory = new MacosProcessMemory();

    public MacosPlatform(boolean multipleInstancesAllowed, boolean keyRegurgitationEnabled,
                         String simulationKeyEvents) {
        this.keyRegurgitationEnabled = keyRegurgitationEnabled;
        this.simulationKeyEvents = simulationKeyEvents;
        if (!multipleInstancesAllowed && !acquireSingleInstanceLock())
            throw new IllegalStateException("Another instance is already running");
        keyboardEventTap = new MacosKeyboardEventTap(
                () -> keyboard.activeKeyboardLayout, this::keyEventFromTap, clock::now,
                (x, y, pressNanos) ->
                        leftButtonPressListener.pressed(x, y, pressNanos));
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));
        handleTerminationSignals();
    }

    /** The JVM exit sequence disposes Qt from the signal thread, under the main thread. */
    private void handleTerminationSignals() {
        SignalHandler handler = signal -> {
            killProcessRequested = true;
            // The process normally dies during this wait, so the warning below means it did not.
            for (int attempt = 0; attempt < 400; attempt++)
                sleepMillis(5);
            logger.warn("Main thread is not responding, killing the process from " + signal);
            killProcess(0);
        };
        Signal.handle(new Signal("INT"), handler);
        Signal.handle(new Signal("TERM"), handler);
    }

    @Override
    public void update(double delta) {
        keyboardEventTap.activeAppChanged(activeAppFinder.activeApp());
        if (killProcessRequested)
            killProcess(0);
        for (QueuedKeyEvent queued; (queued = keyEventQueue.poll()) != null;) {
            boolean physical = queued.eaten() != null;
            if (physical)
                RuntimeDiagnostics.inputEventDequeued();
            if (physical)
                keyboard.physicalKeyEvent(queued.event());
            if (physical && queued.eaten().isCancelled()) {
                reconcileTimedOutRelease(queued.event());
                continue;
            }
            if (physical && runtimeMacroManager != null &&
                runtimeMacroManager.beforePhysicalKeyEvent(queued.event())) {
                queued.eaten().complete(true);
                continue;
            }
            boolean eaten = keyEvent(queued.event());
            if (physical && runtimeMacroManager != null)
                runtimeMacroManager.physicalKeyEvent(queued.event());
            if (physical)
                queued.eaten().complete(eaten);
        }
        keyboard.update(delta);
        overlay.update(delta);
    }

    /**
     * A tap decision can time out while the main thread is temporarily busy. The original
     * event has already been passed to macOS at that point, so a late press must be ignored.
     * A late release is different: ignoring it would leave a previously accepted press held
     * forever inside Mousemaster (for example Caps Lock's slow modifier). Apply only the
     * internal release, without attempting to change the already completed tap decision.
     */
    private void reconcileTimedOutRelease(KeyEvent event) {
        if (keyboardManager == null ||
            !shouldReconcileTimedOutEvent(event,
                    keyboardManager.isPressed(event.key())))
            return;
        String message = "Reconciling timed-out physical release " + event +
                         " so it is not left pressed inside Mousemaster";
        logger.warn(message);
        DiagnosticLogger.log("INPUT_RELEASE_RECONCILED event=" + event +
                             " reason=decision-timeout");
        boolean consumedByMacro = runtimeMacroManager != null &&
                                  runtimeMacroManager.beforePhysicalKeyEvent(event);
        keyEvent(event);
        if (!consumedByMacro && runtimeMacroManager != null)
            runtimeMacroManager.physicalKeyEvent(event);
    }

    static boolean shouldReconcileTimedOutEvent(KeyEvent event,
                                                boolean internallyPressed) {
        return event.isRelease() && internallyPressed;
    }

    private boolean keyEvent(KeyEvent keyEvent) {
        KeyboardManager.EatAndRegurgitates eatAndRegurgitates =
                keyboardManager.keyEvent(keyEvent);
        if (keyRegurgitationEnabled) {
            for (KeyboardManager.Regurgitate regurgitate : eatAndRegurgitates.regurgitates())
                keyRegurgitator.regurgitate(regurgitate,
                        !regurgitate.alsoRelease() && !keyEvent.isRelease());
        }
        return eatAndRegurgitates.mustBeEaten();
    }

    private boolean keyEventFromTap(KeyEvent keyEvent) {
        CompletableFuture<Boolean> eaten = new CompletableFuture<>();
        RuntimeDiagnostics.inputEventQueued();
        keyEventQueue.add(new QueuedKeyEvent(keyEvent, eaten));
        try {
            return eaten.get(150, TimeUnit.MILLISECONDS);
        }
        catch (Exception e) {
            eaten.cancel(false);
            RuntimeDiagnostics.inputDecisionTimedOut();
            logger.warn("Timed out deciding whether to consume " + keyEvent +
                    "; passing the original event through");
            return false;
        }
    }

    @Override
    public void pumpEvents() {
    }

    @Override
    public ProcessMemorySnapshot processMemorySnapshot() {
        return processMemory.snapshot();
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
    public void setPassThroughShortcutModifiers(Set<Key> modifiers) {
        keyboardEventTap.setPassThroughShortcutModifiers(modifiers);
    }

    @Override
    public void replayRuntimeMacroInput(RuntimeMacroManager.Input input) {
        runInputStateUpdate(() -> {
            switch (input) {
                case RuntimeMacroManager.KeyInput(Key key, boolean press) -> {
                    KeyEvent event = press ? new PressKeyEvent(clock.now(), key) :
                            new ReleaseKeyEvent(clock.now(), key);
                    if (!keyEvent(event))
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

    @Override
    public void sleep() throws InterruptedException {
        Point mousePosition = mouse.findMousePosition();
        if (!mousePosition.equals(lastMousePosition)) {
            lastMousePosition = mousePosition;
            for (MousePositionListener listener : mousePositionListeners)
                listener.mouseMoved((int) mousePosition.x(), (int) mousePosition.y());
            overlay.mouseMoved(mousePosition);
        }
        // So that a shift click works while shift is being eaten. The Windows mouse hook
        // does this on the button event; here the button state is polled with the position.
        boolean pressingPhysicalButton = mouse.pressingPhysicalButton();
        if (pressingPhysicalButton && !wasPressingPhysicalButton &&
            keyboardManager.pressingKeys()) {
            logger.info(
                    "Regurgitating pressed keys because physical mouse buttons are being used");
            keyboardManager.regurgitatePressedKeys();
        }
        wasPressingPhysicalButton = pressingPhysicalButton;
        long sleepMillis =
                overlay.hintTransitionAnimating() || zoomManager.animating() ? 1 : 10;
        QueuedKeyEvent keyEvent = keyEventQueue.poll(sleepMillis, TimeUnit.MILLISECONDS);
        if (keyEvent != null)
            keyEventQueue.addFirst(keyEvent);
    }

    @Override
    public void reset(MouseManager mouseManager, KeyboardManager keyboardManager,
                      ModeMap newModeMap, ZoomManager zoomManager,
                      List<MousePositionListener> mousePositionListeners,
                      KeyboardLayout activeKeyboardLayout,
                      InputCaptureConfiguration inputCapture) {
        // The first call after Qt exists and before any overlay window is shown.
        MacosWindow.makeAccessoryApplication();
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
        Set<HintMeshConfiguration> oldHintMeshConfigurations = modeMap == null ? Set.of() :
                modeMap.modes().stream().map(Mode::hintMesh).collect(Collectors.toSet());
        Set<HintMeshConfiguration> newHintMeshConfigurations =
                newModeMap.modes().stream().map(Mode::hintMesh).collect(Collectors.toSet());
        if (modeMap != null) {
            logger.debug("Flushing overlay cache because the configuration was reloaded");
            overlay.flushCache();
        }
        if (!newHintMeshConfigurations.equals(oldHintMeshConfigurations))
            overlay.preWarmFontsAndWindows(newHintMeshConfigurations);
        this.modeMap = newModeMap;
        Point mousePosition = mouse.findMousePosition();
        mousePositionListeners.forEach(
                listener -> listener.mouseMoved(
                        (int) mousePosition.x(), (int) mousePosition.y()));
        overlay.setMessagePump(QtManager::processEvents);
        keyboardEventTap.configureInputCapture(inputCapture, activeAppFinder.activeApp(),
                mousemasterIdle);
        keyboardEventTap.start();
        if (simulationKeyEvents != null && simulationThread == null)
            startSimulationThread();
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A token is +key, -key, a bare key for a tap, or a number of milliseconds to wait. */
    private void startSimulationThread() {
        simulationThread = new Thread(() -> {
            for (String token : simulationKeyEvents.trim().split("\\s+")) {
                try {
                    if (token.matches("\\d+")) {
                        Thread.sleep(Integer.parseInt(token));
                        continue;
                    }
                }
                catch (InterruptedException e) {
                    return;
                }
                boolean press = !token.startsWith("-");
                boolean tap = !token.startsWith("+") && !token.startsWith("-");
                Key key = Key.ofName(tap ? token : token.substring(1));
                logger.info("Simulating " + (tap ? "" : token.substring(0, 1)) + key);
                keyEventQueue.add(new QueuedKeyEvent(
                        press ? new PressKeyEvent(clock.now(), key) :
                                new ReleaseKeyEvent(clock.now(), key), null));
                if (tap)
                    keyEventQueue.add(new QueuedKeyEvent(
                            new ReleaseKeyEvent(clock.now(), key), null));
            }
            logger.info("Finished simulating keys");
        });
        simulationThread.setName("macos-simulated-keys");
        simulationThread.setDaemon(true);
        simulationThread.start();
    }

    /** The same name Windows gives the single instance mutex. */
    private static final String singleInstanceName =
            "e133df8f8434f57e65f4276f6fc761ab356687b3";

    /** A file lock, so that the kernel drops it however the process dies. */
    private boolean acquireSingleInstanceLock() {
        try {
            singleInstanceChannel = FileChannel.open(
                    Path.of(System.getProperty("java.io.tmpdir"), singleInstanceName),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            return singleInstanceChannel.tryLock() != null;
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void shutdown() {
        if (shutdown)
            return;
        shutdown = true;
        keyboardEventTap.stop();
        if (singleInstanceChannel != null) {
            try {
                singleInstanceChannel.close();
            }
            catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Override
    public void killProcess(int exitCode) {
        shutdown();
        Libc.INSTANCE._exit(exitCode);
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
        return MacosKeyboardLayoutFinder.active();
    }

    @Override
    public KeyboardController keyboard() {
        return keyboard;
    }

    @Override
    public MouseController mouse() {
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

    @Override
    public void modeChanged(Mode newMode) {
        mousemasterIdle = newMode.name().equals(Mode.IDLE_MODE_NAME);
        keyboardEventTap.mousemasterModeChanged(mousemasterIdle);
    }

    @Override
    public void modeTimedOut() {
    }

}
