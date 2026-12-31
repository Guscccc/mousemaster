package mousemaster;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Construct the new combo indexes and controllers before handing them to the input thread. */
final class InputState {

    final ModeController modeController;
    final MouseManager mouseManager;
    final KeyboardManager keyboardManager;
    final MacroPlayer macroPlayer;
    final IndicatorManager indicatorManager;
    final ZoomManager zoomManager;
    private final ComboWatcher comboWatcher;
    private final ScreenManager screenManager;
    private final GridManager gridManager;
    private final HintManager hintManager;
    private final Platform platform;
    private final RuntimeMacroManager runtimeMacroManager;
    private final Configuration configuration;
    final KeyboardLayout activeKeyboardLayout;

    InputState(Platform platform, RuntimeMacroManager runtimeMacroManager,
               Path configurationPath, Configuration configuration,
               KeyboardLayout activeKeyboardLayout) {
        this.platform = platform;
        this.runtimeMacroManager = runtimeMacroManager;
        this.configuration = configuration;
        this.activeKeyboardLayout = activeKeyboardLayout;
        screenManager = new ScreenManager(platform.screens());
        mouseManager = new MouseManager(screenManager, platform.mouse());
        MouseState mouseState = new MouseState(mouseManager);
        gridManager = new GridManager(screenManager, mouseManager, platform.overlay());
        hintManager =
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
        CommandRunner commandRunner = new CommandRunner(mouseManager, gridManager, hintManager,
                runtimeMacroManager, configuration.targetPractice());
        commandRunner.setInputStateUpdater(platform::runInputStateUpdate);
        Set<Key> unpressedComboPreconditionKeys = new HashSet<>();
        Set<Key> pressedComboPreconditionKeys = new HashSet<>();
        for (Mode mode : configuration.modeMap().modes()) {
            for (Combo combo : mode.comboMap().commandsByCombo().keySet()) {
                unpressedComboPreconditionKeys.addAll(combo.precondition()
                                                           .keyPrecondition()
                                                           .unpressedKeySet());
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
    }

    boolean canReload() {
        // The controller which received a press must see its release, even across a save.
        return !keyboardManager.pressingKeys() && !mouseManager.leftPressing() &&
               !mouseManager.middlePressing() && !mouseManager.rightPressing() &&
               !macroPlayer.hasPendingMoves() && !runtimeMacroManager.replaying();
    }

    void activate(InputState previous) {
        // A completed macro can still own a held key whose release binding is changing.
        if (previous != null)
            previous.macroPlayer.breakMacro();
        modeController.start(previous == null ? null : previous.modeController);
        platform.setPassThroughShortcutModifiers(
                configuration.passThroughShortcutModifiers());
        platform.setKeyboardHookPriorityApps(configuration.keyboardHookPriorityApps());
        platform.reset(mouseManager, keyboardManager,
                configuration.modeMap(),
                zoomManager,
                List.of(mouseManager, gridManager, hintManager, screenManager,
                        zoomManager), activeKeyboardLayout, configuration.inputCapture());
        runtimeMacroManager.setRecordingStateListener(comboWatcher::setMacroRecording);
        runtimeMacroManager.setReplayingStateListener(comboWatcher::setMacroReplaying);
    }

    void preWarmHints() {
        hintManager.preWarmHintMeshes(configuration.modeMap());
    }
}
