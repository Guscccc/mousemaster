package mousemaster.platform.windows;

import mousemaster.*;
import mousemaster.Clock;

import java.time.Instant;

public class WindowsClock implements Clock {

    private static final Instant systemStartTime;

    static {
        long uptimeMillis = ExtendedKernel32.INSTANCE.GetTickCount64();
        Instant now = Instant.now();
        systemStartTime = now.minusMillis(uptimeMillis);
    }

    private final ThreadLocal<Long> keyboardHookEventRelativeTimeMillis =
            new ThreadLocal<>();

    @Override
    public Instant now() {
        Long hookEventTime = keyboardHookEventRelativeTimeMillis.get();
        if (hookEventTime != null)
            return systemStartTime.plusMillis(hookEventTime);
        return systemStartTime.plusMillis(ExtendedKernel32.INSTANCE.GetTickCount64());
    }

    public void setLastKeyboardHookEventRelativeTimeMillis(long lastKeyboardHookEventRelativeTimeMillis) {
        keyboardHookEventRelativeTimeMillis.set(lastKeyboardHookEventRelativeTimeMillis);
    }

    public void keyboardHookEventHandled() {
        keyboardHookEventRelativeTimeMillis.remove();
    }

}
