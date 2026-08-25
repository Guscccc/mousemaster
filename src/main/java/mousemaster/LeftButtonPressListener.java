package mousemaster;

@FunctionalInterface
public interface LeftButtonPressListener {

    LeftButtonPressListener NOOP = (x, y, pressNanos) -> { };

    void pressed(int x, int y, long pressNanos);
}
