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

}
