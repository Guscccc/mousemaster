package mousemaster.platform.macos;

import com.sun.jna.Pointer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads the console user's mouse preferences even when running as root. */
final class MacosMousePreferences {

    private static final double defaultClickIntervalSeconds = 0.5d;
    /** macOS does not expose its click-distance threshold as a user preference. */
    private static final int defaultMaximumClickDistance = 5;

    record Click(long intervalNanos, int maximumDistance) {}

    private MacosMousePreferences() {
    }

    static Click click() {
        double intervalSeconds = positivePreference(
                "com.apple.mouse.doubleClickThreshold", defaultClickIntervalSeconds);
        return new Click(Math.round(intervalSeconds * 1e9),
                defaultMaximumClickDistance);
    }

    private static double positivePreference(String name, double fallback) {
        CoreFoundation coreFoundation = CoreFoundation.INSTANCE;
        Pointer key = cfString(name);
        Pointer user = cfString(consoleUser());
        Pointer value = null;
        try {
            value = coreFoundation.CFPreferencesCopyValue(key,
                    CoreFoundation.anyApplication, user, CoreFoundation.anyHost);
            if (value == null)
                return fallback;
            double[] number = new double[1];
            if (!coreFoundation.CFNumberGetValue(value, CoreFoundation.doubleType, number) ||
                !Double.isFinite(number[0]) || number[0] <= 0)
                return fallback;
            return number[0];
        }
        finally {
            if (value != null)
                coreFoundation.CFRelease(value);
            coreFoundation.CFRelease(user);
            coreFoundation.CFRelease(key);
        }
    }

    private static Pointer cfString(String value) {
        return CoreFoundation.INSTANCE.CFStringCreateWithCString(null, value,
                CoreFoundation.utf8Encoding);
    }

    private static String consoleUser() {
        try {
            return Files.getOwner(Path.of("/dev/console")).getName();
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
