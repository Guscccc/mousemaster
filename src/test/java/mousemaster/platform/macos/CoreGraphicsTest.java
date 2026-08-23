package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledOnOs(OS.MAC)
class CoreGraphicsTest {

    @Test
    void readsMouseEventLocationByValue() {
        CoreGraphics.CGPoint.ByValue expected =
                new CoreGraphics.CGPoint.ByValue(123, 456);
        Pointer event = CoreGraphics.INSTANCE.CGEventCreateMouseEvent(
                null, CoreGraphics.mouseMoved, expected, CoreGraphics.leftButton);
        try {
            CoreGraphics.CGPoint.ByValue actual =
                    CoreGraphics.INSTANCE.CGEventGetLocation(event);
            assertEquals(expected.x, actual.x);
            assertEquals(expected.y, actual.y);
        }
        finally {
            CoreFoundation.INSTANCE.CFRelease(event);
        }
    }
}
