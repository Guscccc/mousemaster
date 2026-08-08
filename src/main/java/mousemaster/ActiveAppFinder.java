package mousemaster;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.*;
import com.sun.jna.ptr.IntByReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

public class ActiveAppFinder {

    private static final Logger logger = LoggerFactory.getLogger(ActiveAppFinder.class);
    private static final long ACTIVE_APP_MIN_POLL_INTERVAL_NANOS = 5_000_000L;
    private static final long ACTIVE_APP_CACHE_DURATION_NANOS = 2_000_000_000L;

    private final IntByReference processId = new IntByReference();
    private final byte[] executableNameBytes = new byte[1024];
    String lastExecutableName;
    private String lastIgnoredExecutableName;
    private boolean lastAttemptFailed;
    private long cachedForegroundWindow;
    private App cachedActiveApp;
    private long activeAppCachedAtNanos;

    public App activeApp() {
        long now = System.nanoTime();
        if (cachedActiveApp != null &&
            now - activeAppCachedAtNanos < ACTIVE_APP_MIN_POLL_INTERVAL_NANOS)
            return cachedActiveApp;
        WinDef.HWND hwnd = User32.INSTANCE.GetForegroundWindow();
        if (hwnd == null)
            return cachedActiveApp;
        long foregroundWindow = Pointer.nativeValue(hwnd.getPointer());
        if (cachedActiveApp != null && foregroundWindow == cachedForegroundWindow &&
            now - activeAppCachedAtNanos < ACTIVE_APP_CACHE_DURATION_NANOS)
            return cachedActiveApp;
        User32.INSTANCE.GetWindowThreadProcessId(hwnd, processId);
        WinNT.HANDLE processHandle = Kernel32.INSTANCE.OpenProcess(
                Kernel32.PROCESS_QUERY_INFORMATION | Kernel32.PROCESS_VM_READ,
                false, processId.getValue());
        if (processHandle == null) {
            if (!lastAttemptFailed)
                logger.info("Unable to find the name of the active app");
            lastAttemptFailed = true;
            lastExecutableName = null;
            return null;
        }
        int executableNameLength;
        try {
            executableNameLength = ExtendedPsapi.INSTANCE.GetModuleBaseNameA(
                    processHandle, null, executableNameBytes,
                    executableNameBytes.length);
        }
        finally {
            Kernel32.INSTANCE.CloseHandle(processHandle);
        }
        if (executableNameLength == 0) {
            if (!lastAttemptFailed)
                logger.info("Unable to find the name of the active app");
            lastAttemptFailed = true;
            lastExecutableName = null;
            return null;
        }
        lastAttemptFailed = false;
        String executableName = Native.toString(executableNameBytes).replace(" ", "");
        WinDef.RECT windowRect = WindowsOverlay.windowRectExcludingShadow(hwnd);
        if (windowRect.right - windowRect.left == 0 ||
            windowRect.bottom - windowRect.top == 0) {
            if (!executableName.equals(lastIgnoredExecutableName)) {
                logger.debug(
                        "Ignoring active app change from " + lastExecutableName + " to " +
                        executableName + " because " + executableName + " is zero-sized: " +
                        windowRect);
                lastIgnoredExecutableName = executableName;
            }
            return new App(lastExecutableName);
        }
        // IsIconic can return false for some minimized/off-screen windows.
        // Use MonitorFromRect to find out if a window intersects with a monitor.
        boolean isMinimized = ExtendedUser32.INSTANCE.IsIconic(hwnd) ||
                              User32.INSTANCE.MonitorFromRect(windowRect,
                                      WinUser.MONITOR_DEFAULTTONULL) == null;
        if (isMinimized) {
            if (!executableName.equals(lastIgnoredExecutableName)) {
                logger.debug(
                        "Ignoring active app change from " + lastExecutableName + " to " +
                        executableName + " because " + executableName + " is minimized: " +
                        windowRect);
                lastIgnoredExecutableName = executableName;
            }
            return new App(lastExecutableName);
        }
        lastIgnoredExecutableName = null;
        if (!Objects.equals(executableName, lastExecutableName)) {
            logger.debug("Detected active app change from " + lastExecutableName + " to " + executableName + " " + windowRect);
            lastExecutableName = executableName;
        }
        cachedForegroundWindow = foregroundWindow;
        cachedActiveApp = new App(executableName);
        activeAppCachedAtNanos = now;
        return cachedActiveApp;
    }

}
