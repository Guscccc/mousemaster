package mousemaster.platform.windows;

import mousemaster.*;

import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.ptr.IntByReference;

import java.util.HashSet;
import java.util.Set;

public class WindowsScreen {
    private static final long CACHE_DURATION_NANOS = 2_000_000_000L;
    private static volatile Set<Screen> cachedScreens = Set.of();
    private static volatile long screensCachedAtNanos;
    private static volatile Screen lastActiveScreen;

    public static Set<Screen> findScreens() {
        long now = System.nanoTime();
        Set<Screen> screens = cachedScreens;
        if (!screens.isEmpty() && now - screensCachedAtNanos < CACHE_DURATION_NANOS)
            return screens;
        synchronized (WindowsScreen.class) {
            now = System.nanoTime();
            if (!cachedScreens.isEmpty() &&
                now - screensCachedAtNanos < CACHE_DURATION_NANOS)
                return cachedScreens;
            cachedScreens = Set.copyOf(enumerateScreens());
            screensCachedAtNanos = now;
            return cachedScreens;
        }
    }

    static void invalidateCache() {
        screensCachedAtNanos = 0;
        lastActiveScreen = null;
    }

    private static Set<Screen> enumerateScreens() {
        Set<Screen> screens = new HashSet<>();
        User32.INSTANCE.EnumDisplayMonitors(null, null, new WinUser.MONITORENUMPROC() {
            @Override
            public int apply(WinUser.HMONITOR hMonitor, WinDef.HDC hdcMonitor,
                             WinDef.RECT lprcMonitor, WinDef.LPARAM dwData) {
                int scaledDpi = findScreenDpi(hMonitor, true);
                double scale = screenScale(scaledDpi);
                int dpi = (int) (scaledDpi / scale);
                screens.add(new Screen(new Rectangle(lprcMonitor.left, lprcMonitor.top,
                        lprcMonitor.right - lprcMonitor.left,
                        lprcMonitor.bottom - lprcMonitor.top), dpi,
                        scale));
                return 1;
            }
        }, null);
        return screens;
    }

    public static Screen findActiveScreen(WinDef.POINT containedPoint) {
        Screen activeScreen = lastActiveScreen;
        if (activeScreen != null &&
            System.nanoTime() - screensCachedAtNanos < CACHE_DURATION_NANOS &&
            activeScreen.rectangle().contains(containedPoint.x, containedPoint.y))
            return activeScreen;
        Set<Screen> screens = findScreens();
        if (screens.isEmpty())
            throw new IllegalStateException("No screens found");
        for (Screen screen : screens) {
            if (screen.rectangle().contains(containedPoint.x, containedPoint.y)) {
                lastActiveScreen = screen;
                return screen;
            }
        }
        Screen nearestScreen = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Screen screen : screens) {
            Rectangle rectangle = screen.rectangle();
            double distance = Rectangle.rectangleEdgeDistanceTo(
                    rectangle.x(), rectangle.y(), rectangle.width(), rectangle.height(),
                    containedPoint.x, containedPoint.y);
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearestScreen = screen;
            }
        }
        lastActiveScreen = nearestScreen;
        return nearestScreen;
    }

    private static int findScreenDpi(WinUser.HMONITOR hMonitor, boolean scaled) {
        IntByReference dpiX = new IntByReference();
        IntByReference dpiY = new IntByReference();
        // Scaled DPI (effective DPI) = Raw DPI * Scale%
        // For example, with a Display scale of 150%:
        // Scaled DPI = 96 * 150% = 144
        // For an unknown reason, at 150% scale, MDT_EFFECTIVE_DPI is 144 (correct),
        // but MDT_RAW_DPI is 51 (expected 96).
        Shcore.INSTANCE.GetDpiForMonitor(hMonitor, new Shcore.MONITOR_DPI_TYPE(
                scaled ? Shcore.MONITOR_DPI_TYPE.MDT_EFFECTIVE_DPI :
                        Shcore.MONITOR_DPI_TYPE.MDT_RAW_DPI), dpiX, dpiY);
        return dpiX.getValue();
    }

    // https://stackoverflow.com/questions/63692872/is-getscalefactorformonitor-winapi-returning-incorrect-scaling-factor
    // When running with GraalVM, and with a Display scale of 150%, GetScaleFactorForMonitor returns 140.
    // When running with Temurin, GetScaleFactorForMonitor returns 150.
    // This is apparently due to process DPI awareness, which is set to unaware when running with Temurin (??).
    private static double screenScale(int scaledDpi) {
        return scaledDpi / 96d;
    }

}
