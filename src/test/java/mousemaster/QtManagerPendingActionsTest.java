package mousemaster;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QtManagerPendingActionsTest {

    @Test
    void pendingActionsAddedWhileDrainingWaitForNextPump() {
        List<String> order = new ArrayList<>();
        QtManager.runLater(() -> {
            order.add("first-start");
            QtManager.runLater(() -> order.add("second"));
            QtManager.drainPendingActions();
            order.add("first-end");
        });

        QtManager.drainPendingActions();

        assertEquals(List.of("first-start", "first-end"), order);

        QtManager.drainPendingActions();

        assertEquals(List.of("first-start", "first-end", "second"), order);
    }
}
