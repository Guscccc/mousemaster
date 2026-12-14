package mousemaster.platform.windows;

import mousemaster.Clock;

import java.time.Instant;
import java.util.function.LongSupplier;

public class WindowsClock implements Clock {

    private final LongSupplier uptimeMillis;
    private final Instant systemStartTime;
    private final ThreadLocal<Long> keyboardHookEventRelativeTimeMillis =
            new ThreadLocal<>();

    public WindowsClock() {
        this(ExtendedKernel32.INSTANCE::GetTickCount64);
    }

    WindowsClock(LongSupplier uptimeMillis) {
        this.uptimeMillis = uptimeMillis;
        systemStartTime = Instant.now().minusMillis(uptimeMillis.getAsLong());
    }

    @Override
    public Instant now() {
        Long hookEventTime = keyboardHookEventRelativeTimeMillis.get();
        if (hookEventTime != null)
            return systemStartTime.plusMillis(hookEventTime);
        return systemStartTime.plusMillis(uptimeMillis.getAsLong());
    }

    public void setLastKeyboardHookEventRelativeTimeMillis(int eventTick) {
        long now = uptimeMillis.getAsLong();
        // KBDLLHOOKSTRUCT.time holds only the low 32 bits of uptime. Subtract
        // in 32 bits so a recent event's age survives both sign and tick wrap.
        int ageMillis = (int) now - eventTick;
        keyboardHookEventRelativeTimeMillis.set(now - ageMillis);
    }

    public void keyboardHookEventHandled() {
        keyboardHookEventRelativeTimeMillis.remove();
    }

}
