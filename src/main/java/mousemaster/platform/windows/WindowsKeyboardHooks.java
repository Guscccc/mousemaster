package mousemaster.platform.windows;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LRESULT;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinUser.HHOOK;
import com.sun.jna.platform.win32.WinUser.KBDLLHOOKSTRUCT;
import com.sun.jna.platform.win32.WinUser.LowLevelKeyboardProc;
import mousemaster.App;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.Set;

import static mousemaster.platform.windows.WindowsVirtualKey.*;

/** Keep the original hook in place so other remappers regain their order on focus loss. */
final class WindowsKeyboardHooks {

    private static final Logger logger = LoggerFactory.getLogger(WindowsKeyboardHooks.class);
    // A remote client may install its hook from the activation handler itself.
    private static final long ACTIVATION_NANOS = 75_000_000L;
    // A key can arrive before the client installs another hook on connection.
    // Keep the bounded setup schedule independent of keyboard activity.
    private static final long FIRST_RETRY_NANOS = 500_000_000L;
    private static final long LAST_RETRY_NANOS = 32_000_000_000L;

    static class SystemHooks {
        private static final DWORD CHILD = new DWORD(User32.GW_CHILD);
        private static final WindowsVirtualKey[] SHORTCUT_KEYS = {
                VK_SHIFT, VK_CONTROL, VK_MENU, VK_LWIN, VK_RWIN, VK_TAB,
                VK_LBUTTON, VK_MBUTTON, VK_RBUTTON
        };

        HWND foreground() {
            return User32.INSTANCE.GetForegroundWindow();
        }

        HWND topChild(HWND window) {
            return User32.INSTANCE.GetWindow(window, CHILD);
        }

        boolean shortcutHeld() {
            for (WindowsVirtualKey key : SHORTCUT_KEYS)
                if (User32.INSTANCE.GetAsyncKeyState(key.virtualKeyCode) < 0)
                    return true;
            return false;
        }

        String executableName(HWND window) {
            return WindowsActiveAppFinder.executableName(window);
        }

        HHOOK install(LowLevelKeyboardProc proc) {
            return User32.INSTANCE.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL,
                    proc, Kernel32.INSTANCE.GetModuleHandle(null), 0);
        }

        boolean remove(HHOOK hook) {
            return User32.INSTANCE.UnhookWindowsHookEx(hook);
        }

        LRESULT next(int code, WPARAM message, KBDLLHOOKSTRUCT info) {
            return ExtendedUser32.INSTANCE.CallNextHookEx(null, code, message, info);
        }
    }

    private final SystemHooks system;
    private final LowLevelKeyboardProc handle;
    // JNA callbacks must stay strongly reachable for the lifetime of each hook.
    private final LowLevelKeyboardProc originalCallback = this::original;
    private final PriorityHook first = new PriorityHook();
    private final PriorityHook second = new PriorityHook();
    private HHOOK originalHook;
    private PriorityHook active;
    private Set<App> apps = Set.of();
    private HWND observed;
    private HWND child;
    private long observedAt;
    private long nextAttempt;
    private boolean inPriority;

    WindowsKeyboardHooks(SystemHooks system, LowLevelKeyboardProc handle) {
        this.system = system;
        this.handle = handle;
    }

    void install() {
        originalHook = system.install(originalCallback);
        if (originalHook == null)
            throw new IllegalStateException("Unable to install keyboard hook " + Native.getLastError());
    }

    void configure(Set<App> apps) {
        if (this.apps.equals(apps))
            return;
        this.apps = Set.copyOf(apps);
        clearPriority();
    }

    // Runs on the keyboard thread, outside hook dispatch. Match on window
    // changes only. Never continuously compete with other hooks.
    void update(long now) {
        if (apps.isEmpty() || originalHook == null)
            return;
        HWND window = system.foreground();
        if (!Objects.equals(window, observed)) {
            boolean cleared = clearPriority();
            observed = window;
            observedAt = now;
            if (window != null && cleared) {
                String name = system.executableName(window);
                if (name != null && apps.stream().anyMatch(app -> name.equalsIgnoreCase(app.executableName()))) {
                    child = system.topChild(window);
                    nextAttempt = ACTIVATION_NANOS;
                }
            }
            return;
        }
        if (nextAttempt == 0 && active == null)
            return;
        // A new video surface can appear in the same foreground window.
        // Only compare handles. No remote content or window text is needed.
        HWND currentChild = system.topChild(window);
        if (!Objects.equals(currentChild, child)) {
            child = currentChild;
            nextAttempt = ACTIVATION_NANOS;
            observedAt = now;
        }
        long age = now - observedAt;
        if (nextAttempt == 0 || age < nextAttempt)
            return;
        // Avoid changing precedence halfway through a shortcut or drag.
        // A modifier might already belong to the client when it takes focus.
        if (system.shortcutHeld())
            return;
        if (!window.equals(system.foreground()))
            return;
        nextAttempt = nextRetry(age);
        refreshPriority();
    }

    private static long nextRetry(long age) {
        // Skip missed deadlines after a slow update or a long-held modifier.
        for (long delay = FIRST_RETRY_NANOS; delay <= LAST_RETRY_NANOS; delay *= 2)
            if (age < delay)
                return delay;
        return 0;
    }

    private LRESULT original(int code, WPARAM message, KBDLLHOOKSTRUCT info) {
        // Both callbacks run on the same thread. CallNextHookEx can reach the
        // original hook before the priority callback returns.
        if (code < 0 || inPriority)
            return system.next(code, message, info);
        return handle.callback(code, message, info);
    }

    private LRESULT priority(int code, WPARAM message, KBDLLHOOKSTRUCT info) {
        // Focus may have left the client since the last update. In that case
        // let the intervening hooks (e.g. a VS Code remapper) go first.
        boolean previous = inPriority;
        inPriority = code >= 0 && observed != null && observed.equals(system.foreground());
        try {
            return inPriority ? handle.callback(code, message, info)
                              : system.next(code, message, info);
        }
        finally {
            inPriority = previous;
        }
    }

    // Install first so a held movement key keeps its release path even if
    // registration fails. Only one callback may dispatch at any given time.
    private void refreshPriority() {
        PriorityHook previous = active;
        PriorityHook next = previous == first ? second : first;
        if (!next.remove())
            return;
        next.hook = system.install(next.callback);
        if (next.hook == null) {
            logger.warn("Could not prioritize the keyboard hook (error {})", Native.getLastError());
            return;
        }
        active = next;
        if (previous != null)
            previous.remove();
        logger.debug("Prioritized the keyboard hook for the foreground window");
    }

    private final class PriorityHook {
        private HHOOK hook;
        private final LowLevelKeyboardProc callback = (code, message, info) ->
                active == this ? priority(code, message, info) : system.next(code, message, info);

        boolean remove() {
            if (hook == null)
                return true;
            if (!system.remove(hook)) {
                // Keep the handle for cleanup. This callback only forwards
                // events until removal succeeds and the slot can be reused.
                logger.warn("Unable to remove priority keyboard hook (error {})", Native.getLastError());
                return false;
            }
            hook = null;
            return true;
        }
    }

    private boolean clearPriority() {
        nextAttempt = 0;
        observed = null;
        child = null;
        active = null;
        boolean removedFirst = first.remove();
        boolean removedSecond = second.remove();
        return removedFirst && removedSecond;
    }

    boolean shutdown() {
        boolean cleared = clearPriority();
        boolean removed = originalHook == null || system.remove(originalHook);
        originalHook = null;
        return cleared && removed;
    }
}
