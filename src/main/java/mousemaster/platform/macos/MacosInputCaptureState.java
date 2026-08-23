package mousemaster.platform.macos;

import mousemaster.App;
import mousemaster.InputCaptureConfiguration;
import mousemaster.Key;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Resolves configured app focus, release chords, and relative mouse evidence into one state. */
final class MacosInputCaptureState {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosInputCaptureState.class);

    private final MacosMouseCaptureDetector mouseDetector =
            new MacosMouseCaptureDetector();
    private final Set<Key> physicallyPressedKeys = new HashSet<>();
    private InputCaptureConfiguration configuration = InputCaptureConfiguration.EMPTY;
    private App activeApp = new App("");
    private boolean mousemasterIdle;
    private boolean releaseComboTriggered;
    private volatile boolean captured;

    synchronized void configure(InputCaptureConfiguration configuration, App activeApp,
                                boolean mousemasterIdle) {
        this.configuration = configuration;
        this.mousemasterIdle = mousemasterIdle;
        this.activeApp = new App("");
        physicallyPressedKeys.clear();
        releaseComboTriggered = false;
        mouseDetector.reset();
        activeAppChanged(activeApp);
    }

    synchronized void activeAppChanged(App app) {
        if (Objects.equals(activeApp, app))
            return;
        activeApp = app;
        physicallyPressedKeys.clear();
        releaseComboTriggered = false;
        mouseDetector.reset();
        setCaptured(mousemasterIdle && configuration.apps().contains(app),
                "Configured input-capture application became active while Mousemaster is idle");
    }

    /** Re-arms pass-through when Mousemaster is put in idle mode over a capture app. */
    synchronized void mousemasterModeChanged(boolean idle) {
        mousemasterIdle = idle;
        if (!idle) {
            mouseDetector.reset();
            setCaptured(false, "Mousemaster became active");
        }
        else if (configuration.apps().contains(activeApp))
            setCaptured(true, "Mousemaster became idle over an input-capture application");
    }

    synchronized void mouseMoved(double x, double y, long deltaX, long deltaY) {
        switch (mouseDetector.mouseMoved(x, y, deltaX, deltaY)) {
            case INCONCLUSIVE -> {
            }
            case ABSOLUTE_MOVEMENT ->
                    setCaptured(false, "Detected absolute physical mouse movement");
            case RELATIVE_CAPTURE ->
                    setCaptured(true, "Detected foreground relative-mouse capture");
        }
    }

    synchronized void keyPressed(Key key) {
        physicallyPressedKeys.add(key);
        if (captured && releaseComboSatisfied())
            releaseComboTriggered = true;
    }

    synchronized void keyReleased(Key key) {
        physicallyPressedKeys.remove(key);
        if (releaseComboTriggered && !anyReleaseComboKeyPressed()) {
            releaseComboTriggered = false;
            mouseDetector.reset();
            setCaptured(false, "Input-capture release combo completed");
        }
    }

    private boolean releaseComboSatisfied() {
        return !configuration.releaseComboKeyGroups().isEmpty() &&
               configuration.releaseComboKeyGroups().stream()
                            .allMatch(group -> group.stream().anyMatch(
                                    physicallyPressedKeys::contains));
    }

    private boolean anyReleaseComboKeyPressed() {
        return configuration.releaseComboKeyGroups().stream()
                            .flatMap(Set::stream)
                            .anyMatch(physicallyPressedKeys::contains);
    }

    private void setCaptured(boolean captured, String reason) {
        if (this.captured == captured)
            return;
        this.captured = captured;
        logger.info(reason + (captured ?
                "; passing new physical key presses to the foreground application" :
                "; resuming Mousemaster combos after held keys are released"));
    }

    boolean captured() {
        return captured;
    }
}
