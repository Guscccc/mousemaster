package mousemaster;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndicatorManagerTest {

    private Indicator idleIndicator(String... properties) {
        Configuration configuration = ConfigurationParser.parse(List.of(properties),
                KeyboardLayout.keyboardLayout("00000409", null));
        return configuration.modeMap().get(Mode.IDLE_MODE_NAME).indicator().idleIndicator();
    }

    @Test
    void macroStatusPreservesNormalIndicatorAndUsesExternalFullLabel() {
        Indicator base = idleIndicator(
                "idle-mode.indicator.enabled=true",
                "idle-mode.indicator.idle.size=24",
                "idle-mode.indicator.idle.color=#123456",
                "idle-mode.indicator.idle.opacity=0.4");

        Indicator status = IndicatorManager.statusIndicator(base, "#FF00A8",
                "RECORDING @q");

        assertEquals(base.size(), status.size());
        assertEquals(base.edgeCount(), status.edgeCount());
        assertEquals(base.hexColor(), status.hexColor());
        assertEquals(base.opacity(), status.opacity());
        assertSame(base.outerOutline(), status.outerOutline());
        assertSame(base.innerOutline(), status.innerOutline());
        assertEquals(base.labelEnabled(), status.labelEnabled());
        assertEquals(base.labelText(), status.labelText());
        assertEquals("RECORDING @q", status.statusText());
        assertEquals("#FF00A8", status.statusColor());
    }

    @Test
    void macroStatusPreservesConfiguredIndicatorLabel() {
        Indicator base = idleIndicator(
                "idle-mode.indicator.enabled=true",
                "idle-mode.indicator.idle.label-text=N");

        Indicator status = IndicatorManager.statusIndicator(base, "#00B7FF",
                "REPLAYING @q");

        assertEquals("N", status.labelText());
        assertEquals(base.labelFontStyle(), status.labelFontStyle());
        assertEquals("REPLAYING @q", status.statusText());
    }
}
