package mousemaster.platform.macos;

import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import mousemaster.DiagnosticLogger;
import mousemaster.ProcessMemorySnapshot;

/** Reads the current task's macOS VM ledgers without invoking an external tool. */
final class MacosProcessMemory {

    private static final int TASK_VM_INFO = 22;
    // Revision 3 ends after the media/graphics/neural ledgers and is available on
    // every macOS release supported by this build. natural_t is four bytes.
    private static final int TASK_VM_INFO_REV3_COUNT = 84;
    private static final long TASK_VM_INFO_REV3_BYTES =
            TASK_VM_INFO_REV3_COUNT * Integer.BYTES;
    private static final long MALLOC_STATISTICS_BYTES = 32;

    private final Memory taskInfo = new Memory(TASK_VM_INFO_REV3_BYTES);
    private final Memory mallocStatistics = new Memory(MALLOC_STATISTICS_BYTES);
    private final int machTaskSelf;
    private final Pointer defaultMallocZone;
    private boolean errorLogged;

    MacosProcessMemory() {
        // Read at runtime: a native image must not bake in the build process's task port.
        machTaskSelf = NativeLibrary.getInstance("System")
                                    .getGlobalVariableAddress("mach_task_self_")
                                    .getInt(0);
        defaultMallocZone = Libc.INSTANCE.malloc_default_zone();
    }

    synchronized ProcessMemorySnapshot snapshot() {
        try {
            taskInfo.clear();
            IntByReference count = new IntByReference(TASK_VM_INFO_REV3_COUNT);
            int result = Libc.INSTANCE.task_info(machTaskSelf, TASK_VM_INFO,
                    taskInfo, count);
            if (result != 0) {
                logErrorOnce("task_info(TASK_VM_INFO) returned 0x" +
                        Integer.toHexString(result));
                return ProcessMemorySnapshot.unavailable();
            }

            mallocStatistics.clear();
            if (defaultMallocZone != null)
                Libc.INSTANCE.malloc_zone_statistics(defaultMallocZone,
                        mallocStatistics);

            return new ProcessMemorySnapshot(true,
                    u64(0),   // virtual_size
                    u64(16),  // resident_size
                    u64(24),  // resident_size_peak
                    u64(32),  // device
                    u64(48),  // internal
                    u64(56),  // internal_peak
                    u64(64),  // external
                    u64(80),  // reusable
                    u64(120), // compressed
                    u64(128), // compressed_peak
                    u64(136), // compressed_lifetime
                    u64(144), // phys_footprint
                    u64(168), // ledger_phys_footprint_peak
                    u64(240), // ledger_tag_media_footprint
                    u64(248), // ledger_tag_media_footprint_compressed
                    u64(256), // ledger_tag_media_nofootprint
                    u64(264), // ledger_tag_media_nofootprint_compressed
                    u64(272), // ledger_tag_graphics_footprint
                    u64(280), // ledger_tag_graphics_footprint_compressed
                    u64(288), // ledger_tag_graphics_nofootprint
                    u64(296), // ledger_tag_graphics_nofootprint_compressed
                    mallocU64(8),  // size_in_use
                    mallocU64(24)  // size_allocated
            );
        } catch (Throwable e) {
            if (!errorLogged) {
                errorLogged = true;
                DiagnosticLogger.log("Unable to sample macOS process memory", e);
            }
            return ProcessMemorySnapshot.unavailable();
        }
    }

    private long u64(long offset) {
        return Math.max(0, taskInfo.getLong(offset));
    }

    private long mallocU64(long offset) {
        return defaultMallocZone == null ? 0 :
                Math.max(0, mallocStatistics.getLong(offset));
    }

    private void logErrorOnce(String message) {
        if (errorLogged)
            return;
        errorLogged = true;
        DiagnosticLogger.log("Unable to sample macOS process memory: " + message);
    }
}
