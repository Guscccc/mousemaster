package mousemaster;

public record Mode(String name, boolean stopCommandsFromPreviousMode,
                   boolean pushModeToHistoryStack,
                   String modeAfterUnhandledKeyPress,
                   String hintAdjustmentTargetMode,
                   ComboMap comboMap, Mouse mouse,
                   Wheel wheel, GridConfiguration grid, HintMeshConfiguration hintMesh,
                   ModeTimeout timeout, IndicatorConfiguration indicator,
                   HideCursor hideCursor, ZoomConfiguration zoom) {
    public static final String IDLE_MODE_NAME = "idle-mode";
    public static final String TARGET_PRACTICE_MODE_NAME = "target-practice-mode";
    public static final String PREVIOUS_MODE_FROM_HISTORY_STACK_IDENTIFIER =
            "previous-mode-from-history-stack";

    public Mode mutate(ModePropertyPath propertyPath, Object newPropertyValue) {
        return ModePropertyMutator.mutateModeProperty(this, propertyPath, newPropertyValue);
    }

}
