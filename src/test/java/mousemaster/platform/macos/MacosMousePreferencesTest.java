package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosMousePreferencesTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void clickThresholdsArePositive() {
        MacosMousePreferences.Click click = MacosMousePreferences.click();
        assertTrue(click.intervalNanos() > 0);
        assertTrue(click.maximumDistance() > 0);
    }
}
