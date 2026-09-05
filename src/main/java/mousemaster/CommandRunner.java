package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

import static mousemaster.Command.*;

public class CommandRunner {

    private static final Logger logger = LoggerFactory.getLogger(CommandRunner.class);

    private ModeController modeController;
    private final MouseManager mouseManager;
    private final GridManager gridManager;
    private final HintManager hintManager;
    private final RuntimeMacroManager runtimeMacroManager;
    private final TargetPracticeConfiguration targetPracticeConfiguration;
    private final Object targetPracticeRequestLock = new Object();
    private Boolean pendingTargetPracticeBenchmark;
    private boolean targetPracticeRequestQueued;
    private MacroPlayer macroPlayer;
    private Consumer<Runnable> inputStateUpdater = Runnable::run;

    public CommandRunner(MouseManager mouseManager, GridManager gridManager,
                         HintManager hintManager,
                         RuntimeMacroManager runtimeMacroManager) {
        this(mouseManager, gridManager, hintManager, runtimeMacroManager,
                TargetPracticeConfiguration.DEFAULT);
    }

    public CommandRunner(MouseManager mouseManager, GridManager gridManager,
                         HintManager hintManager,
                         RuntimeMacroManager runtimeMacroManager,
                         TargetPracticeConfiguration targetPracticeConfiguration) {
        this.mouseManager = mouseManager;
        this.gridManager = gridManager;
        this.hintManager = hintManager;
        this.runtimeMacroManager = runtimeMacroManager;
        this.targetPracticeConfiguration = targetPracticeConfiguration;
    }

    public void setModeController(ModeController modeController) {
        this.modeController = modeController;
    }

    public void setMacroPlayer(MacroPlayer macroPlayer) {
        this.macroPlayer = macroPlayer;
    }

    public void setInputStateUpdater(Consumer<Runnable> inputStateUpdater) {
        this.inputStateUpdater = inputStateUpdater;
    }

    public boolean runningAtomicCommand() {
        return mouseManager.jumping();
    }

    public void run(Command command, Key eventKey) {
        switch (command) {
            // @formatter:off
            case SwitchMode switchMode -> modeController.switchMode(switchMode.modeName());

            case StartMoveUp startMoveUp -> mouseManager.startMoveUp();
            case StartMoveDown startMoveDown -> mouseManager.startMoveDown();
            case StartMoveLeft startMoveLeft -> mouseManager.startMoveLeft();
            case StartMoveRight startMoveRight -> mouseManager.startMoveRight();

            case StopMoveUp stopMoveUp -> mouseManager.stopMoveUp();
            case StopMoveDown stopMoveDown -> mouseManager.stopMoveDown();
            case StopMoveLeft stopMoveLeft -> mouseManager.stopMoveLeft();
            case StopMoveRight stopMoveRight -> mouseManager.stopMoveRight();

            case PressLeft pressLeft -> mouseManager.pressLeft();
            case PressMiddle pressMiddle -> mouseManager.pressMiddle();
            case PressRight pressRight -> mouseManager.pressRight();

            case ReleaseLeft releaseLeft -> mouseManager.releaseLeft();
            case ReleaseMiddle releaseMiddle -> mouseManager.releaseMiddle();
            case ReleaseRight releaseRight -> mouseManager.releaseRight();

            case ToggleLeft toggleLeft -> mouseManager.toggleLeft();
            case ToggleMiddle toggleMiddle -> mouseManager.toggleMiddle();
            case ToggleRight toggleRight -> mouseManager.toggleRight();

            case StartWheelUp startWheelUp -> mouseManager.startWheelUp();
            case StartWheelDown startWheelDown -> mouseManager.startWheelDown();
            case StartWheelLeft startWheelLeft -> mouseManager.startWheelLeft();
            case StartWheelRight startWheelRight -> mouseManager.startWheelRight();

            case StopWheelUp stopWheelUp -> mouseManager.stopWheelUp();
            case StopWheelDown stopWheelDown -> mouseManager.stopWheelDown();
            case StopWheelLeft stopWheelLeft -> mouseManager.stopWheelLeft();
            case StopWheelRight stopWheelRight -> mouseManager.stopWheelRight();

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

            case SavePosition(String positionHistoryName) -> hintManager.saveCurrentPosition(positionHistoryName);
            case UnsavePosition(String positionHistoryName) -> hintManager.unsaveCurrentPosition(positionHistoryName);
            case ClearPositionHistory(String positionHistoryName) -> hintManager.clearPositionHistory(positionHistoryName);
            case CycleNextPosition(String positionHistoryName) -> hintManager.cyclePosition(positionHistoryName, 1);
            case CyclePreviousPosition(String positionHistoryName) -> hintManager.cyclePosition(positionHistoryName, -1);

            case LaunchTargetPractice launchTargetPractice ->
                    launchTargetPractice(launchTargetPractice.benchmark());

            case StartHintAdjustment startHintAdjustment ->
                    hintManager.startHintAdjustment();
            case AdjustHintAppearance adjustHintAppearance ->
                    hintManager.adjustHintAppearance(adjustHintAppearance.property(),
                            adjustHintAppearance.direction());
            case LockHintAdjustment lockHintAdjustment ->
                    hintManager.lockHintAdjustment();
            case CancelHintAdjustment cancelHintAdjustment ->
                    hintManager.cancelHintAdjustment();

            case MacroCommand(Macro macro, AliasResolution aliasResolution) ->
                    macroPlayer.submit(macro.resolve(aliasResolution));

            // Complex command that is manually handled by ComboWatcher and KeyManager.
            case BreakComboPreparation breakComboPreparation -> {}

            // Handled by ComboWatcher directly (it holds the mode state for mutations).
            case MutateMode mutateMode -> {}

            // Handled by ComboWatcher directly (it holds the variable state).
            case SetVariable setVariable -> {}
            case UnsetVariable unsetVariable -> {}
            case ResetVariables resetVariables -> {}

            case BreakMacro breakMacro -> {
                macroPlayer.breakMacro();
                runtimeMacroManager.breakPlayback();
            }

            case ToggleMacroRecording(String register) ->
                    runtimeMacroManager.toggleRecording(register, eventKey);
            case StartMacroRecording startMacroRecording -> {
                if (eventKey != null)
                    runtimeMacroManager.startRecording(eventKey.name(), eventKey);
            }
            case StopMacroRecording stopMacroRecording ->
                    runtimeMacroManager.stopRecording();
            case ReplayMacro(String register) -> runtimeMacroManager.replay(register);
            case ReplayMacroFromKey replayMacroFromKey -> {
                if (eventKey != null)
                    runtimeMacroManager.replay(eventKey.name());
            }
            case ReplayLastMacro replayLastMacro -> runtimeMacroManager.replayLast();

            case Noop noop -> {}

            case SelectHintKey selectHintKey ->
                    hintManager.selectHintKey(eventKey, selectHintKey.shifted());
            case UnselectHintKey unselectHintKey -> hintManager.unselectHintKey();
            // @formatter:on
        }
    }

