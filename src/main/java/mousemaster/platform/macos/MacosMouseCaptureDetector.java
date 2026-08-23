package mousemaster.platform.macos;

/**
 * Detects the documented Core Graphics relative-mouse pattern: while an application has
 * disconnected the physical mouse from the cursor, absolute event locations stay constant but
 * mouse deltas continue to change. Requiring deltas in opposite directions avoids mistaking a
 * cursor pushed against a screen edge for captured input.
 */
final class MacosMouseCaptureDetector {

    enum Observation {
        INCONCLUSIVE,
        ABSOLUTE_MOVEMENT,
        RELATIVE_CAPTURE
    }

    private static final double locationTolerance = 0.01;
    private static final long minimumStationaryDelta = 12;
    private static final int negative = 1;
    private static final int positive = 2;

    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
    private int xDirections;
    private int yDirections;
    private long stationaryDelta;

    Observation mouseMoved(double x, double y, long deltaX, long deltaY) {
        if (Double.isNaN(lastX) || locationChanged(x, y)) {
            boolean initialized = !Double.isNaN(lastX);
            lastX = x;
            lastY = y;
            xDirections = 0;
            yDirections = 0;
            stationaryDelta = 0;
            return initialized ? Observation.ABSOLUTE_MOVEMENT : Observation.INCONCLUSIVE;
        }
        if (deltaX == 0 && deltaY == 0)
            return Observation.INCONCLUSIVE;
        xDirections |= direction(deltaX);
        yDirections |= direction(deltaY);
        stationaryDelta += Math.abs(deltaX) + Math.abs(deltaY);
        if (stationaryDelta >= minimumStationaryDelta &&
            (xDirections == (negative | positive) ||
             yDirections == (negative | positive))) {
            return Observation.RELATIVE_CAPTURE;
        }
        return Observation.INCONCLUSIVE;
    }

    private boolean locationChanged(double x, double y) {
        return Math.abs(x - lastX) > locationTolerance ||
               Math.abs(y - lastY) > locationTolerance;
    }

    private static int direction(long delta) {
        if (delta < 0)
            return negative;
        if (delta > 0)
            return positive;
        return 0;
    }

    void reset() {
        lastX = Double.NaN;
        lastY = Double.NaN;
        xDirections = 0;
        yDirections = 0;
        stationaryDelta = 0;
    }
}
