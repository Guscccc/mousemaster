package mousemaster;

/**
 * A platform process-memory sample. Byte counts are deliberately kept raw here;
 * RuntimeDiagnostics is responsible for formatting and comparing samples.
 */
public record ProcessMemorySnapshot(
        boolean available,
        long virtualBytes,
        long residentBytes,
        long residentPeakBytes,
        long deviceBytes,
        long internalBytes,
        long internalPeakBytes,
        long externalBytes,
        long reusableBytes,
        long compressedBytes,
        long compressedPeakBytes,
        long compressedLifetimeBytes,
        long physicalFootprintBytes,
        long physicalFootprintPeakBytes,
        long mediaFootprintBytes,
        long mediaCompressedBytes,
        long mediaNoFootprintBytes,
        long mediaNoFootprintCompressedBytes,
        long graphicsFootprintBytes,
        long graphicsCompressedBytes,
        long graphicsNoFootprintBytes,
        long graphicsNoFootprintCompressedBytes,
        long mallocDefaultInUseBytes,
        long mallocDefaultAllocatedBytes) {

    private static final ProcessMemorySnapshot UNAVAILABLE =
            new ProcessMemorySnapshot(false, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    public static ProcessMemorySnapshot unavailable() {
        return UNAVAILABLE;
    }
}
