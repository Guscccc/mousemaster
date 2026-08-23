package mousemaster.platform.macos;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

/**
 * IOKit services used by the macOS keyboard implementation.
 */
public interface IOKit extends Library {

    IOKit INSTANCE = Native.load("IOKit", IOKit.class);

    int paramConnectType = 1;
    int capsLockStateSelector = 1;

    Pointer IOServiceMatching(String name);

    /** The main port is 0. Consumes the matching dictionary. */
    int IOServiceGetMatchingService(int mainPort, Pointer matching);

    int IOServiceOpen(int service, int owningTask, int type, IntByReference connect);

    int IOObjectRelease(int object);

    int IOHIDGetModifierLockState(int connect, int selector, byte[] state);

    int IOHIDSetModifierLockState(int connect, int selector, byte state);

    interface IOHIDValueCallback extends Callback {
        void callback(Pointer context, int result, Pointer sender, Pointer value);
    }

    interface IOHIDDeviceCallback extends Callback {
        void callback(Pointer context, int result, Pointer sender, Pointer device);
    }

    Pointer IOHIDManagerCreate(Pointer allocator, int options);

    void IOHIDManagerSetDeviceMatching(Pointer manager, Pointer matching);

    void IOHIDManagerRegisterDeviceMatchingCallback(Pointer manager,
                                                    IOHIDDeviceCallback callback,
                                                    Pointer context);

    void IOHIDManagerRegisterDeviceRemovalCallback(Pointer manager,
                                                   IOHIDDeviceCallback callback,
                                                   Pointer context);

    void IOHIDManagerScheduleWithRunLoop(Pointer manager, Pointer runLoop,
                                         Pointer runLoopMode);

    void IOHIDManagerUnscheduleFromRunLoop(Pointer manager, Pointer runLoop,
                                           Pointer runLoopMode);

    int IOHIDManagerOpen(Pointer manager, int options);

    int IOHIDManagerClose(Pointer manager, int options);

    int IOHIDDeviceOpen(Pointer device, int options);

    int IOHIDDeviceClose(Pointer device, int options);

    void IOHIDDeviceSetInputValueMatching(Pointer device, Pointer matching);

    void IOHIDDeviceRegisterInputValueCallback(Pointer device,
                                               IOHIDValueCallback callback,
                                               Pointer context);

    void IOHIDDeviceScheduleWithRunLoop(Pointer device, Pointer runLoop,
                                        Pointer runLoopMode);

    void IOHIDDeviceUnscheduleFromRunLoop(Pointer device, Pointer runLoop,
                                          Pointer runLoopMode);

    Pointer IOHIDValueGetElement(Pointer value);

    long IOHIDValueGetIntegerValue(Pointer value);

    int IOHIDElementGetUsagePage(Pointer element);

    int IOHIDElementGetUsage(Pointer element);

}
