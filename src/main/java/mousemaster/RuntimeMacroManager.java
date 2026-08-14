package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** Records physical input and replays it through the normal input path. */
public class RuntimeMacroManager implements ModeListener {

    private static final Logger logger =
            LoggerFactory.getLogger(RuntimeMacroManager.class);
    private static final int FILE_MAGIC = 0x4D4D4143; // MMAC
    private static final int FILE_VERSION = 2;

    public enum MouseButton { LEFT, MIDDLE, RIGHT }

    public sealed interface Input permits KeyInput, MouseButtonInput, MouseWheelInput,
            MouseMoveInput {}

    public record KeyInput(Key key, boolean press) implements Input {}

    public record MouseButtonInput(MouseButton button, boolean press) implements Input {}

    public record MouseWheelInput(boolean horizontal, int delta) implements Input {}

    public record MouseMoveInput(int x, int y) implements Input {}

    record RecordedInput(Duration delay, Input input) {}

    private final Clock clock;
    private final Path storagePath;
    private final Map<String, List<RecordedInput>> macrosByRegister = new HashMap<>();
    private final Set<Key> physicallyPressedKeys = new HashSet<>();
    private final Set<Key> suppressedControlKeys = new HashSet<>();
    private final Set<Key> eatenPlaybackBreakerKeys = new HashSet<>();
    private String recordingRegister;
    private List<RecordedInput> recording;
    private Instant lastRecordedInputTime;
    private String lastReplayedRegister;
    private Playback playback;
    private final List<Input> pendingPlaybackCleanup = new ArrayList<>();
    private Consumer<Boolean> recordingStateListener = recording -> {};
    private Consumer<Boolean> replayingStateListener = replaying -> {};
    private boolean persistenceDirty;
    private boolean mouseHintMode;
    private String currentModeName;
    private HintNavigation hintNavigation;
    private KeyEvent currentPhysicalKeyEvent;

    private static class HintNavigation {
        private final Instant startTime;
        private final Set<Key> pressedKeys = new HashSet<>();
        private final Deque<MouseMoveInput> selectedDestinations = new ArrayDeque<>();

        private HintNavigation(Instant startTime) {
            this.startTime = startTime;
        }
    }

    private static class Playback {
        private final String register;
        private final List<RecordedInput> inputs;
        private int inputIndex;
        private double remainingDelay;
        private final Set<Key> pressedKeys = new HashSet<>();
        private final Set<MouseButton> pressedButtons = new HashSet<>();

        private Playback(String register, List<RecordedInput> inputs) {
            this.register = register;
            this.inputs = inputs;
            // A macro starts when replay is requested. Time spent choosing the
            // register before its first recorded action is never replayed.
            remainingDelay = 0;
        }
    }

    public RuntimeMacroManager(Clock clock, Path storagePath) {
        this.clock = clock;
        this.storagePath = storagePath;
        load();
    }

    RuntimeMacroManager(Clock clock) {
        this(clock, null);
    }

    public synchronized void setRecordingStateListener(Consumer<Boolean> listener) {
        recordingStateListener = listener;
        listener.accept(recording());
    }

    public synchronized void setReplayingStateListener(Consumer<Boolean> listener) {
        replayingStateListener = listener;
        listener.accept(replaying());
    }

    public synchronized void startRecording(String register, Key controlKey) {
        if (recordingRegister != null)
            return;
        breakPlaybackInternal();
        recordingRegister = register;
        recording = new ArrayList<>();
        lastRecordedInputTime = null;
        hintNavigation = mouseHintMode ? new HintNavigation(clock.now()) : null;
        if (controlKey != null)
            suppressedControlKeys.add(controlKey);
        recordingStateListener.accept(true);
        logger.info("Recording runtime macro @" + register);
    }

    public synchronized void stopRecording() {
        if (recordingRegister == null)
            return;
        finishHintNavigation();
        if (recording.isEmpty()) {
            logger.info("Discarded empty runtime macro recording @" + recordingRegister);
        }
        else {
            macrosByRegister.put(recordingRegister, List.copyOf(recording));
            logger.info("Recorded " + recording.size() +
                        " input event(s) in runtime macro @" + recordingRegister);
            persistenceDirty = true;
        }
        recordingRegister = null;
        recording = null;
        lastRecordedInputTime = null;
        recordingStateListener.accept(false);
    }

    public synchronized void toggleRecording(String register, Key controlKey) {
        if (recordingRegister == null)
            startRecording(register, controlKey);
        else
            stopRecording();
    }

