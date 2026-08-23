package mousemaster.platform.macos;

import mousemaster.App;
import mousemaster.InputCaptureConfiguration;
import mousemaster.Key;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosInputCaptureStateTest {

    private static final App captureApp = new App("RemoteDesktop");
    private static final App otherApp = new App("Terminal");
    private static final Key control = Key.leftctrl;
    private static final Key option = Key.leftalt;
    private static final Key enter = Key.enter;
    private static final InputCaptureConfiguration configuration =
            new InputCaptureConfiguration(Set.of(captureApp),
                    List.of(Set.of(Key.leftctrl, Key.rightctrl),
                            Set.of(Key.leftalt, Key.rightalt), Set.of(enter)));

    @Test
    void focusingConfiguredAppEntersCaptureWithoutMouseMovement() {
        MacosInputCaptureState state = state(otherApp, true);

        state.activeAppChanged(captureApp);

        assertTrue(state.captured());
    }

    @Test
    void focusingConfiguredAppDoesNotStealKeysWhileMousemasterIsActive() {
        MacosInputCaptureState state = state(otherApp, false);

        state.activeAppChanged(captureApp);

        assertFalse(state.captured());
    }

    @Test
    void releaseComboEndsCaptureOnlyAfterWholeChordIsReleased() {
        MacosInputCaptureState state = state(captureApp);
        state.keyPressed(control);
        state.keyPressed(option);
        state.keyPressed(enter);

        state.keyReleased(enter);
        assertTrue(state.captured());
        state.keyReleased(option);
        assertTrue(state.captured());
        state.keyReleased(control);

        assertFalse(state.captured());
    }

    @Test
    void becomingIdleOverCaptureAppRearmsPassThrough() {
        MacosInputCaptureState state = releasedState();

        state.mousemasterModeChanged(true);

        assertTrue(state.captured());
    }

    @Test
    void activatingMousemasterEndsPassThrough() {
        MacosInputCaptureState state = state(captureApp);

        state.mousemasterModeChanged(false);

        assertFalse(state.captured());
    }

    @Test
    void relativeMouseMovementRearmsPassThrough() {
        MacosInputCaptureState state = releasedState();

        state.mouseMoved(500, 400, 0, 0);
        state.mouseMoved(500, 400, 8, 0);
        state.mouseMoved(500, 400, -8, 0);

        assertTrue(state.captured());
    }

    @Test
    void absolutePhysicalMovementEndsAssumedCapture() {
        MacosInputCaptureState state = state(captureApp);

        state.mouseMoved(500, 400, 0, 0);
        state.mouseMoved(501, 400, 1, 0);

        assertFalse(state.captured());
    }

    private static MacosInputCaptureState state(App activeApp) {
        return state(activeApp, true);
    }

    private static MacosInputCaptureState state(App activeApp, boolean mousemasterIdle) {
        MacosInputCaptureState state = new MacosInputCaptureState();
        state.configure(configuration, activeApp, mousemasterIdle);
        return state;
    }

    private static MacosInputCaptureState releasedState() {
        MacosInputCaptureState state = state(captureApp);
        state.keyPressed(control);
        state.keyPressed(option);
        state.keyPressed(enter);
        state.keyReleased(enter);
        state.keyReleased(option);
        state.keyReleased(control);
        assertFalse(state.captured());
        return state;
    }
}
