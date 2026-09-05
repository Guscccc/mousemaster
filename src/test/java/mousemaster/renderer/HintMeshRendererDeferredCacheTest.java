package mousemaster.renderer;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HintMeshRendererDeferredCacheTest {

    @Test
    void cacheGrabScheduledBeforeUpdateWaitsForFollowingUpdate() throws Exception {
        HintMeshRenderer renderer = renderer();
        Map<Object, Runnable> pending = map(renderer,
                "cacheQtHintWindowIntoPixmapRunnables");
        AtomicInteger grabs = new AtomicInteger();
        pending.put(null, grabs::incrementAndGet);

        renderer.runPendingWork();
        assertEquals(0, grabs.get());

        renderer.runPendingWork();
        assertEquals(1, grabs.get());
    }

    @Test
    void cacheGrabScheduledByDeferredBuildWaitsForFollowingUpdate() throws Exception {
        HintMeshRenderer renderer = renderer();
        Map<Object, Runnable> builds = map(renderer,
                "setUncachedHintMeshWindowRunnables");
        Map<Object, Runnable> pending = map(renderer,
                "cacheQtHintWindowIntoPixmapRunnables");
        AtomicInteger grabs = new AtomicInteger();
        builds.put(null, () -> pending.put(null, grabs::incrementAndGet));

        renderer.runPendingWork();
        assertEquals(0, grabs.get());

        renderer.runPendingWork();
        assertEquals(1, grabs.get());
    }

    private static HintMeshRenderer renderer() {
        return new HintMeshRenderer(() -> null, () -> {});
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Runnable> map(HintMeshRenderer renderer,
                                             String fieldName) throws Exception {
        Field field = HintMeshRenderer.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (Map<Object, Runnable>) field.get(renderer);
    }
}
