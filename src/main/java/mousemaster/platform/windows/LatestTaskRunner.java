package mousemaster.platform.windows;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Runs at most one queued request and retains only the latest request received while it runs. */
final class LatestTaskRunner<T> {

    private final Consumer<Runnable> scheduler;
    private final Consumer<T> handler;
    private final AtomicReference<T> pending = new AtomicReference<>();
    private final AtomicBoolean scheduledOrRunning = new AtomicBoolean();

    LatestTaskRunner(Consumer<Runnable> scheduler, Consumer<T> handler) {
        this.scheduler = Objects.requireNonNull(scheduler);
        this.handler = Objects.requireNonNull(handler);
    }

    void submit(T request) {
        pending.set(Objects.requireNonNull(request));
        scheduleIfNeeded();
    }

    void cancel() {
        pending.set(null);
    }

    private void scheduleIfNeeded() {
        if (!scheduledOrRunning.compareAndSet(false, true))
            return;
        try {
            scheduler.accept(this::runLatest);
        }
        catch (RuntimeException | Error e) {
            scheduledOrRunning.set(false);
            throw e;
        }
    }

    private void runLatest() {
        T request = pending.getAndSet(null);
        try {
            if (request != null)
                handler.accept(request);
        }
        finally {
            scheduledOrRunning.set(false);
            if (pending.get() != null)
                scheduleIfNeeded();
        }
    }
}
