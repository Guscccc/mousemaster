package mousemaster.platform.macos;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

public interface CoreFoundation extends Library {

    CoreFoundation INSTANCE = Native.load("CoreFoundation", CoreFoundation.class);

    int utf8Encoding = 0x08000100;

    Pointer CFStringCreateWithCString(Pointer allocator, String string, int encoding);

    Pointer CFDictionaryGetValue(Pointer dictionary, Pointer key);

    boolean CFBooleanGetValue(Pointer value);

    int doubleType = 13;
    int intType = 9;

    Pointer CFNumberCreate(Pointer allocator, int type, int[] value);

    boolean CFNumberGetValue(Pointer number, int type, double[] value);

    boolean CFNumberGetValue(Pointer number, int type, int[] value);

    Pointer CFDictionaryCreateMutable(Pointer allocator, long capacity,
                                      Pointer keyCallbacks, Pointer valueCallbacks);

    void CFDictionarySetValue(Pointer dictionary, Pointer key, Pointer value);

    long CFArrayGetCount(Pointer array);

    Pointer CFArrayGetValueAtIndex(Pointer array, long index);

    boolean CFStringGetCString(Pointer string, byte[] buffer, long size, int encoding);

    Pointer CFDataGetBytePtr(Pointer data);

    /** kCFPreferencesAnyHost is a global variable, not a function. */
    Pointer anyHost = NativeLibrary.getInstance("CoreFoundation")
                                   .getGlobalVariableAddress("kCFPreferencesAnyHost")
                                   .getPointer(0);

    Pointer anyApplication = NativeLibrary.getInstance("CoreFoundation")
                                          .getGlobalVariableAddress(
                                                  "kCFPreferencesAnyApplication")
                                          .getPointer(0);

    /** kCFRunLoopCommonModes is a global CFStringRef. */
    Pointer commonModes = NativeLibrary.getInstance("CoreFoundation")
                                       .getGlobalVariableAddress("kCFRunLoopCommonModes")
                                       .getPointer(0);

    /** Addresses of exported callback structs, rather than pointers stored in globals. */
    Pointer typeDictionaryKeyCallbacks =
            NativeLibrary.getInstance("CoreFoundation")
                         .getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks");

    Pointer typeDictionaryValueCallbacks =
            NativeLibrary.getInstance("CoreFoundation")
                         .getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks");

    /**
     * Reading another user's preference: running as root, the current user is root, whose
     * keyboard layout is not the one being typed on.
     */
    Pointer CFPreferencesCopyValue(Pointer key, Pointer applicationId, Pointer userName,
                                   Pointer hostName);

    Pointer CFRetain(Pointer ref);

    void CFRelease(Pointer ref);

    Pointer CFMachPortCreateRunLoopSource(Pointer allocator, Pointer port, long order);

    Pointer CFRunLoopGetCurrent();

    void CFRunLoopAddSource(Pointer runLoop, Pointer source, Pointer mode);

    void CFRunLoopRun();

    void CFRunLoopStop(Pointer runLoop);

    void CFMachPortInvalidate(Pointer port);

}
