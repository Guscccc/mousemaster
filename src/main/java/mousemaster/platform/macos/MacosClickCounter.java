package mousemaster.platform.macos;

import java.util.HashMap;
import java.util.Map;

/** Assigns Quartz click states to independently created mouse down/up events. */
final class MacosClickCounter {

    private record Click(int button, int x, int y, long timeNanos, int count) {}

    private Click previousClick;
    private final Map<Integer, Integer> pressedClickCounts = new HashMap<>();

    int press(int button, int x, int y, long nowNanos, long intervalNanos,
              int maximumDistance) {
        int count = continuesSequence(button, x, y, nowNanos, intervalNanos,
                maximumDistance) && previousClick.count() < Integer.MAX_VALUE ?
                previousClick.count() + 1 : 1;
        previousClick = new Click(button, x, y, nowNanos, count);
        pressedClickCounts.put(button, count);
        return count;
    }

    int release(int button) {
        Integer count = pressedClickCounts.remove(button);
        return count == null ? 1 : count;
    }

    int pressedCount(int button) {
        return pressedClickCounts.getOrDefault(button, 1);
    }

    private boolean continuesSequence(int button, int x, int y, long nowNanos,
                                      long intervalNanos, int maximumDistance) {
        if (previousClick == null || previousClick.button() != button)
            return false;
        long elapsed = nowNanos - previousClick.timeNanos();
        if (elapsed < 0 || elapsed > Math.max(0, intervalNanos))
            return false;
        long dx = (long) x - previousClick.x();
        long dy = (long) y - previousClick.y();
        long distance = Math.max(0, maximumDistance);
        return Math.abs(dx) <= distance && Math.abs(dy) <= distance &&
               dx * dx + dy * dy <= distance * distance;
    }
}
