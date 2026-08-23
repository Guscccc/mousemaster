package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosKeyboardPreferencesTest {

    @Test
    void repeatDurationsArePositive() {
        MacosKeyboardPreferences.Repeat repeat = MacosKeyboardPreferences.repeat();
        assertTrue(repeat.delaySeconds() > 0);
        assertTrue(repeat.intervalSeconds() > 0);
    }
}
