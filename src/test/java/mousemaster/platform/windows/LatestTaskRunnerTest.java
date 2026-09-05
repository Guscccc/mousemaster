package mousemaster.platform.windows;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LatestTaskRunnerTest {

    @Test
    void keepsOnlyLatestRequestBeforeRun() {
        Deque<Runnable> scheduled = new ArrayDeque<>();
        List<Integer> handled = new ArrayList<>();
        LatestTaskRunner<Integer> runner = new LatestTaskRunner<>(scheduled::add, handled::add);

        runner.submit(1);
        runner.submit(2);
        runner.submit(3);

        assertEquals(1, scheduled.size());
        scheduled.remove().run();
        assertEquals(List.of(3), handled);
    }

    @Test
    void keepsOnlyLatestRequestReceivedWhileRunning() {
        Deque<Runnable> scheduled = new ArrayDeque<>();
        List<Integer> handled = new ArrayList<>();
        @SuppressWarnings("unchecked")
        LatestTaskRunner<Integer>[] runner = new LatestTaskRunner[1];
        runner[0] = new LatestTaskRunner<>(scheduled::add, value -> {
            handled.add(value);
            if (value == 1) {
                runner[0].submit(2);
                runner[0].submit(3);
            }
        });

        runner[0].submit(1);
        scheduled.remove().run();

        assertEquals(List.of(1), handled);
        assertEquals(1, scheduled.size());
        scheduled.remove().run();
        assertEquals(List.of(1, 3), handled);
    }

    @Test
    void cancelMakesScheduledRequestANoOp() {
        Deque<Runnable> scheduled = new ArrayDeque<>();
        List<Integer> handled = new ArrayList<>();
        LatestTaskRunner<Integer> runner = new LatestTaskRunner<>(scheduled::add, handled::add);

        runner.submit(1);
        runner.cancel();
        scheduled.remove().run();

        assertEquals(List.of(), handled);
    }
}
