package mousemaster;

import mousemaster.platform.Overlay;

public class IndicatorManager implements ModeListener {

    private final Overlay overlay;
    private final MouseState mouseState;
    private final KeyboardState keyboardState;
    private final RuntimeMacroManager runtimeMacroManager;
    private Mode currentMode;

    public IndicatorManager(Overlay overlay, MouseState mouseState,
                            KeyboardState keyboardState,
                            RuntimeMacroManager runtimeMacroManager) {
        this.overlay = overlay;
        this.mouseState = mouseState;
        this.keyboardState = keyboardState;
        this.runtimeMacroManager = runtimeMacroManager;
    }

    public void update(double delta) {
        updateIndicator(true);
    }

    @Override
    public void modeChanged(Mode newMode) {
        // Skip the fade animation when the zoom is about to change.
        boolean allowFade = currentMode == null ||
                            currentMode.zoom().equals(newMode.zoom());
        currentMode = newMode;
        updateIndicator(allowFade);
    }

    private void updateIndicator(boolean allowFade) {
        boolean macroStatus = runtimeMacroManager.recording() ||
                              runtimeMacroManager.replaying();
        if (currentMode.indicator().enabled() || macroStatus) {
            Indicator indicator = activeIndicator();
            if (indicator.hexColor() == null)
                overlay.hideIndicator(allowFade);
            else
                overlay.setIndicator(indicator,
                        currentMode.indicator().fadeAnimationEnabled(),
                        currentMode.indicator().fadeAnimationDuration(),
                        allowFade,
                        currentMode.indicator().renderAsCursor(),
                        !currentMode.hideCursor().enabled());
        }
        else
            overlay.hideIndicator(allowFade);
    }

    @Override
    public void modeTimedOut() {
        // Ignored.
    }

    private Indicator activeIndicator() {
        IndicatorConfiguration config = currentMode.indicator();
        Indicator stateIndicator = activeStateIndicator(config);
        if (runtimeMacroManager.replaying())
            return statusIndicator(stateIndicator, "#00B7FF", "REPLAYING @" +
                    runtimeMacroManager.replayingRegister());
        if (runtimeMacroManager.recording())
            return statusIndicator(stateIndicator, "#FF00A8", "RECORDING @" +
                    runtimeMacroManager.recordingRegister());
        return stateIndicator;
    }

    private Indicator activeStateIndicator(IndicatorConfiguration config) {
        if (keyboardState.pressingUnhandledKeyInCurrentMode() &&
            config.unhandledKeyPressIndicator().hexColor() != null)
            return config.unhandledKeyPressIndicator();
        if (mouseState.leftPressing() && config.leftMousePressIndicator().hexColor() != null)
            return config.leftMousePressIndicator();
        if (mouseState.middlePressing() && config.middleMousePressIndicator().hexColor() != null)
            return config.middleMousePressIndicator();
        if (mouseState.rightPressing() && config.rightMousePressIndicator().hexColor() != null)
            return config.rightMousePressIndicator();
        if (mouseState.wheeling() && config.wheelIndicator().hexColor() != null)
            return config.wheelIndicator();
        if (mouseState.moving() && config.moveIndicator().hexColor() != null)
            return config.moveIndicator();
        return config.idleIndicator();
    }

    static Indicator statusIndicator(Indicator base, String color, String label) {
        return new Indicator(base.size(), base.edgeCount(), base.hexColor(), base.opacity(),
                base.outerOutline(), base.innerOutline(), base.shadow(),
                base.labelEnabled(), base.labelText(), base.labelFontStyle(),
                base.position(), label, color);
    }
}
