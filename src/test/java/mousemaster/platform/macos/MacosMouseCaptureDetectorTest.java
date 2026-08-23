package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;

import static mousemaster.platform.macos.MacosMouseCaptureDetector.Observation.ABSOLUTE_MOVEMENT;
import static mousemaster.platform.macos.MacosMouseCaptureDetector.Observation.INCONCLUSIVE;
import static mousemaster.platform.macos.MacosMouseCaptureDetector.Observation.RELATIVE_CAPTURE;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MacosMouseCaptureDetectorTest {

    @Test
    void fixedLocationWithOppositeDeltasDetectsRelativeMouseCapture() {
        MacosMouseCaptureDetector detector = new MacosMouseCaptureDetector();

        assertEquals(INCONCLUSIVE, detector.mouseMoved(500, 400, 0, 0));
        assertEquals(INCONCLUSIVE, detector.mouseMoved(500, 400, 8, 0));
        assertEquals(RELATIVE_CAPTURE, detector.mouseMoved(500, 400, -8, 0));
    }

    @Test
    void fixedLocationInOneDirectionCanBeScreenEdge() {
        MacosMouseCaptureDetector detector = new MacosMouseCaptureDetector();

        assertEquals(INCONCLUSIVE, detector.mouseMoved(1000, 400, 0, 0));
        assertEquals(INCONCLUSIVE, detector.mouseMoved(1000, 400, 20, 0));
        assertEquals(INCONCLUSIVE, detector.mouseMoved(1000, 400, 20, 0));
    }

    @Test
    void normalAbsoluteMovementDoesNotDetectCapture() {
        MacosMouseCaptureDetector detector = new MacosMouseCaptureDetector();

        assertEquals(INCONCLUSIVE, detector.mouseMoved(500, 400, 0, 0));
        assertEquals(ABSOLUTE_MOVEMENT, detector.mouseMoved(508, 400, 8, 0));
        assertEquals(ABSOLUTE_MOVEMENT, detector.mouseMoved(500, 400, -8, 0));
    }

    @Test
    void absoluteMovementEndsCapture() {
        MacosMouseCaptureDetector detector = new MacosMouseCaptureDetector();
        detector.mouseMoved(500, 400, 0, 0);
        detector.mouseMoved(500, 400, 8, 0);
        assertEquals(RELATIVE_CAPTURE, detector.mouseMoved(500, 400, -8, 0));

        assertEquals(ABSOLUTE_MOVEMENT, detector.mouseMoved(501, 400, 1, 0));
    }
}
