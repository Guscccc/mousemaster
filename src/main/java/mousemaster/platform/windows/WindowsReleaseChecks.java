package mousemaster.platform.windows;

import mousemaster.Key;

import java.util.HashSet;
import java.util.Set;

/** A swallowed key-up can leave Windows holding a key. Check it once, unless
 * a newer press or a forwarded release has already superseded it. */
final class WindowsReleaseChecks {

    private final Set<Key> pending = new HashSet<>();

    void record(Key key, boolean release, boolean eaten) {
        if (release && eaten)
            pending.add(key);
        else
            pending.remove(key);
    }

    Set<Key> takePending() {
        Set<Key> keys = Set.copyOf(pending);
        pending.clear();
        return keys;
    }
}
