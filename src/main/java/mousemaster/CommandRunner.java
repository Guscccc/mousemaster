package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static mousemaster.Command.*;

public class CommandRunner {

    private static final Logger logger = LoggerFactory.getLogger(CommandRunner.class);

    private ModeController modeController;
    private final MouseController mouseController;
    private final GridManager gridManager;
    private final HintManager hintManager;
    private MacroPlayer macroPlayer;

    public CommandRunner(MouseController mouseController, GridManager gridManager,
                         HintManager hintManager) {
        this.mouseController = mouseController;
        this.gridManager = gridManager;
        this.hintManager = hintManager;
    }

    public void setModeController(ModeController modeController) {
        this.modeController = modeController;
    }

    public void setMacroPlayer(MacroPlayer macroPlayer) {
        this.macroPlayer = macroPlayer;
    }

    public boolean runningAtomicCommand() {
        return mouseController.jumping();
    }

    public void run(Command command, Key eventKey) {
        switch (command) {
            // @formatter:off
            case SwitchMode switchMode -> modeController.switchMode(switchMode.modeName());

            case StartMoveUp startMoveUp -> mouseController.startMoveUp();
            case StartMoveDown startMoveDown -> mouseController.startMoveDown();
            case StartMoveLeft startMoveLeft -> mouseController.startMoveLeft();
            case StartMoveRight startMoveRight -> mouseController.startMoveRight();

            case StopMoveUp stopMoveUp -> mouseController.stopMoveUp();
            case StopMoveDown stopMoveDown -> mouseController.stopMoveDown();
            case StopMoveLeft stopMoveLeft -> mouseController.stopMoveLeft();
            case StopMoveRight stopMoveRight -> mouseController.stopMoveRight();

            case PressLeft pressLeft -> mouseController.pressLeft();
            case PressMiddle pressMiddle -> mouseController.pressMiddle();
            case PressRight pressRight -> mouseController.pressRight();

            case ReleaseLeft releaseLeft -> mouseController.releaseLeft();
            case ReleaseMiddle releaseMiddle -> mouseController.releaseMiddle();
            case ReleaseRight releaseRight -> mouseController.releaseRight();

            case ToggleLeft toggleLeft -> mouseController.toggleLeft();
            case ToggleMiddle toggleMiddle -> mouseController.toggleMiddle();
            case ToggleRight toggleRight -> mouseController.toggleRight();

            case StartWheelUp startWheelUp -> mouseController.startWheelUp();
            case StartWheelDown startWheelDown -> mouseController.startWheelDown();
            case StartWheelLeft startWheelLeft -> mouseController.startWheelLeft();
            case StartWheelRight startWheelRight -> mouseController.startWheelRight();

            case StopWheelUp stopWheelUp -> mouseController.stopWheelUp();
            case StopWheelDown stopWheelDown -> mouseController.stopWheelDown();
            case StopWheelLeft stopWheelLeft -> mouseController.stopWheelLeft();
            case StopWheelRight stopWheelRight -> mouseController.stopWheelRight();

            case SnapUp snapUp -> gridManager.snapUp();
            case SnapDown snapDown -> gridManager.snapDown();
            case SnapLeft snapLeft -> gridManager.snapLeft();
            case SnapRight snapRight -> gridManager.snapRight();

            case ShrinkGridUp shrinkGridUp -> gridManager.shrinkGridUp();
            case ShrinkGridDown shrinkGridDown -> gridManager.shrinkGridDown();
            case ShrinkGridLeft shrinkGridLeft -> gridManager.shrinkGridLeft();
            case ShrinkGridRight shrinkGridRight -> gridManager.shrinkGridRight();

            case MoveGridUp moveGridUp -> gridManager.moveGridUp();
            case MoveGridDown moveGridDown -> gridManager.moveGridDown();
            case MoveGridLeft moveGridLeft -> gridManager.moveGridLeft();
            case MoveGridRight moveGridRight -> gridManager.moveGridRight();

            case MoveToGridCenter moveToGridCenter -> gridManager.moveToGridCenter();

            case MoveToLastSelectedHint moveToLastSelectedHint -> hintManager.moveToLastSelectedHint();

            case SavePosition savePosition -> hintManager.saveCurrentPosition();
            case UnsavePosition unsavePosition -> hintManager.unsaveCurrentPosition();
            case ClearPositionHistory clearPositionHistory -> hintManager.clearPositionHistory();
            case CycleNextPosition cycleNextPosition -> hintManager.cycleNextPosition();
            case CyclePreviousPosition cyclePreviousPosition -> hintManager.cyclePreviousPosition();

            case LaunchTargetPractice launchTargetPractice -> launchTargetPractice();

            case MacroCommand(Macro macro, AliasResolution aliasResolution) ->
                    macroPlayer.submit(macro.resolve(aliasResolution));

            // Complex command that is manually handled by ComboWatcher and KeyManager.
            case BreakComboPreparation breakComboPreparation -> {}

            // Handled by ComboWatcher directly (it holds the mode state for mutations).
            case MutateMode mutateMode -> {}

            // Handled by ComboWatcher directly (it holds the variable state).
            case SetVariable setVariable -> {}
            case UnsetVariable unsetVariable -> {}
            case ClearVariables clearVariables -> {}

            case BreakMacro breakMacro -> macroPlayer.breakMacro();

            case Noop noop -> {}

            case SelectHintKey selectHintKey -> hintManager.selectHintKey(eventKey);
            case UnselectHintKey unselectHintKey -> hintManager.unselectHintKey();
            // @formatter:on
        }
    }

    private void launchTargetPractice() {
        DiagnosticLogger.log("LaunchTargetPractice command received; queueing Qt action");
        QtManager.runLater(() -> {
            DiagnosticLogger.log("LaunchTargetPractice Qt action started");
            boolean opened = TargetPracticeApplication.openFromMousemaster();
            DiagnosticLogger.log("LaunchTargetPractice open result=" + opened);
            if (!opened)
                return;
            if (modeController.hasMode(Mode.TARGET_PRACTICE_MODE_NAME)) {
                try {
                    DiagnosticLogger.log("Switching to " + Mode.TARGET_PRACTICE_MODE_NAME);
                    modeController.switchMode(Mode.TARGET_PRACTICE_MODE_NAME);
                    DiagnosticLogger.log("Switched to " + Mode.TARGET_PRACTICE_MODE_NAME);
                } catch (RuntimeException e) {
                    logger.error("Unable to switch to " +
                                 Mode.TARGET_PRACTICE_MODE_NAME, e);
                    DiagnosticLogger.log("Unable to switch to " +
                                         Mode.TARGET_PRACTICE_MODE_NAME, e);
                }
            }
            else
                DiagnosticLogger.log(Mode.TARGET_PRACTICE_MODE_NAME +
                                     " not configured; leaving current mode unchanged");
        });
    }
}
