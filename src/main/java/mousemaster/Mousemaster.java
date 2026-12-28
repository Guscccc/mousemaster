package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public class Mousemaster {

    private static final Logger logger = LoggerFactory.getLogger(Mousemaster.class);
    private final Path configurationPath;
    private final Platform platform;
    private final ConfigurationWatcher configurationWatcher;
    private volatile InputState input;
    private InputState pendingInput;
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
        QtManager.initialize();
        configurationWatcher = new ConfigurationWatcher(configurationPath);
        try {
            loadConfiguration(configurationWatcher.read(), platform.activeKeyboardLayout());
        }
        catch (IOException | RuntimeException e) {
            configurationWatcher.close();
            throw e;
        }
    }

    public void run() throws InterruptedException, IOException {
        try (configurationWatcher) {
            long previousIterationBeginTime = System.nanoTime();
            while (true)
                previousIterationBeginTime = runLoopIteration(previousIterationBeginTime);
        }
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
            updateConfiguration(iterationBeginTime);
            long timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long updateConfigurationDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            updateActiveKeyboardLayout();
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
            platform.runInputStateUpdate(() -> {
                applyPendingConfiguration();
                input.modeController.update(delta);
            });
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long modeControllerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> input.mouseManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long mouseControllerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> input.keyboardManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long keyboardManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> input.indicatorManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long indicatorManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> input.zoomManager.update(delta));
            timeAfterOp = traceEnabled ? System.nanoTime() : 0;
            long zoomManagerDuration = traceEnabled ?
                    (long) ((timeAfterOp - timeBeforeOp) / 1e6) : 0;
            platform.pumpEvents();
            timeBeforeOp = traceEnabled ? System.nanoTime() : 0;
            if (traceEnabled)
                pumpEventsNanos += timeBeforeOp - timeAfterOp;
            platform.runInputStateUpdate(() -> {
                input.macroPlayer.update(delta);
                runtimeMacroManager.update(delta, platform::replayRuntimeMacroInput);
            });
            runtimeMacroManager.flushPersistence();
            runtimeDiagnostics.update(input.modeController.currentModeName());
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

    private void updateActiveKeyboardLayout() {
        if (forcedActiveKeyboardLayout != null)
            return;
        KeyboardLayout layout = platform.activeKeyboardLayout();
        if (layout.equals(activeKeyboardLayout))
            return;
        try {
            loadConfiguration(configurationProperties, layout);
        }
        catch (RuntimeException e) {
            // Do not parse the same unsupported layout on every input tick.
            activeKeyboardLayout = layout;
            logger.error("Unable to load configuration for keyboard layout " + layout, e);
        }
    }

    private void updateConfiguration(long now) {
        try {
            List<String> properties = configurationWatcher.poll(now);
            if (properties == null || properties.equals(configurationProperties))
                return;
            logger.info("Configuration file " + configurationPath + " has changed");
            loadConfiguration(properties, platform.activeKeyboardLayout());
        }
        catch (IOException | RuntimeException e) {
            logger.error("Unable to load configuration file " + configurationPath, e);
        }
    }

    private void loadConfiguration(List<String> properties, KeyboardLayout layout) {
        Configuration configuration = ConfigurationParser.parse(properties, layout);
        KeyboardLayout effectiveLayout = configuration.forcedActiveKeyboardLayout() == null
                ? layout : configuration.forcedActiveKeyboardLayout();
        InputState next = new InputState(platform, runtimeMacroManager, configurationPath,
                configuration, effectiveLayout);
        // Keep the last valid properties available for layout changes after a bad edit.
        configurationProperties = properties;
        forcedActiveKeyboardLayout = configuration.forcedActiveKeyboardLayout();
        activeKeyboardLayout = effectiveLayout;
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
        if (input != null)
            platform.deferInputStateUpdate(() -> pendingInput = next);
        else
            platform.runInputStateUpdate(() -> activate(next));
    }

    private void applyPendingConfiguration() {
        if (pendingInput == null || !input.canReload())
            return;
        InputState next = pendingInput;
        pendingInput = null;
        try {
            activate(next);
        }
        catch (RuntimeException e) {
            logger.error("Unable to apply configuration file " + configurationPath, e);
        }
    }

    private void activate(InputState next) {
        boolean reload = input != null;
        next.activate(input);
        input = next;
        logger.info((reload ? "Reloaded" : "Loaded") + " configuration file " +
                    configurationPath + " with active keyboard layout " + next.activeKeyboardLayout);
        if (preWarmHints) {
            // Building a dense hint grid on the Windows hook thread can starve input.
            if (reload)
                QtManager.runLater(next::preWarmHints);
            else
                next.preWarmHints();
        }
        logger.info("Mousemaster is ready");
    }
}
