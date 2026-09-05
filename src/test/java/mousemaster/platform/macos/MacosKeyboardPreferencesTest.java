package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosKeyboardPreferencesTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void repeatDurationsArePositive() {
        MacosKeyboardPreferences.Repeat repeat = MacosKeyboardPreferences.repeat();
        assertTrue(repeat.delaySeconds() > 0);
        assertTrue(repeat.intervalSeconds() > 0);
    }
}
