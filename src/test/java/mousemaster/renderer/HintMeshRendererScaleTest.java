package mousemaster.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HintMeshRendererScaleTest {

    @Test
    void convertsLogicalCropToRetinaPixmapSourcePixels() {
        HintMeshRenderer.PixmapSourceRect backing =
                HintMeshRenderer.backingPixelRect(3, 5, 20, 30, 2d);

        assertEquals(6d, backing.x());
        assertEquals(10d, backing.y());
        assertEquals(40d, backing.width());
        assertEquals(60d, backing.height());

        HintMeshRenderer.PixmapSourceRect standard =
                HintMeshRenderer.backingPixelRect(3, 5, 20, 30, 1d);
        assertEquals(3d, standard.x());
        assertEquals(5d, standard.y());
        assertEquals(20d, standard.width());
        assertEquals(30d, standard.height());
    }
}