    private void launchTargetPractice(boolean benchmark) {
        String activity = benchmark ? "target benchmark" : "target practice";
        DiagnosticLogger.log("LaunchTargetPractice command received activity=" + activity +
                             "; queueing Qt action");
        synchronized (targetPracticeRequestLock) {
            // A chord can satisfy both a generic practice combo and a more-specific
            // benchmark combo. Collapse both commands into one Qt action, preferring
            // benchmark, so a single physical press can never close then reopen.
            pendingTargetPracticeBenchmark =
                    pendingTargetPracticeBenchmark == null ? benchmark :
                            pendingTargetPracticeBenchmark || benchmark;
            if (targetPracticeRequestQueued) {
                DiagnosticLogger.log("LaunchTargetPractice coalesced activity=" +
                                     activity);
                return;
            }
            targetPracticeRequestQueued = true;
        }
        QtManager.runLater(this::runPendingTargetPracticeRequest);
    }

    private void runPendingTargetPracticeRequest() {
        boolean benchmark;
        synchronized (targetPracticeRequestLock) {
            benchmark = Boolean.TRUE.equals(pendingTargetPracticeBenchmark);
            pendingTargetPracticeBenchmark = null;
            targetPracticeRequestQueued = false;
        }
        String activity = benchmark ? "target benchmark" : "target practice";
        DiagnosticLogger.log("LaunchTargetPractice Qt action started activity=" +
                             activity);
        boolean opened = TargetPracticeApplication.openFromMousemaster(benchmark,
                targetPracticeConfiguration.benchmarkTrials());
        DiagnosticLogger.log("LaunchTargetPractice open result=" + opened +
                             " activity=" + activity);
        if (!opened)
            return;
        if (modeController.hasMode(Mode.TARGET_PRACTICE_MODE_NAME)) {
            try {
                DiagnosticLogger.log("Switching to " + Mode.TARGET_PRACTICE_MODE_NAME);
                inputStateUpdater.accept(() -> modeController.switchMode(
                        Mode.TARGET_PRACTICE_MODE_NAME));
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
    }
}
