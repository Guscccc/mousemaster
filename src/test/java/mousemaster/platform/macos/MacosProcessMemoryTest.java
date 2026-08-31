package mousemaster.platform.macos;

import mousemaster.ProcessMemorySnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MacosProcessMemoryTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void samplesCurrentTaskVmLedgers() {
        ProcessMemorySnapshot snapshot = new MacosProcessMemory().snapshot();

        assertTrue(snapshot.available());
        assertTrue(snapshot.virtualBytes() > 0);
        assertTrue(snapshot.residentBytes() > 0);
        assertTrue(snapshot.physicalFootprintBytes() > 0);
        assertTrue(snapshot.mallocDefaultAllocatedBytes() >=
                   snapshot.mallocDefaultInUseBytes());
    }
}
