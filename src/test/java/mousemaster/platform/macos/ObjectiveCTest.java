package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import mousemaster.QtManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class ObjectiveCTest {

    @Test
    @EnabledOnOs(OS.MAC)
    void canPushAndPopAutoreleasePool() {
        Pointer pool = ObjectiveC.INSTANCE.objc_autoreleasePoolPush();
        assertNotNull(pool);
        ObjectiveC.INSTANCE.objc_autoreleasePoolPop(pool);
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void nativeEventLoopScopeCanBeClosedTwice() {
        QtManager.NativeEventLoopScope scope = QtManager.nativeEventLoopScope();
        scope.close();
        scope.close();
    }

}
