package mousemaster.platform.windows;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LRESULT;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinUser.HHOOK;
import com.sun.jna.platform.win32.WinUser.KBDLLHOOKSTRUCT;
import com.sun.jna.platform.win32.WinUser.LowLevelKeyboardProc;
import mousemaster.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class WindowsKeyboardHooksTest {
    private static final HWND CODE = new HWND(Pointer.createConstant(1));
    private static final HWND CLIENT = new HWND(Pointer.createConstant(2));
    private static final HWND REMOTE = new HWND(Pointer.createConstant(3));
    private static final HWND VIDEO = new HWND(Pointer.createConstant(4));
    private static final Set<App> APPS = Set.of(new App("GameViewer.exe"));
    private static final int ALT = 0xa4, RIGHT_ALT = 0xa5, E = 0x45, M = 0x4d, X = 0x58;
    private final List<String> calls = new ArrayList<>();

    // Windows calls the latest registration first. Each hook can call the
    // next one synchronously, or stop the event before the others receive it.
    private class Chain extends WindowsKeyboardHooks.SystemHooks {
        private final Map<HHOOK, LowLevelKeyboardProc> chain = new LinkedHashMap<>();
        private Iterator<LowLevelKeyboardProc> remaining;
        private HWND foreground;
        private HWND surface;
        private int installs;
        private int lookups;
        private boolean failInstall;
        private boolean failRemoval;
        private boolean held;
        private Runnable onInstall;
        private Runnable onRemove;

        @Override HWND foreground() { return foreground; }

        @Override HWND topChild(HWND window) { return surface; }

        @Override boolean shortcutHeld() { return held; }

        @Override String executableName(HWND window) {
            lookups++;
            if (window.equals(CODE))
                return "Code.exe";
            return window.equals(REMOTE) || window.equals(CLIENT) ? "gameviewer.EXE" : null;
        }

        @Override HHOOK install(LowLevelKeyboardProc proc) {
            installs++;
            if (failInstall)
                return null;
            HHOOK id = new HHOOK();
            id.setPointer(Pointer.createConstant(installs));
            chain.put(id, proc);
            if (onInstall != null)
                onInstall.run();
            return id;
        }

        @Override boolean remove(HHOOK hook) {
            if (onRemove != null)
                onRemove.run();
            return !failRemoval && chain.remove(hook) != null;
        }

        @Override LRESULT next(int code, WPARAM message, KBDLLHOOKSTRUCT info) {
            if (remaining.hasNext())
                return remaining.next().callback(code, message, info);
            calls.add("system");
            return new LRESULT(0);
        }

        long press(int vk) {
            return press(vk, 0);
        }

        long press(int vk, int flags) {
            return send(vk, flags, WinUser.WM_KEYDOWN);
        }

        long release(int vk) {
            return send(vk, 0x80, WinUser.WM_KEYUP);
        }

        long send(int vk, int flags, int message) {
            Iterator<LowLevelKeyboardProc> outer = remaining;
            remaining = new ArrayList<>(chain.values()).reversed().iterator();
            try {
                KBDLLHOOKSTRUCT event = new KBDLLHOOKSTRUCT();
                event.vkCode = vk;
                event.flags = flags;
                return next(0, new WPARAM(message), event).longValue();
            }
            finally {
                remaining = outer;
            }
        }
    }

    private final Chain chain = new Chain();
    private HHOOK clientHook;
    private boolean nested;
    private final WindowsKeyboardHooks hooks = new WindowsKeyboardHooks(chain, (code, msg, key) -> {
        calls.add((msg.intValue() == WinUser.WM_KEYUP ? "release " : "mousemaster ") + key.vkCode);
        if ("WASD".indexOf(key.vkCode) >= 0)
            return new LRESULT(1);
        if (key.vkCode == ALT || key.vkCode == E || key.vkCode == M)
            return new LRESULT(1);
        if (nested && key.vkCode == X)
            chain.press(M);
        return chain.next(code, msg, key);
    });
    private long now;

    @BeforeEach void install() {
        hooks.install();
        chain.install((code, msg, key) -> {
            if (CODE.equals(chain.foreground) && key.vkCode == RIGHT_ALT) {
                calls.add("remap");
                chain.press(ALT);
                return new LRESULT(1);
            }
            return chain.next(code, msg, key);
        });
        installClientHook();
    }

    private void installClientHook() {
        if (clientHook != null)
            assertTrue(chain.remove(clientHook));
        clientHook = chain.install((code, msg, key) -> {
            if (REMOTE.equals(chain.foreground)) {
                calls.add("client " + key.vkCode);
                if (key.vkCode != X)
                    return new LRESULT(2);
            }
            return chain.next(code, msg, key);
        });
    }

    private void focus(HWND window) {
        chain.foreground = window;
        hooks.update(now);
        hooks.update(now += 100_000_000);
    }

    @Test void optInOnlyAndNoReinstallOnIdenticalConfig() {
        focus(REMOTE);
        assertEquals(2, chain.press(ALT));
        assertEquals(0, chain.lookups);
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press(ALT));
        for (int tick = 0; tick < 100; tick++) {
            hooks.configure(APPS);
            hooks.update(now += 2_000_000L);
        }
        assertEquals(1, chain.lookups);
        assertEquals(4, chain.installs);
        assertEquals(1, chain.press(E));
        assertEquals(List.of("client 164", "mousemaster 164", "mousemaster 69"), calls);
    }

    @Test void passedKeyAndNestedClickEachHaveOneOwner() {
        hooks.configure(APPS);
        focus(REMOTE);
        nested = true;
        assertEquals(0, chain.press(X));
        assertEquals(List.of("mousemaster 88", "mousemaster 77", "client 88", "system"), calls);
    }

    @Test void remapperGetsFirstRightAltEvenBeforeTheNextUpdate() {
        hooks.configure(APPS);
        focus(REMOTE);
        chain.foreground = CODE;
        assertEquals(1, chain.press(RIGHT_ALT));
        focus(CODE);
        assertEquals(3, chain.chain.size());
        assertEquals(1, chain.press(RIGHT_ALT));
        assertEquals(List.of("remap", "mousemaster 164", "remap", "mousemaster 164"), calls);
    }

    @Test void sameProcessNewWindowAndLostFocusRestoreTheChain() {
        hooks.configure(APPS);
        focus(CLIENT);
        focus(REMOTE);
        assertEquals(5, chain.installs);
        assertEquals(4, chain.chain.size());
        focus(null);
        assertEquals(3, chain.chain.size());
        focus(REMOTE);
        assertEquals(6, chain.installs);
        hooks.configure(Set.of());
        assertEquals(2, chain.press(E));
        assertEquals(3, chain.chain.size());
        assertTrue(hooks.shutdown());
        assertEquals(2, chain.chain.size());
    }

    @Test void lateConnectionReclaimsPriorityWithoutSwitchingWindows() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press(ALT));
        hooks.update(now += 30_000_000_000L);
        installClientHook();
        chain.surface = VIDEO;
        focus(REMOTE);
        assertEquals(1, chain.press(ALT));
        assertEquals(1, chain.press(E));
        assertEquals(0, chain.press(X));
        assertEquals(4, chain.chain.size());
        assertEquals(List.of("mousemaster 164", "mousemaster 164", "mousemaster 69",
                "mousemaster 88", "client 88", "system"), calls);
    }

    @Test void connectWithoutAnyWindowChangeAndIgnoreSyntheticStartupProbe() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(0, chain.press(X, ExtendedUser32.LLKHF_INJECTED));
        hooks.update(now += 1_000_000_000);
        installClientHook();
        assertEquals(2, chain.press(ALT));
        hooks.update(now += 1_000_000_000);
        assertEquals(1, chain.press(ALT));
        assertEquals(1, chain.press(E));
        hooks.update(now += 30_000_000_000L);
        int settled = chain.installs;
        hooks.update(now += 40_000_000_000L);
        assertEquals(settled, chain.installs);
        assertEquals(4, chain.chain.size());
    }

    @ParameterizedTest
    @ValueSource(chars = {'W', 'A', 'S', 'D'})
    void movingBeforeTheClientTakesOverDoesNotCancelRecovery(char movement) {
        hooks.configure(APPS);
        focus(REMOTE);
        int key = movement;
        assertEquals(1, chain.press(key));
        assertEquals(1, chain.release(key));
        installClientHook(); // Connected without changing the foreground or the child.
        hooks.update(now += 500_000_000);
        assertEquals(1, chain.press(key));
        assertEquals(1, chain.press(key));
        assertEquals(1, chain.release(key));
        assertEquals(List.of("mousemaster " + key, "release " + key, "mousemaster " + key,
                "mousemaster " + key, "release " + key), calls);
        assertEquals(4, chain.chain.size());
    }

    @Test void keyHeldAcrossBothSidesOfAHandoffIsDeliveredOnce() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press('W'));
        chain.onInstall = () -> assertEquals(1, chain.press('W'));
        chain.onRemove = () -> assertEquals(1, chain.release('W'));
        hooks.update(now += 500_000_000);
        assertEquals(List.of("mousemaster 87", "mousemaster 87", "release 87"), calls);
        assertEquals(4, chain.chain.size());
    }

    @Test void repeatedMovementCannotCancelOrProlongTheSetupSchedule() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press('A'));
        for (long elapsed = 500_000_000; elapsed <= 32_000_000_000L; elapsed *= 2) {
            installClientHook();
            hooks.update(now + elapsed);
            assertEquals(1, chain.press('A'));
            assertEquals(4, chain.chain.size());
        }
        int installed = chain.installs;
        hooks.update(now + 60_000_000_000L);
        assertEquals(installed, chain.installs);
        assertEquals(1, chain.release('A'));
        assertEquals(9, calls.size());
    }

    @Test void failedRenewalKeepsThePreviousReleasePath() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press('D'));
        chain.failInstall = true;
        hooks.update(now += 500_000_000);
        assertEquals(1, chain.release('D'));
        assertEquals(4, chain.chain.size());
        chain.failInstall = false;
        installClientHook();
        hooks.update(now += 500_000_000);
        assertEquals(1, chain.press(ALT));
        assertEquals(List.of("mousemaster 68", "release 68", "mousemaster 164"), calls);
    }

    @Test void failedRetirementStaysInertAndCannotAccumulateHooks() {
        hooks.configure(APPS);
        focus(REMOTE);
        chain.failRemoval = true;
        hooks.update(now += 500_000_000);
        hooks.update(now += 500_000_000);
        assertEquals(5, chain.chain.size());
        assertEquals(0, chain.press(X));
        assertEquals(1, chain.press(M));
        assertEquals(List.of("mousemaster 88", "client 88", "system", "mousemaster 77"), calls);
        chain.failRemoval = false;
        hooks.update(now += 1_000_000_000L);
        assertEquals(4, chain.chain.size());
        assertTrue(hooks.shutdown());
        assertEquals(2, chain.chain.size());
    }

    @Test void retriesBackOffAndStopEvenIfNoKeyIsEverPressed() {
        hooks.configure(APPS);
        focus(REMOTE);
        for (int tick = 0; tick < 700; tick++)
            hooks.update(now += 100_000_000);
        // One initial install plus retries at 0.5, 1, 2, 4, 8, 16 and 32 seconds.
        assertEquals(4 + 7, chain.installs);
        assertEquals(4, chain.chain.size());
        hooks.update(now += 100_000_000_000L);
        assertEquals(4 + 7, chain.installs);
        focus(CODE);
        assertEquals(3, chain.chain.size());
        assertEquals(1, chain.press(RIGHT_ALT));
        assertEquals(List.of("remap", "mousemaster 164"), calls);
    }

    @Test void connectionChangeDuringDragWaitsAndCancelsOnFocusLoss() {
        hooks.configure(APPS);
        focus(REMOTE);
        assertEquals(1, chain.press(ALT));
        chain.held = true;
        chain.surface = VIDEO;
        installClientHook();
        focus(REMOTE);
        hooks.update(now += 5_000_000_000L);
        assertEquals(5, chain.installs);
        chain.held = false;
        hooks.update(now);
        assertEquals(6, chain.installs);
        assertEquals(1, chain.press(M));
        chain.surface = null;
        hooks.update(now);
        focus(CODE);
        hooks.update(now += 60_000_000_000L);
        assertEquals(6, chain.installs);
        assertEquals(3, chain.chain.size());
        assertEquals(List.of("mousemaster 164", "mousemaster 77"), calls);
    }

    @Test void transientOrUnidentifiedWindowsNeverGetPriority() {
        hooks.configure(APPS);
        chain.foreground = REMOTE;
        hooks.update(now);
        hooks.update(now += 10_000_000);
        focus(CODE);
        focus(new HWND(Pointer.createConstant(4)));
        assertEquals(3, chain.installs);
        assertEquals(0, chain.press(X));
        assertEquals(List.of("mousemaster 88", "system"), calls);
    }

    @Test void allowAnExistingShortcutOrDragToFinishBeforeChangingOrder() {
        hooks.configure(APPS);
        chain.held = true;
        focus(REMOTE);
        focus(REMOTE);
        assertEquals(3, chain.installs);
        assertEquals(1, chain.lookups);
        chain.held = false;
        hooks.update(now);
        assertEquals(4, chain.installs);
        assertEquals(1, chain.press(ALT));
    }

    @Test void failedRegistrationLeavesTheOriginalHookAndRetriesOnRefocus() {
        hooks.configure(APPS);
        chain.failInstall = true;
        focus(REMOTE);
        assertEquals(2, chain.press(ALT));
        chain.failInstall = false;
        focus(CODE);
        assertEquals(1, chain.press(M));
        focus(REMOTE);
        assertEquals(1, chain.press(E));
        assertEquals(List.of("client 164", "mousemaster 77", "mousemaster 69"), calls);
        assertTrue(hooks.shutdown());
        assertEquals(2, chain.chain.size());
    }

    @Test void failedRemovalCannotStackOrReactivateAStaleHook() {
        hooks.configure(APPS);
        focus(REMOTE);
        chain.failRemoval = true;
        focus(CODE);
        focus(REMOTE);
        assertEquals(4, chain.installs);
        assertEquals(2, chain.press(ALT));
        chain.failRemoval = false;
        focus(CODE);
        focus(REMOTE);
        assertEquals(1, chain.press(ALT));
        assertEquals(List.of("client 164", "mousemaster 164"), calls);
    }
}
