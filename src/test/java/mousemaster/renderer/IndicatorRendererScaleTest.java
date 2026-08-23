package mousemaster.renderer;

import mousemaster.Os;
import mousemaster.Rectangle;
import mousemaster.Screen;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IndicatorRendererScaleTest {

    @Test
    void usesLogicalGeometryOnMacosAndPhysicalGeometryElsewhere() {
        Screen retinaScreen = new Screen(new Rectangle(0, 0, 2048, 1152), 96, 2d);

        assertEquals(Os.macos ? 1d : 2d,
                IndicatorRenderer.qtGeometryScale(retinaScreen));
    }
}
