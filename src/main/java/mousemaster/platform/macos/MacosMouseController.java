package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import io.qt.core.QPoint;
import io.qt.core.QRect;
import io.qt.gui.QCursor;
import io.qt.gui.QGuiApplication;
import io.qt.gui.QScreen;
import mousemaster.Point;
import mousemaster.platform.MouseController;

import java.util.LinkedHashSet;
import java.util.Set;

public class MacosMouseController implements MouseController {

    private final CoreGraphics coreGraphics = CoreGraphics.INSTANCE;
    private final Set<Integer> pressedButtons = new LinkedHashSet<>();
    private final MacosClickCounter clickCounter = new MacosClickCounter();
    private final MacosMousePreferences.Click clickPreferences =
            MacosMousePreferences.click();

    public Point findMousePosition() {
        // QCursor.pos() returns a native-backed Qt Jambi value. The polling loop calls this up
        // to one hundred times per second, so copy it to an ordinary Java value and release the
        // wrapper immediately instead of waiting for a native-image GC cycle.
        QPoint position = QCursor.pos();
        try {
            return new Point(position.x(), position.y());
        }
        finally {
            position.dispose();
        }
    }

    /**
     * A button down at the HID level that mousemaster did not press itself, which the
     * Windows mouse hook recognizes as a not injected event.
     */
    public boolean pressingPhysicalButton() {
        for (int button : new int[]{CoreGraphics.leftButton, CoreGraphics.rightButton,
                CoreGraphics.centerButton}) {
            if (!pressedButtons.contains(button) &&
                coreGraphics.CGEventSourceButtonState(CoreGraphics.hidSystemState, button))
                return true;
        }
        return false;
    }

    /** Warping bypasses pointer acceleration, so there is nothing to neutralize. */
    @Override
    public void beginMove() {
    }

    @Override
    public void endMove() {
    }

    @Override
    public void moveBy(boolean xForward, double dx, boolean yForward, double dy) {
        long deltaX = (long) dx * (xForward ? 1 : -1);
        long deltaY = (long) dy * (yForward ? 1 : -1);
        if (deltaX == 0 && deltaY == 0)
            return;
        Point position = findMousePosition();
        moveTo((long) position.x() + deltaX, (long) position.y() + deltaY);
    }

    @Override
    public void synchronousMoveTo(int x, int y) {
        moveTo(x, y);
    }

    /**
     * Warping alone leaves apps tracking the pointer unaware and does not extend a
     * selection, so the matching move event is posted too.
     */
    private void moveTo(long x, long y) {
        Point target = onScreen(x, y);
        CoreGraphics.CGPoint.ByValue point =
                new CoreGraphics.CGPoint.ByValue(target.x(), target.y());
        coreGraphics.CGWarpMouseCursorPosition(point);
        int button = pressedButtons.isEmpty() ? CoreGraphics.leftButton :
                pressedButtons.iterator().next();
        Pointer event = coreGraphics.CGEventCreateMouseEvent(null, moveEventType(), point,
                button);
        if (!pressedButtons.isEmpty())
            setClickState(event, clickCounter.pressedCount(button));
        post(event);
    }

    /** Warping accepts coordinates on no screen, so an off-screen target is brought back. */
    private Point onScreen(long x, long y) {
        Point target = new Point((int) x, (int) y);
        if (screenAt(target) != null)
            return target;
        QScreen screen = screenAt(findMousePosition());
        if (screen == null)
            screen = QGuiApplication.primaryScreen();
        QRect geometry = screen.geometry();
        try {
            return new Point(
                    Math.clamp((int) target.x(), geometry.left(), geometry.right()),
                    Math.clamp((int) target.y(), geometry.top(), geometry.bottom()));
        }
        finally {
            geometry.dispose();
        }
    }

    private static QScreen screenAt(Point point) {
        QPoint qtPoint = new QPoint((int) point.x(), (int) point.y());
        try {
            return QGuiApplication.screenAt(qtPoint);
        }
        finally {
            qtPoint.dispose();
        }
    }

    private int moveEventType() {
        if (pressedButtons.contains(CoreGraphics.leftButton))
            return CoreGraphics.leftMouseDragged;
        if (pressedButtons.contains(CoreGraphics.rightButton))
            return CoreGraphics.rightMouseDragged;
        if (pressedButtons.contains(CoreGraphics.centerButton))
            return CoreGraphics.otherMouseDragged;
        return CoreGraphics.mouseMoved;
    }

    @Override
    public void pressLeft() {
        button(CoreGraphics.leftMouseDown, CoreGraphics.leftButton, true);
    }

    @Override
    public void pressMiddle() {
        button(CoreGraphics.otherMouseDown, CoreGraphics.centerButton, true);
    }

    @Override
    public void pressRight() {
        button(CoreGraphics.rightMouseDown, CoreGraphics.rightButton, true);
    }

    @Override
    public void releaseLeft() {
        button(CoreGraphics.leftMouseUp, CoreGraphics.leftButton, false);
    }

    @Override
    public void releaseMiddle() {
        button(CoreGraphics.otherMouseUp, CoreGraphics.centerButton, false);
    }

    @Override
    public void releaseRight() {
        button(CoreGraphics.rightMouseUp, CoreGraphics.rightButton, false);
    }

    private void button(int type, int button, boolean press) {
        Point position = findMousePosition();
        int clickCount;
        if (press)
            pressedButtons.add(button);
        else
            pressedButtons.remove(button);
        if (press) {
            clickCount = clickCounter.press(button, (int) position.x(), (int) position.y(),
                    System.nanoTime(), clickPreferences.intervalNanos(),
                    clickPreferences.maximumDistance());
        }
        else
            clickCount = clickCounter.release(button);
        Pointer event = coreGraphics.CGEventCreateMouseEvent(null, type,
                new CoreGraphics.CGPoint.ByValue(position.x(), position.y()), button);
        setClickState(event, clickCount);
        post(event);
    }

    private void setClickState(Pointer event, int clickCount) {
        coreGraphics.CGEventSetIntegerValueField(event, CoreGraphics.mouseEventClickState,
                clickCount);
    }

    @Override
    public void wheelHorizontallyBy(boolean forward, double delta) {
        wheelBy(0, forward ? -(int) delta : (int) delta);
    }

    @Override
    public void wheelVerticallyBy(boolean forward, double delta) {
        wheelBy(forward ? -(int) delta : (int) delta, 0);
    }

    /** Wheel 1 is the vertical axis and wheel 2 the horizontal one, and both grow the
     * opposite way from Windows: a positive delta scrolls up and left. */
    private void wheelBy(int vertical, int horizontal) {
        if (vertical == 0 && horizontal == 0)
            return;
        post(coreGraphics.CGEventCreateScrollWheelEvent2(null,
                CoreGraphics.scrollEventUnitPixel, 2, vertical, horizontal, 0));
    }

    @Override
    public void showCursor() {
        coreGraphics.CGDisplayShowCursor(coreGraphics.CGMainDisplayID());
    }

    @Override
    public void hideCursor() {
        coreGraphics.CGDisplayHideCursor(coreGraphics.CGMainDisplayID());
    }

    /** The private CGS cursor API is inert on macOS 26, so the indicator is drawn in a window. */
    @Override
    public boolean supportsRenderAsCursor() {
        return false;
    }

    private void post(Pointer event) {
        coreGraphics.CGEventPost(CoreGraphics.hidEventTap, event);
        CoreFoundation.INSTANCE.CFRelease(event);
    }

}
