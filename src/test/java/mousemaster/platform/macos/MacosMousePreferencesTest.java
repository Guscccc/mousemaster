package mousemaster.platform.macos;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosMousePreferencesTest {

    @Test
    void clickThresholdsArePositive() {
        MacosMousePreferences.Click click = MacosMousePreferences.click();
        assertTrue(click.intervalNanos() > 0);
        assertTrue(click.maximumDistance() > 0);
    }
}
