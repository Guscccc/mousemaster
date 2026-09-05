package mousemaster.renderer;

/** Builds an external antialiased outline from a premultiplied BGRA glyph raster. */
final class HintRasterOutline {

    private HintRasterOutline() {
    }

    static byte[] create(byte[] source, int width, int height, int rgba, int penWidth) {
        byte[] outline = new byte[source.length];
        if (width <= 0 || height <= 0 || penWidth <= 0)
            return outline;

        double radius = penWidth / 2d;
        int reach = (int) Math.ceil(radius);
        int diameter = reach * 2 + 1;
        int[] offsetsX = new int[diameter * diameter];
        int[] offsetsY = new int[offsetsX.length];
        int[] coverages = new int[offsetsX.length];
        int offsetCount = 0;
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dx = -reach; dx <= reach; dx++) {
                double coverage = Math.min(1, Math.max(0,
                        radius + 1 - Math.hypot(dx, dy)));
                if (coverage == 0)
                    continue;
                offsetsX[offsetCount] = dx;
                offsetsY[offsetCount] = dy;
                coverages[offsetCount] = (int) Math.round(coverage * 255);
                offsetCount++;
            }
        }

        int colorAlpha = rgba >>> 24;
        int red = rgba >>> 16 & 0xFF;
        int green = rgba >>> 8 & 0xFF;
        int blue = rgba & 0xFF;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int pixel = (y * width + x) * 4;
                int sourceAlpha = source[pixel + 3] & 0xFF;
                int expandedAlpha = sourceAlpha;
                for (int offset = 0; offset < offsetCount; offset++) {
                    int neighborX = x + offsetsX[offset];
                    int neighborY = y + offsetsY[offset];
                    if (neighborX < 0 || neighborX >= width ||
                        neighborY < 0 || neighborY >= height)
                        continue;
                    int neighborAlpha = source[(neighborY * width + neighborX) * 4 + 3] & 0xFF;
                    int candidate = (neighborAlpha * coverages[offset] + 127) / 255;
                    expandedAlpha = Math.max(expandedAlpha, candidate);
                }
                int alpha = (Math.max(0, expandedAlpha - sourceAlpha) * colorAlpha + 127) / 255;
                outline[pixel] = (byte) ((blue * alpha + 127) / 255);
                outline[pixel + 1] = (byte) ((green * alpha + 127) / 255);
                outline[pixel + 2] = (byte) ((red * alpha + 127) / 255);
                outline[pixel + 3] = (byte) alpha;
            }
        }
        return outline;
    }

    /** Area-reduces a premultiplied BGRA raster by an integer factor. */
    static byte[] downsample(byte[] source, int width, int height, int factor) {
        if (factor <= 0 || width % factor != 0 || height % factor != 0)
            throw new IllegalArgumentException("Raster dimensions must be divisible by factor");
        int targetWidth = width / factor;
        int targetHeight = height / factor;
        byte[] target = new byte[targetWidth * targetHeight * 4];
        int sampleCount = factor * factor;
        for (int targetY = 0; targetY < targetHeight; targetY++) {
            for (int targetX = 0; targetX < targetWidth; targetX++) {
                int targetPixel = (targetY * targetWidth + targetX) * 4;
                for (int channel = 0; channel < 4; channel++) {
                    int sum = 0;
                    for (int sampleY = 0; sampleY < factor; sampleY++) {
                        int sourceY = targetY * factor + sampleY;
                        for (int sampleX = 0; sampleX < factor; sampleX++) {
                            int sourceX = targetX * factor + sampleX;
                            sum += source[(sourceY * width + sourceX) * 4 + channel] & 0xFF;
                        }
                    }
                    target[targetPixel + channel] =
                            (byte) ((sum + sampleCount / 2) / sampleCount);
                }
            }
        }
        return target;
    }
}
