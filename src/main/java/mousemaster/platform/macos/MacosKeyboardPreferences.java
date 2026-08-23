package mousemaster.platform.macos;

import com.sun.jna.Pointer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads the console user's global keyboard repeat preferences even when running as root. */
final class MacosKeyboardPreferences {

    /** Apple stores these preferences in roughly 15 millisecond ticks. */
    private static final double tickSeconds = 0.015d;
    private static final int defaultInitialKeyRepeat = 15;
    private static final int defaultKeyRepeat = 2;

    record Repeat(double delaySeconds, double intervalSeconds) {}

    private MacosKeyboardPreferences() {
    }

    static Repeat repeat() {
        int initialTicks = positivePreference("InitialKeyRepeat", defaultInitialKeyRepeat);
        int intervalTicks = positivePreference("KeyRepeat", defaultKeyRepeat);
        return new Repeat(initialTicks * tickSeconds, intervalTicks * tickSeconds);
    }

    private static int positivePreference(String name, int fallback) {
        CoreFoundation coreFoundation = CoreFoundation.INSTANCE;
        Pointer key = cfString(name);
        Pointer user = cfString(consoleUser());
        Pointer value = null;
        try {
            value = coreFoundation.CFPreferencesCopyValue(key,
                    CoreFoundation.anyApplication, user, CoreFoundation.anyHost);
            if (value == null)
                return fallback;
            int[] number = new int[1];
            if (!coreFoundation.CFNumberGetValue(value, CoreFoundation.intType, number) ||
                number[0] <= 0)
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
