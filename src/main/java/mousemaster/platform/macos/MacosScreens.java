package mousemaster.platform.macos;

import io.qt.core.QPoint;
import io.qt.core.QRect;
import io.qt.gui.QGuiApplication;
import io.qt.gui.QScreen;
import mousemaster.Point;
import mousemaster.Rectangle;
import mousemaster.Screen;
import mousemaster.platform.Screens;

import java.util.HashSet;
import java.util.Set;

public class MacosScreens implements Screens {

    @Override
    public Set<Screen> findScreens() {
        return screens();
    }

    public static Set<Screen> screens() {
        Set<Screen> screens = new HashSet<>();
        for (QScreen qScreen : QGuiApplication.screens())
            screens.add(screen(qScreen));
        return screens;
    }

    /**
     * Returns both the full display geometry and the part where normal content is
     * visible. On macOS, {@link QScreen#availableGeometry()} excludes reserved
     * areas such as the menu bar and Dock.
     */
    public static Set<ScreenArea> screenAreas() {
        Set<ScreenArea> screenAreas = new HashSet<>();
        for (QScreen qScreen : QGuiApplication.screens())
            screenAreas.add(screenArea(qScreen));
        return screenAreas;
    }

    public static Rectangle virtualDesktopBounds() {
        return Rectangle.union(screens().stream().map(Screen::rectangle).toList());
    }

    public static Screen findActiveScreen(Point point) {
        QPoint qtPoint = new QPoint((int) point.x(), (int) point.y());
        QScreen qScreen;
        try {
            qScreen = QGuiApplication.screenAt(qtPoint);
        }
        finally {
            qtPoint.dispose();
        }
        return screen(qScreen == null ? QGuiApplication.primaryScreen() : qScreen);
    }

    private static Screen screen(QScreen qScreen) {
        QRect geometry = qScreen.geometry();
        try {
            return new Screen(
                    new Rectangle(geometry.x(), geometry.y(), geometry.width(),
                            geometry.height()),
                    (int) qScreen.logicalDotsPerInch(), qScreen.devicePixelRatio());
        }
        finally {
            geometry.dispose();
        }
    }

    private static ScreenArea screenArea(QScreen qScreen) {
        Screen screen = screen(qScreen);
        QRect availableGeometry = qScreen.availableGeometry();
        try {
            Rectangle availableRectangle =
                    new Rectangle(availableGeometry.x(), availableGeometry.y(),
                            availableGeometry.width(), availableGeometry.height())
                            .intersection(screen.rectangle());
            if (availableRectangle.isEmpty())
                availableRectangle = screen.rectangle();
            return new ScreenArea(screen, availableRectangle);
        }
        finally {
            availableGeometry.dispose();
        }
    }

    public record ScreenArea(Screen screen, Rectangle availableRectangle) {
    }

}
