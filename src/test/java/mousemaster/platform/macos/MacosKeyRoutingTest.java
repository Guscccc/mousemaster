package mousemaster.platform.macos;

import mousemaster.Key;
import org.junit.jupiter.api.Test;

import static mousemaster.platform.macos.MacosKeyRouting.Route.MOUSEMASTER;
import static mousemaster.platform.macos.MacosKeyRouting.Route.OPERATING_SYSTEM;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MacosKeyRoutingTest {

    private static final Key key = Key.ofName("i");

    @Test
    void mousemasterPressKeepsItsReleaseWhenCaptureStarts() {
        MacosKeyRouting routing = new MacosKeyRouting();

        assertEquals(MOUSEMASTER, routing.press(key, false));
        assertEquals(MOUSEMASTER, routing.repeat(key, true));
        assertEquals(MOUSEMASTER, routing.release(key, true));
    }

    @Test
    void capturedPressKeepsItsReleaseWhenCaptureEnds() {
        MacosKeyRouting routing = new MacosKeyRouting();

        assertEquals(OPERATING_SYSTEM, routing.press(key, true));
        assertEquals(OPERATING_SYSTEM, routing.repeat(key, false));
        assertEquals(OPERATING_SYSTEM, routing.release(key, false));
    }

    @Test
    void nextPressUsesTheNewCaptureStateAfterRelease() {
        MacosKeyRouting routing = new MacosKeyRouting();

        assertEquals(MOUSEMASTER, routing.press(key, false));
        assertEquals(MOUSEMASTER, routing.release(key, true));
        assertEquals(OPERATING_SYSTEM, routing.press(key, true));
    }

    @Test
    void shortcutKeyKeepsOperatingSystemRouteAfterModifierIsReleased() {
        MacosKeyRouting routing = new MacosKeyRouting();

        assertEquals(MOUSEMASTER, routing.press(Key.leftwin, false));
        assertEquals(OPERATING_SYSTEM, routing.press(Key.ofName("c"), true));
        assertEquals(MOUSEMASTER, routing.release(Key.leftwin, false));
        assertEquals(OPERATING_SYSTEM, routing.release(Key.ofName("c"), false));
    }
}