    /** Called before a physical key goes through combo processing. */
    public synchronized boolean beforePhysicalKeyEvent(KeyEvent event) {
        currentPhysicalKeyEvent = recordingRegister == null ? null : event;
        if (event.isPress())
            physicallyPressedKeys.add(event.key());
        else
            physicallyPressedKeys.remove(event.key());

        if (event.isRelease() && eatenPlaybackBreakerKeys.remove(event.key()))
            return true;
        if (playback == null || !event.isPress())
            return false;
        PlaybackBreaker breaker = physicalPlaybackBreaker(event.key());
        if (breaker == PlaybackBreaker.NONE)
            return false;
        breakPlaybackInternal();
        if (breaker == PlaybackBreaker.CTRL_C) {
            eatenPlaybackBreakerKeys.add(event.key());
            return true;
        }
        return false;
    }

    /** Called after a physical key has gone through normal combo processing. */
    public synchronized void physicalKeyEvent(KeyEvent event) {
        try {
            if (suppressedControlKeys.contains(event.key())) {
                if (event.isRelease())
                    suppressedControlKeys.remove(event.key());
                return;
            }
            recordInput(new KeyInput(event.key(), event.isPress()));
        }
        finally {
            if (event.equals(currentPhysicalKeyEvent))
                currentPhysicalKeyEvent = null;
        }
    }

    public synchronized void physicalMouseButton(MouseButton button, boolean press) {
        recordInput(new MouseButtonInput(button, press));
    }

    public synchronized void physicalMouseWheel(boolean horizontal, int delta) {
        recordInput(new MouseWheelInput(horizontal, delta));
    }

    private enum PlaybackBreaker { NONE, ALT_E, CTRL_C, ESC }

    private PlaybackBreaker physicalPlaybackBreaker(Key key) {
        if (key.equals(Key.esc))
            return PlaybackBreaker.ESC;
        boolean altE = key.equals(Key.ofCharacter("e")) &&
                       (physicallyPressedKeys.contains(Key.leftalt) ||
                        physicallyPressedKeys.contains(Key.rightalt));
        boolean ctrlC = key.equals(Key.ofCharacter("c")) &&
                        (physicallyPressedKeys.contains(Key.leftctrl) ||
                         physicallyPressedKeys.contains(Key.rightctrl));
        if (altE)
            return PlaybackBreaker.ALT_E;
        if (ctrlC)
            return PlaybackBreaker.CTRL_C;
        return PlaybackBreaker.NONE;
    }

    private void recordInput(Input input) {
        if (recordingRegister == null)
            return;
        if (hintNavigation != null) {
            if (input instanceof KeyInput(Key key, boolean press)) {
                if (press)
                    hintNavigation.pressedKeys.add(key);
                else
                    hintNavigation.pressedKeys.remove(key);
            }
            return;
        }
        Instant now = clock.now();
        Duration delay = lastRecordedInputTime == null ? Duration.ZERO :
                Duration.between(lastRecordedInputTime, now);
        if (delay.isNegative())
            delay = Duration.ZERO;
        recording.add(new RecordedInput(delay, input));
        lastRecordedInputTime = now;
    }

    public synchronized void hintSelected(int x, int y) {
        if (hintNavigation != null)
            hintNavigation.selectedDestinations.addLast(new MouseMoveInput(x, y));
    }

    @Override
    public synchronized void modeChanged(Mode newMode) {
        boolean newMouseHintMode = newMode.hintMesh().enabled() &&
                newMode.hintMesh().mouseMovement() != HintMouseMovement.NO_MOVEMENT;
        if (recordingRegister == null) {
            mouseHintMode = newMouseHintMode;
            currentModeName = newMode.name();
            return;
        }
        boolean backspaceUndoToPreviousHintMode = hintNavigation != null &&
                mouseHintMode && newMouseHintMode &&
                !Objects.equals(currentModeName, newMode.name()) &&
                currentPhysicalKeyEvent != null && currentPhysicalKeyEvent.isPress() &&
                currentPhysicalKeyEvent.key().equals(Key.backspace);
        if (backspaceUndoToPreviousHintMode &&
            !hintNavigation.selectedDestinations.isEmpty())
            hintNavigation.selectedDestinations.removeLast();
        mouseHintMode = newMouseHintMode;
        currentModeName = newMode.name();
        if (mouseHintMode && hintNavigation == null)
            hintNavigation = new HintNavigation(clock.now());
        else if (!mouseHintMode)
            finishHintNavigation();
    }

    @Override
    public void modeTimedOut() {
        // ModeController also broadcasts the destination mode through modeChanged.
    }

