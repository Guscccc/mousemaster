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

    @Test
    void estimatesNativePixmapBackingMemory() {
        assertEquals(2048L * 1152 * 4,
                HintMeshRenderer.estimatedPixmapBytes(2048, 1152, 32));
        assertEquals(100L * 50 * 3,
                HintMeshRenderer.estimatedPixmapBytes(100, 50, 24));
        assertEquals(0, HintMeshRenderer.estimatedPixmapBytes(0, 50, 32));
    }
}
