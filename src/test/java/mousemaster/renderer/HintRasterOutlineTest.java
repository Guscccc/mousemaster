package mousemaster.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HintRasterOutlineTest {

    @Test
    void twoPixelStrokeSurroundsButNeverCoversTheGlyph() {
        int width = 5, height = 5;
        byte[] glyph = new byte[width * height * 4];
        glyph[(2 * width + 2) * 4 + 3] = (byte) 255;

        byte[] outline = HintRasterOutline.create(glyph, width, height,
                0xFF102030, 2);

        assertEquals(0, alpha(outline, width, 2, 2));
        assertEquals(255, alpha(outline, width, 2, 1));
        assertEquals(149, alpha(outline, width, 1, 1));
        assertEquals(0, alpha(outline, width, 2, 0));
    }

    @Test
    void outputColorIsPremultipliedAndHonorsOpacity() {
        int width = 3, height = 3;
        byte[] glyph = new byte[width * height * 4];
        glyph[(1 * width + 1) * 4 + 3] = (byte) 255;

        byte[] outline = HintRasterOutline.create(glyph, width, height,
                0x80102040, 2);
        int pixel = (0 * width + 1) * 4;

        assertEquals(32, outline[pixel] & 0xFF);
        assertEquals(16, outline[pixel + 1] & 0xFF);
        assertEquals(8, outline[pixel + 2] & 0xFF);
        assertEquals(128, outline[pixel + 3] & 0xFF);
    }

    @Test
    void downsamplesPremultipliedPixelsWithAreaCoverage() {
        byte[] source = new byte[4 * 4];
        source[0] = (byte) 200;
        source[1] = (byte) 100;
        source[2] = (byte) 40;
        source[3] = (byte) 240;

        byte[] result = HintRasterOutline.downsample(source, 2, 2, 2);

        assertEquals(50, result[0] & 0xFF);
        assertEquals(25, result[1] & 0xFF);
        assertEquals(10, result[2] & 0xFF);
        assertEquals(60, result[3] & 0xFF);
    }

    private static int alpha(byte[] image, int width, int x, int y) {
        return image[(y * width + x) * 4 + 3] & 0xFF;
    }
}
