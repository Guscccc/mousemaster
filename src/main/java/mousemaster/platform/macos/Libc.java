package mousemaster.platform.macos;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

public interface Libc extends Library {

    Libc INSTANCE = Native.load("c", Libc.class);

    /** Ends the process without the C++ destructors that are Qt tearing itself down. */
    void _exit(int status);

    Pointer dispatch_queue_create(String label, Pointer attributes);

    int task_info(int targetTask, int flavor, Pointer taskInfo,
                  IntByReference taskInfoCount);

    Pointer malloc_default_zone();

    void malloc_zone_statistics(Pointer zone, Pointer statistics);

}