    private void finishHintNavigation() {
        if (hintNavigation == null)
            return;
        HintNavigation navigation = hintNavigation;
        hintNavigation = null;
        Instant endTime = clock.now();
        Duration navigationDuration = nonNegativeDuration(navigation.startTime, endTime);
        MouseMoveInput destination = navigation.selectedDestinations.peekLast();
        if (destination != null) {
            Duration delay = lastRecordedInputTime == null ? Duration.ZERO :
                    nonNegativeDuration(lastRecordedInputTime, navigation.startTime);
            recording.add(new RecordedInput(delay, destination));
            lastRecordedInputTime = endTime;
        }
        else if (lastRecordedInputTime != null) {
            // Move the virtual recording clock forward by the omitted interval so
            // the next delay retains time outside hints but excludes time inside.
            lastRecordedInputTime = lastRecordedInputTime.plus(navigationDuration);
        }
        suppressedControlKeys.addAll(navigation.pressedKeys);
        if (currentPhysicalKeyEvent != null && currentPhysicalKeyEvent.isPress())
            suppressedControlKeys.add(currentPhysicalKeyEvent.key());
    }

    private static Duration nonNegativeDuration(Instant begin, Instant end) {
        Duration duration = Duration.between(begin, end);
        return duration.isNegative() ? Duration.ZERO : duration;
    }

    public synchronized void replay(String register) {
        if (recordingRegister != null)
            return;
        List<RecordedInput> inputs = macrosByRegister.get(register);
        if (inputs == null) {
            logger.debug("Runtime macro @" + register + " has not been recorded");
            return;
        }
        if (inputs.isEmpty()) {
            logger.info("Runtime macro @" + register + " is empty");
            return;
        }
        boolean wasReplaying = playback != null;
        playback = new Playback(register, inputs);
        lastReplayedRegister = register;
        if (!wasReplaying)
            replayingStateListener.accept(true);
        logger.info("Replaying runtime macro @" + register + " (" +
                    inputs.size() + " input event(s))");
    }

    public synchronized void replayLast() {
        if (lastReplayedRegister != null)
            replay(lastReplayedRegister);
    }

    public void update(double delta, Consumer<Input> inputExecutor) {
        while (true) {
            Input input;
            synchronized (this) {
                if (!pendingPlaybackCleanup.isEmpty()) {
                    input = pendingPlaybackCleanup.removeFirst();
                }
                else {
                if (playback == null)
                    return;
                playback.remainingDelay -= delta;
                delta = 0;
                if (playback.remainingDelay > 1e-9)
                    return;
                Playback currentPlayback = playback;
                RecordedInput recorded =
                        currentPlayback.inputs.get(currentPlayback.inputIndex++);
                input = recorded.input();
                trackPlaybackState(currentPlayback, input);
                if (currentPlayback.inputIndex == currentPlayback.inputs.size()) {
                    logger.info("Finished replaying runtime macro @" +
                                currentPlayback.register);
                    queuePlaybackCleanup(currentPlayback);
                    playback = null;
                    replayingStateListener.accept(false);
                }
                else {
                    currentPlayback.remainingDelay += seconds(
                            currentPlayback.inputs.get(currentPlayback.inputIndex).delay());
                }
                }
            }
            inputExecutor.accept(input);
        }
    }

    public synchronized void breakPlayback() {
        breakPlaybackInternal();
    }

    private void breakPlaybackInternal() {
        if (playback == null)
            return;
        logger.info("Stopped replaying runtime macro @" + playback.register);
        queuePlaybackCleanup(playback);
        playback = null;
        replayingStateListener.accept(false);
    }

    private void queuePlaybackCleanup(Playback playback) {
        for (Key key : playback.pressedKeys) {
            if (!physicallyPressedKeys.contains(key))
                pendingPlaybackCleanup.add(new KeyInput(key, false));
        }
        for (MouseButton button : playback.pressedButtons)
            pendingPlaybackCleanup.add(new MouseButtonInput(button, false));
    }

    private static void trackPlaybackState(Playback playback, Input input) {
        switch (input) {
            case KeyInput(Key key, boolean press) -> {
                if (press) playback.pressedKeys.add(key);
                else playback.pressedKeys.remove(key);
            }
            case MouseButtonInput(MouseButton button, boolean press) -> {
                if (press) playback.pressedButtons.add(button);
                else playback.pressedButtons.remove(button);
            }
            case MouseWheelInput ignored -> { }
            case MouseMoveInput ignored -> { }
        }
    }

    public synchronized boolean recording() {
        return recordingRegister != null;
    }

    public synchronized boolean replaying() {
        return playback != null;
    }

