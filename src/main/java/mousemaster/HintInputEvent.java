package mousemaster;

import java.util.List;

/**
 * A resolved hint input event. Consumers are expected to enable themselves only
 * for narrowly scoped activities such as target practice; this is not a global
 * keyboard event log.
 */
public record HintInputEvent(long nanoTime,
                             String modeName,
                             Key physicalKey,
                             Key resolvedKey,
                             boolean shiftPressed,
                             List<Key> sequenceBefore,
                             List<Key> sequenceAfter,
                             Outcome outcome,
                             int matchingHintCount) {

    public HintInputEvent {
        sequenceBefore = List.copyOf(sequenceBefore);
        sequenceAfter = List.copyOf(sequenceAfter);
    }

    public enum Outcome {
        PARTIAL,
        SELECTED,
        INVALID,
        UNRESOLVED,
        UNDO
    }
}
