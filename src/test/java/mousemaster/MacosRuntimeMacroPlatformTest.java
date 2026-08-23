package mousemaster;

import mousemaster.platform.macos.MacosPlatform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MacosRuntimeMacroPlatformTest {

    @Test
    void macosOverridesRuntimeMacroHooksInsteadOfUsingPlatformNoOps() throws Exception {
        assertEquals(MacosPlatform.class,
                MacosPlatform.class.getMethod("setRuntimeMacroManager",
                        RuntimeMacroManager.class).getDeclaringClass());
        assertEquals(MacosPlatform.class,
                MacosPlatform.class.getMethod("replayRuntimeMacroInput",
                        RuntimeMacroManager.Input.class).getDeclaringClass());
    }
}