    public synchronized String recordingRegister() {
        return recordingRegister;
    }

    public synchronized String replayingRegister() {
        return playback == null ? null : playback.register;
    }

    synchronized boolean hasMacro(String register) {
        return macrosByRegister.containsKey(register);
    }

    public void flushPersistence() {
        Map<String, List<RecordedInput>> snapshot;
        synchronized (this) {
            if (!persistenceDirty || storagePath == null)
                return;
            snapshot = new HashMap<>(macrosByRegister);
            persistenceDirty = false;
        }
        try {
            Path parent = storagePath.toAbsolutePath().getParent();
            if (parent != null)
                Files.createDirectories(parent);
            Path temporary = storagePath.resolveSibling(storagePath.getFileName() + ".tmp");
            try (DataOutputStream output = new DataOutputStream(new BufferedOutputStream(
                    Files.newOutputStream(temporary)))) {
                output.writeInt(FILE_MAGIC);
                output.writeInt(FILE_VERSION);
                output.writeInt(snapshot.size());
                for (Map.Entry<String, List<RecordedInput>> entry : snapshot.entrySet()) {
                    output.writeUTF(entry.getKey());
                    output.writeInt(entry.getValue().size());
                    for (RecordedInput recorded : entry.getValue())
                        writeRecordedInput(output, recorded);
                }
            }
            try {
                Files.move(temporary, storagePath, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            }
            catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, storagePath, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        catch (IOException e) {
            synchronized (this) {
                persistenceDirty = true;
            }
            logger.error("Unable to save runtime macros to " + storagePath, e);
        }
    }

    private void load() {
        if (storagePath == null || !Files.isRegularFile(storagePath))
            return;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(storagePath)))) {
            if (input.readInt() != FILE_MAGIC)
                throw new IOException("Invalid macro file header");
            int version = input.readInt();
            if (version < 1 || version > FILE_VERSION)
                throw new IOException("Unsupported macro file version " + version);
            int registerCount = input.readInt();
            for (int registerIndex = 0; registerIndex < registerCount; registerIndex++) {
                String register = input.readUTF();
                int inputCount = input.readInt();
                List<RecordedInput> inputs = new ArrayList<>(inputCount);
                for (int inputIndex = 0; inputIndex < inputCount; inputIndex++)
                    inputs.add(readRecordedInput(input));
                macrosByRegister.put(register, List.copyOf(inputs));
            }
            logger.info("Loaded " + macrosByRegister.size() +
                        " persistent runtime macro register(s) from " + storagePath);
        }
        catch (EOFException e) {
            logger.error("Runtime macro file is truncated: " + storagePath, e);
        }
        catch (IOException | RuntimeException e) {
            logger.error("Unable to load runtime macros from " + storagePath, e);
        }
    }

    private static void writeRecordedInput(DataOutputStream output,
                                           RecordedInput recorded) throws IOException {
        output.writeLong(recorded.delay().toNanos());
        switch (recorded.input()) {
            case KeyInput(Key key, boolean press) -> {
                output.writeByte(1);
                output.writeUTF(key.name());
                output.writeBoolean(press);
            }
            case MouseButtonInput(MouseButton button, boolean press) -> {
                output.writeByte(2);
                output.writeByte(button.ordinal());
                output.writeBoolean(press);
            }
            case MouseWheelInput(boolean horizontal, int delta) -> {
                output.writeByte(3);
                output.writeBoolean(horizontal);
                output.writeInt(delta);
            }
            case MouseMoveInput(int x, int y) -> {
                output.writeByte(4);
                output.writeInt(x);
                output.writeInt(y);
            }
        }
    }

    private static RecordedInput readRecordedInput(DataInputStream input) throws IOException {
        Duration delay = Duration.ofNanos(input.readLong());
        Input recordedInput = switch (input.readUnsignedByte()) {
            case 1 -> new KeyInput(Key.ofName(input.readUTF()), input.readBoolean());
            case 2 -> {
                int ordinal = input.readUnsignedByte();
                if (ordinal >= MouseButton.values().length)
                    throw new IOException("Invalid mouse button " + ordinal);
                yield new MouseButtonInput(MouseButton.values()[ordinal],
                        input.readBoolean());
            }
            case 3 -> new MouseWheelInput(input.readBoolean(), input.readInt());
            case 4 -> new MouseMoveInput(input.readInt(), input.readInt());
            default -> throw new IOException("Invalid runtime macro input type");
        };
        return new RecordedInput(delay, recordedInput);
    }

    private static double seconds(Duration duration) {
        return duration.toNanos() / 1e9d;
    }
}
