package mousemaster.platform.macos;

import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads and restores IOHIDSystem's latched Caps Lock state. */
final class MacosCapsLockState implements MacosCapsLockProcessor.LockState {

    private static final Logger logger = LoggerFactory.getLogger(MacosCapsLockState.class);
    private int hidSystemConnect;
    private boolean connectionAttempted;

    @Override
    public synchronized Boolean read() {
        int connect = hidSystemConnect();
        if (connect == 0)
            return null;
        byte[] state = new byte[1];
        int result = IOKit.INSTANCE.IOHIDGetModifierLockState(connect,
                IOKit.capsLockStateSelector, state);
        if (result != 0) {
            logger.debug("Unable to read Caps Lock state, IOHIDGetModifierLockState " +
                         "returned 0x" + Integer.toHexString(result));
            return null;
        }
        return state[0] != 0;
    }

    @Override
    public synchronized void set(boolean enabled) {
        int connect = hidSystemConnect();
        if (connect == 0)
            return;
        int result = IOKit.INSTANCE.IOHIDSetModifierLockState(connect,
                IOKit.capsLockStateSelector, (byte) (enabled ? 1 : 0));
        if (result != 0) {
            logger.debug("Unable to restore Caps Lock state, IOHIDSetModifierLockState " +
                         "returned 0x" + Integer.toHexString(result));
        }
    }

    private int hidSystemConnect() {
        if (connectionAttempted)
            return hidSystemConnect;
        connectionAttempted = true;
        Pointer matching = IOKit.INSTANCE.IOServiceMatching("IOHIDSystem");
        int service = IOKit.INSTANCE.IOServiceGetMatchingService(0, matching);
        if (service == 0) {
            logger.debug("Unable to find the IOHIDSystem service");
            return 0;
        }
        IntByReference connect = new IntByReference();
        // Read at runtime: a native image must not bake in the build process's task port.
        int machTaskSelf = NativeLibrary.getInstance("System")
                                        .getGlobalVariableAddress("mach_task_self_")
                                        .getInt(0);
        int result = IOKit.INSTANCE.IOServiceOpen(service, machTaskSelf,
                IOKit.paramConnectType, connect);
        IOKit.INSTANCE.IOObjectRelease(service);
        if (result != 0) {
            logger.debug("Unable to open IOHIDSystem, IOServiceOpen returned 0x" +
                         Integer.toHexString(result));
            return 0;
        }
        return hidSystemConnect = connect.getValue();
    }
}
