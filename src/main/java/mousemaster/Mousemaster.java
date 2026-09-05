package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class Mousemaster {

    private static final Logger logger = LoggerFactory.getLogger(Mousemaster.class);
    private final Path configurationPath;
    private final Platform platform;
    private final WatchService watchService;
    private final Set<Path> watchedConfigurationPaths;
    private Configuration configuration;
    private MouseManager mouseManager;
    private CommandRunner commandRunner;
    private ComboWatcher comboWatcher;
    private MacroPlayer macroPlayer;
    private KeyboardManager keyboardManager;
    private IndicatorManager indicatorManager;
    private ZoomManager zoomManager;
    private ModeController modeController;
    private List<String> configurationProperties;
    private KeyboardLayout activeKeyboardLayout;
    private KeyboardLayout forcedActiveKeyboardLayout;
    private final boolean preWarmHints;
    private final RuntimeMacroManager runtimeMacroManager;
    private final RuntimeDiagnostics runtimeDiagnostics;
    private boolean logToFileEnabledByConfiguration;

    public Mousemaster(Path configurationPath, Platform platform, boolean preWarmHints)
            throws IOException {
        this.configurationPath = configurationPath;
        this.platform = platform;
        this.runtimeDiagnostics = new RuntimeDiagnostics(platform);
        this.preWarmHints = preWarmHints;
        this.runtimeMacroManager = new RuntimeMacroManager(platform.clock(),
                configurationPath.toAbsolutePath().resolveSibling("mousemaster.macros"));
        platform.setRuntimeMacroManager(runtimeMacroManager);
        platform.setLeftButtonPressListener(
                TargetPracticeApplication::leftButtonPressedFromMousemaster);
        this.activeKeyboardLayout = platform.activeKeyboardLayout();
        QtManager.initialize();
        loadConfiguration(true);
        watchService = FileSystems.getDefault().newWatchService();
        Path absoluteConfigurationPath = configurationPath.toAbsolutePath().normalize();
        Set<Path> configurationPaths = new LinkedHashSet<>();
        configurationPaths.add(absoluteConfigurationPath);
        // A configuration symlink is convenient for keeping the user's file outside the
        // runtime directory. Edits happen in the target's directory, though, so watching only
        // the symlink's parent misses them.
        try {
            configurationPaths.add(absoluteConfigurationPath.toRealPath());
        }
        catch (IOException e) {
            logger.debug("Unable to resolve configuration path " + absoluteConfigurationPath, e);
        }
        watchedConfigurationPaths = Set.copyOf(configurationPaths);
        Set<Path> configurationDirectories = new LinkedHashSet<>();
        for (Path path : configurationPaths)
            configurationDirectories.add(path.getParent());
        for (Path parent : configurationDirectories)
            parent.register(watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE);
    }

    public void run() throws InterruptedException {
        long previousIterationBeginTime = System.nanoTime();
        while (true)
            previousIterationBeginTime = runLoopIteration(previousIterationBeginTime);
    }

    private long runLoopIteration(long previousIterationBeginTime)
            throws InterruptedException {
        try (QtManager.NativeEventLoopScope ignored =
                     QtManager.nativeEventLoopScope()) {
            long iterationBeginTime = System.nanoTime();
            long deltaNanos = iterationBeginTime - previousIterationBeginTime;
            double delta = deltaNanos / 1e9d;
            boolean traceEnabled = logger.isTraceEnabled();
            long timeBeforeOp = traceEnabled ? iterationBeginTime : 0;
            long pumpEventsNanos = 0;
            updateConfiguration();
            long timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long updateConfigurationDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            updateActiveKeyboardLayout(delta);
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long updateActiveKeyboardLayoutDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            QtManager.processEvents();
            TargetPracticeApplication.updateFromMousemaster();
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long qtDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            timeBeforeOp = timeAfterOp;
            platform.update(delta);
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long platformDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> modeController.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long modeControllerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> mouseManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long mouseControllerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> keyboardManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long keyboardManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> indicatorManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long indicatorManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> zoomManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long zoomManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> {
                macroPlayer.update(delta);
                runtimeMacroManager.update(delta, platform::replayRuntimeMacroInput);
            });
            runtimeMacroManager.flushPersistence();
            runtimeDiagnostics.update(modeController.currentModeName());
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long macroPlayerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            long iterationDuration = traceEnabled ?
                    (long) ((System.nanoTime() - iterationBeginTime) / 1e6) : 0;
            if (traceEnabled && iterationDuration > 10L) {
                logger.trace("Long iteration duration: " + iterationDuration + "ms, " +
                             "updateConfigurationDuration = " + updateConfigurationDuration + "ms, " +
                             "updateActiveKeyboardLayoutDuration = " + updateActiveKeyboardLayoutDuration + "ms, " +
                             "pumpEventsDuration = " + pumpEventsNanos / 1_000_000 + "ms, " +
                             "qtDuration = " + qtDuration + "ms, " +
                             "platformDuration = " + platformDuration + "ms, " +
                             "modeControllerDuration = " + modeControllerDuration + "ms, " +
                             "mouseControllerDuration = " + mouseControllerDuration + "ms, " +
                             "keyboardManagerDuration = " + keyboardManagerDuration + "ms, " +
                             "indicatorManagerDuration = " + indicatorManagerDuration + "ms, " +
                             "zoomManagerDuration = " + zoomManagerDuration + "ms, " +
                             "macroPlayerDuration = " + macroPlayerDuration + "ms");
            }
            platform.sleep();
            return iterationBeginTime;
        }
    }

    private void updateActiveKeyboardLayout(double delta) {
        if (forcedActiveKeyboardLayout != null)
            return;
        KeyboardLayout newActiveKeyboardLayout = platform.activeKeyboardLayout();
        if (!newActiveKeyboardLayout.equals(activeKeyboardLayout)) {
            activeKeyboardLayout = newActiveKeyboardLayout;
            tryLoadConfiguration(false);
        }
    }

    private void updateConfiguration() {
        boolean changed = false;
        boolean deleted = false;
        for (WatchKey key; (key = watchService.poll()) != null; ) {
            for (WatchEvent<?> event : key.pollEvents()) {
                Path path = (Path) event.context();
                Path changedPath = ((Path) key.watchable()).resolve(path)
                        .toAbsolutePath().normalize();
                if (!watchedConfigurationPaths.contains(changedPath))
                    continue;
                if (event.kind().equals(StandardWatchEventKinds.ENTRY_DELETE))
                    deleted = true;
                else
                    changed = true;
            }
            key.reset();
        }
        if (changed) {
            logger.info("Configuration file " + configurationPath + " has changed");
            tryLoadConfiguration(true);
        }
        else if (deleted)
            logger.info("Configuration file " + configurationPath + " was deleted");
    }

    private void tryLoadConfiguration(boolean reReadFile) {
        try {
            loadConfiguration(reReadFile);
        } catch (Exception e) {
            logger.error(
                    "Unable to load configuration file " + configurationPath, e);
        }
    }

    private void loadConfiguration(boolean readFile) throws IOException {
        boolean reload = configuration != null;
        if (readFile) {
            try (BufferedReader reader = Files.newBufferedReader(configurationPath,
                    StandardCharsets.UTF_8)) {
                configurationProperties = PropertiesReader.readPropertiesFile(reader);
            }
        }
        configuration =
                ConfigurationParser.parse(configurationProperties, activeKeyboardLayout);
        // User can override the layout. When active layout is dvorak, Windows HKL only
        // gives the language identifier, which is 0409. But it is missing the other part
        // of the layout identifier (00010409).
        forcedActiveKeyboardLayout = configuration.forcedActiveKeyboardLayout();
        if (forcedActiveKeyboardLayout != null)
            activeKeyboardLayout = forcedActiveKeyboardLayout;
        if (configuration.logLevel() != null)
            MousemasterApplication.setLogLevel(configuration.logLevel());
        MousemasterApplication.setModeColumnWidth(
                configuration.modeMap().modes().stream()
                             .mapToInt(mode -> mode.name().length())
                             .max().orElse(0));
        // Only what a configuration turned on is turned back off: --log-to-file asked for the
        // file before there was a configuration, and no configuration mentioning nothing undoes it.
        if (configuration.logToFile()) {
            MousemasterApplication.enableLogToFile();
            logToFileEnabledByConfiguration = true;
        }
        else if (logToFileEnabledByConfiguration) {
            MousemasterApplication.disableLogToFile();
            logToFileEnabledByConfiguration = false;
        }
        if (configuration.hideConsole())
            platform.console().hide();
        else
            platform.console().show();
        logger.info((reload ? "Reloaded" : "Loaded") + " configuration " +
                    (readFile ? "file " + configurationPath + " " : "") +
                    "with active keyboard layout " + activeKeyboardLayout);
        if (reload)
            platform.deferInputStateUpdate(this::applyConfiguration);
        else
            platform.runInputStateUpdate(this::applyConfiguration);
    }

    private void applyConfiguration() {
        ScreenManager screenManager = new ScreenManager(platform.screens());
        mouseManager = new MouseManager(screenManager, platform.mouse());
        MouseState mouseState = new MouseState(mouseManager);
        GridManager gridManager = new GridManager(screenManager, mouseManager, platform.overlay());
        HintManager hintManager =
                new HintManager(configuration.positionHistoryConfigurationByName(),
                        screenManager, mouseManager, platform.overlay(),
                        platform.uiAutomation(), platform.activeAppFinder(),
                        configurationPath);
        hintManager.setHintSelectionListener((x, y) -> {
            runtimeMacroManager.hintSelected(x, y);
            TargetPracticeApplication.hintSelectedFromMousemaster(x, y);
        });
        hintManager.setHintInputListener(
                TargetPracticeApplication::hintInputFromMousemaster);
        commandRunner = new CommandRunner(mouseManager, gridManager, hintManager,
                runtimeMacroManager, configuration.targetPractice());
        commandRunner.setInputStateUpdater(platform::runInputStateUpdate);
        Set<Key> unpressedComboPreconditionKeys = new HashSet<>();
        Set<Key> pressedComboPreconditionKeys = new HashSet<>();
        for (Mode mode : configuration.modeMap().modes()) {
            for (Combo combo : mode.comboMap().commandsByCombo().keySet()) {
                unpressedComboPreconditionKeys.addAll(combo.precondition()
                                                           .keyPrecondition()
                                                           .unpressedKeySet()
                                                           .stream()
                                                           .toList());
                pressedComboPreconditionKeys.addAll(combo.precondition()
                                                         .keyPrecondition()
                                                         .pressedKeyPrecondition()
                                                         .allKeys());
            }
        }
        comboWatcher =
                new ComboWatcher(commandRunner, hintManager, platform.activeAppFinder(),
                        platform.clock(),
                        unpressedComboPreconditionKeys,
                        pressedComboPreconditionKeys, configuration.logRedactKeys(),
                        configuration.modeMap(), configuration.initiallySetVariables(),
                        configuration.virtualKeys(), configuration.initiallyPressedVirtualKeys());
        runtimeMacroManager.setRecordingStateListener(comboWatcher::setMacroRecording);
        runtimeMacroManager.setReplayingStateListener(comboWatcher::setMacroReplaying);
        keyboardManager = new KeyboardManager(comboWatcher, hintManager,
                platform.keyRegurgitator());
        macroPlayer = new MacroPlayer(platform.clock(), comboWatcher, keyboardManager, platform.keyboard());
        keyboardManager.setMacroPlayer(macroPlayer);
        KeyboardState keyboardState = new KeyboardState(keyboardManager);
        indicatorManager = new IndicatorManager(platform.overlay(), mouseState,
                keyboardState, runtimeMacroManager);
        zoomManager = new ZoomManager(screenManager, hintManager, platform.overlay());
        // ComboWatcher is the sole broadcaster to ModeListeners: it broadcasts
        // on mode switch (delegated from ModeController) and on mode mutation.
        // ZoomManager must be notified after HintManager because it calls
        // lastSelectedHintPoint() which is updated by HintManager#modeChanged.
        comboWatcher.setModeListeners(
                List.of(platform, mouseManager, indicatorManager, gridManager,
                        runtimeMacroManager, hintManager, zoomManager));
        modeController =
                new ModeController(configuration.modeMap(), mouseManager, mouseState,
                        keyboardState,
                        hintManager,
                        comboWatcher);
        commandRunner.setModeController(modeController);
        commandRunner.setMacroPlayer(macroPlayer);
        hintManager.setModeController(modeController);
        modeController.switchMode(Mode.IDLE_MODE_NAME);
        platform.setPassThroughShortcutModifiers(
                configuration.passThroughShortcutModifiers());
        platform.reset(mouseManager, keyboardManager,
                configuration.modeMap(),
                zoomManager,
                List.of(mouseManager, gridManager, hintManager, screenManager,
                        zoomManager), activeKeyboardLayout, configuration.inputCapture());
        if (preWarmHints) {
            logger.info("Pre-warming hint overlays");
            hintManager.preWarmHintMeshes(configuration.modeMap());
        }
        logger.info("Mousemaster is ready");
    }

}
