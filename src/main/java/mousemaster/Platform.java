package mousemaster;

import mousemaster.platform.ActiveAppFinder;
import mousemaster.platform.Console;
import mousemaster.platform.KeyboardController;
import mousemaster.platform.Overlay;
import mousemaster.platform.Screens;
import mousemaster.platform.UiAutomation;

import java.util.List;
import java.util.Set;

public interface Platform extends ModeListener {

    default void setRuntimeMacroManager(RuntimeMacroManager runtimeMacroManager) {}

    default void setLeftButtonPressListener(LeftButtonPressListener listener) {}

    default void replayRuntimeMacroInput(RuntimeMacroManager.Input input) {}

    default void runInputStateUpdate(Runnable update) {
        update.run();
    }

    default void deferInputStateUpdate(Runnable update) {
        runInputStateUpdate(update);
    }

    /** Platform-specific shortcut modifiers whose chords bypass Mousemaster. */
    default void setPassThroughShortcutModifiers(Set<Key> modifiers) {}

    /** Applications that install a keyboard hook each time they take focus. */
    default void setKeyboardHookPriorityApps(Set<App> apps) {}

    default ProcessMemorySnapshot processMemorySnapshot() {
        return ProcessMemorySnapshot.unavailable();
    }

    void update(double delta);

    void pumpEvents();

    void sleep() throws InterruptedException;

    void reset(MouseManager mouseManager, KeyboardManager keyboardManager,
               ModeMap modeMap,
               ZoomManager zoomManager,
               List<MousePositionListener> mousePositionListeners,
               KeyboardLayout activeKeyboardLayout,
               InputCaptureConfiguration inputCapture);

    void shutdown();

    /**
     * Shuts down, then kills the process instead of exiting it: Qt's and the CRT's teardown
     * warns and can hang for seconds when it runs off the main thread.
     */
    void killProcess(int exitCode);

    KeyRegurgitator keyRegurgitator();

    Clock clock();

    KeyboardLayout activeKeyboardLayout();

    KeyboardController keyboard();

    mousemaster.platform.MouseController mouse();

    Screens screens();

    Overlay overlay();

    UiAutomation uiAutomation();

    ActiveAppFinder activeAppFinder();

    Console console();

}
