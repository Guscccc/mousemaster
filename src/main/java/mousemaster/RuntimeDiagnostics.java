package mousemaster;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Low-overhead process and UI telemetry used to diagnose native-memory growth.
 *
 * <p>The counters are global because Qt renderers are shared by both platforms,
 * while sampling is enabled only by a platform that supplies process memory
 * information. A normal sample is intentionally infrequent; sampling accelerates
 * when the process footprint or its growth becomes suspicious.</p>
 */
public final class RuntimeDiagnostics {

    private static final long MIB = 1024L * 1024L;
    private static final long NORMAL_INTERVAL_NANOS = Duration.ofSeconds(30).toNanos();
    private static final long ELEVATED_INTERVAL_NANOS = Duration.ofSeconds(5).toNanos();
    private static final long ELEVATED_BYTES = 512L * MIB;
    private static final long ELEVATED_GROWTH_BYTES_PER_MINUTE = 64L * MIB;
    private static final long FIRST_VMMAP_BYTES = 512L * MIB;
    private static final int MAX_VMMAP_OUTPUT_BYTES = 1024 * 1024;

    private static final AtomicLong qtEventPumps = new AtomicLong();
    private static final AtomicLong qtActions = new AtomicLong();
    private static final AtomicLong hintPaints = new AtomicLong();
    private static final AtomicLong gridPaints = new AtomicLong();
    private static final AtomicLong indicatorPaints = new AtomicLong();
    private static final AtomicLong practicePaints = new AtomicLong();
    private static final AtomicLong zoomFrames = new AtomicLong();
    private static final AtomicLong modeSwitches = new AtomicLong();
    private static final AtomicLong inputEvents = new AtomicLong();
    private static final AtomicLong inputTimeouts = new AtomicLong();
    private static final AtomicLong inputQueueDepth = new AtomicLong();
    private static final AtomicLong inputQueuePeak = new AtomicLong();
    private static final AtomicBoolean vmmapRunning = new AtomicBoolean();

    private static volatile boolean hintVisible;
    private static volatile boolean gridVisible;
    private static volatile boolean indicatorVisible;
    private static volatile boolean zoomVisible;
    private static volatile String practiceState = "closed";

    private final Platform platform;
    private final long startNanos = System.nanoTime();
    private long nextSampleNanos;
    private long previousSampleNanos;
    private ProcessMemorySnapshot previousMemory;
    private CounterSnapshot previousCounters = CounterSnapshot.capture();
    private long nextVmmapBytes = FIRST_VMMAP_BYTES;
    private boolean unavailable;

    public RuntimeDiagnostics(Platform platform) {
        this.platform = platform;
    }

    public void update(String modeName) {
        if (unavailable)
            return;
        long now = System.nanoTime();
        if (now < nextSampleNanos)
            return;
        ProcessMemorySnapshot memory = platform.processMemorySnapshot();
        if (!memory.available()) {
            unavailable = true;
            return;
        }

        CounterSnapshot counters = CounterSnapshot.capture();
        long elapsedNanos = previousSampleNanos == 0 ? 0 : now - previousSampleNanos;
        long footprintGrowthPerMinute = growthPerMinute(
                trackedBytes(memory),
                previousMemory == null ? 0 : trackedBytes(previousMemory),
                elapsedNanos);
        boolean elevated = trackedBytes(memory) >= ELEVATED_BYTES ||
                           footprintGrowthPerMinute >= ELEVATED_GROWTH_BYTES_PER_MINUTE;
        String reason = previousMemory == null ? "startup" :
                elevated ? "elevated" : "periodic";
        logSample(reason, modeName, now, memory, previousMemory,
                counters, previousCounters, footprintGrowthPerMinute);

        long trackedBytes = trackedBytes(memory);
        if (trackedBytes >= nextVmmapBytes) {
            long crossedThreshold = nextVmmapBytes;
            do
                nextVmmapBytes *= 2;
            while (nextVmmapBytes > 0 && trackedBytes >= nextVmmapBytes);
            captureVmmap(crossedThreshold, trackedBytes, modeName);
        }

        previousMemory = memory;
        previousCounters = counters;
        previousSampleNanos = now;
        nextSampleNanos = now + (elevated ? ELEVATED_INTERVAL_NANOS :
                NORMAL_INTERVAL_NANOS);
    }

    public static void qtEventPump() {
        qtEventPumps.incrementAndGet();
    }

    public static void qtAction() {
        qtActions.incrementAndGet();
    }

    public static void hintPainted() {
        hintPaints.incrementAndGet();
    }

    public static void gridPainted() {
        gridPaints.incrementAndGet();
    }

    public static void indicatorPainted() {
        indicatorPaints.incrementAndGet();
    }

    public static void practicePainted() {
        practicePaints.incrementAndGet();
    }

    public static void zoomFrameRendered() {
        zoomFrames.incrementAndGet();
    }

    public static void modeSwitched() {
        modeSwitches.incrementAndGet();
    }

    public static void inputEventQueued() {
        inputEvents.incrementAndGet();
        long depth = inputQueueDepth.incrementAndGet();
        inputQueuePeak.accumulateAndGet(depth, Math::max);
    }

    public static void inputEventDequeued() {
        inputQueueDepth.updateAndGet(value -> Math.max(0, value - 1));
    }

    public static void inputDecisionTimedOut() {
        inputTimeouts.incrementAndGet();
    }

    public static void setHintVisible(boolean visible) {
        hintVisible = visible;
    }

    public static void setGridVisible(boolean visible) {
        gridVisible = visible;
    }

    public static void setIndicatorVisible(boolean visible) {
        indicatorVisible = visible;
    }

    public static void setZoomVisible(boolean visible) {
        zoomVisible = visible;
    }

    public static void setPracticeState(String state) {
        practiceState = state;
    }

    static long growthPerMinute(long current, long previous, long elapsedNanos) {
        if (previous == 0 || elapsedNanos <= 0 || current <= previous)
            return 0;
        double minutes = elapsedNanos / (double) Duration.ofMinutes(1).toNanos();
        return (long) ((current - previous) / minutes);
    }

    private long trackedBytes(ProcessMemorySnapshot memory) {
        return Math.max(memory.physicalFootprintBytes(),
                Math.max(memory.residentBytes(), memory.compressedBytes()));
    }

    private void logSample(String reason, String modeName, long now,
                           ProcessMemorySnapshot memory,
                           ProcessMemorySnapshot previous,
                           CounterSnapshot counters,
                           CounterSnapshot previousCounterSnapshot,
                           long growthPerMinute) {
        Runtime runtime = Runtime.getRuntime();
        long javaCommitted = runtime.totalMemory();
        long javaUsed = javaCommitted - runtime.freeMemory();
        String memoryDelta = previous == null ? "none" :
                "footprint:" + mibDelta(memory.physicalFootprintBytes(),
                        previous.physicalFootprintBytes()) +
                ",resident:" + mibDelta(memory.residentBytes(), previous.residentBytes()) +
                ",compressed:" + mibDelta(memory.compressedBytes(),
                        previous.compressedBytes()) +
                ",internal:" + mibDelta(memory.internalBytes(), previous.internalBytes()) +
                ",graphics:" + mibDelta(memory.graphicsFootprintBytes(),
                        previous.graphicsFootprintBytes()) +
                ",malloc:" + mibDelta(memory.mallocDefaultInUseBytes(),
                        previous.mallocDefaultInUseBytes());
        DiagnosticLogger.log("MEMORY_SAMPLE reason=" + reason +
                " uptime=" + formatDuration(now - startNanos) +
                " mode=" + safe(modeName) +
                " growth=" + mib(growthPerMinute) + "/min" +
                " task={footprint:" + mib(memory.physicalFootprintBytes()) +
                ",footprintPeak:" + mib(memory.physicalFootprintPeakBytes()) +
                ",resident:" + mib(memory.residentBytes()) +
                ",residentPeak:" + mib(memory.residentPeakBytes()) +
                ",compressed:" + mib(memory.compressedBytes()) +
                ",compressedPeak:" + mib(memory.compressedPeakBytes()) +
                ",compressedLifetime:" + mib(memory.compressedLifetimeBytes()) +
                ",internal:" + mib(memory.internalBytes()) +
                ",internalPeak:" + mib(memory.internalPeakBytes()) +
                ",external:" + mib(memory.externalBytes()) +
                ",reusable:" + mib(memory.reusableBytes()) +
                ",device:" + mib(memory.deviceBytes()) +
                ",graphics:" + mib(memory.graphicsFootprintBytes()) +
                ",graphicsCompressed:" + mib(memory.graphicsCompressedBytes()) +
                ",media:" + mib(memory.mediaFootprintBytes()) +
                ",mediaCompressed:" + mib(memory.mediaCompressedBytes()) +
                ",mediaNoFootprint:" + mib(memory.mediaNoFootprintBytes()) +
                ",mediaNoFootprintCompressed:" +
                mib(memory.mediaNoFootprintCompressedBytes()) +
                ",graphicsNoFootprint:" + mib(memory.graphicsNoFootprintBytes()) +
                ",graphicsNoFootprintCompressed:" +
                mib(memory.graphicsNoFootprintCompressedBytes()) +
                ",virtual:" + mib(memory.virtualBytes()) + "}" +
                " mallocDefault={inUse:" + mib(memory.mallocDefaultInUseBytes()) +
                ",allocated:" + mib(memory.mallocDefaultAllocatedBytes()) + "}" +
                " java={used:" + mib(javaUsed) +
                ",committed:" + mib(javaCommitted) +
                ",max:" + mib(runtime.maxMemory()) + "}" +
                " delta={" + memoryDelta + "}" +
                " ui={hint:" + hintVisible +
                ",grid:" + gridVisible +
                ",indicator:" + indicatorVisible +
                ",zoom:" + zoomVisible +
                ",practice:" + safe(practiceState) + "}" +
                " input={queueDepth:" + inputQueueDepth.get() +
                ",queuePeak:" + inputQueuePeak.get() + "}" +
                " countersDelta={" + counters.delta(previousCounterSnapshot) + "}" +
                " countersTotal={" + counters + "}");
    }

    private void captureVmmap(long threshold, long trackedBytes, String modeName) {
        if (!Os.macos || !vmmapRunning.compareAndSet(false, true))
            return;
        Thread thread = new Thread(() -> {
            long pid = ProcessHandle.current().pid();
            DiagnosticLogger.log("MEMORY_VMMAP begin threshold=" + mib(threshold) +
                    " tracked=" + mib(trackedBytes) + " mode=" + safe(modeName) +
                    " pid=" + pid);
            try {
                Process process = new ProcessBuilder("/usr/bin/vmmap", "-summary",
                        Long.toString(pid)).redirectErrorStream(true).start();
                boolean finished = process.waitFor(20, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    DiagnosticLogger.log("MEMORY_VMMAP timed out");
                    return;
                }
                byte[] output = process.getInputStream().readNBytes(MAX_VMMAP_OUTPUT_BYTES);
                DiagnosticLogger.log("MEMORY_VMMAP exit=" + process.exitValue() +
                        System.lineSeparator() +
                        new String(output, StandardCharsets.UTF_8));
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException)
                    Thread.currentThread().interrupt();
                DiagnosticLogger.log("MEMORY_VMMAP failed", e);
            } finally {
                vmmapRunning.set(false);
            }
        }, "mousemaster-memory-vmmap");
        thread.setDaemon(true);
        thread.start();
    }

    private static String safe(String value) {
        return value == null ? "unknown" : value.replace(' ', '_');
    }

    private static String formatDuration(long nanos) {
        long seconds = TimeUnit.NANOSECONDS.toSeconds(nanos);
        return String.format(Locale.ROOT, "%02d:%02d:%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private static String mib(long bytes) {
        return String.format(Locale.ROOT, "%.1fMiB", bytes / (double) MIB);
    }

    private static String mibDelta(long current, long previous) {
        double value = (current - previous) / (double) MIB;
        return String.format(Locale.ROOT, "%+.1fMiB", value);
    }

    private record CounterSnapshot(long qtPumps, long qtActions,
                                   long hintPaints, long gridPaints,
                                   long indicatorPaints, long practicePaints,
                                   long zoomFrames, long modeSwitches,
                                   long inputEvents, long inputTimeouts) {

        static CounterSnapshot capture() {
            return new CounterSnapshot(qtEventPumps.get(),
                    RuntimeDiagnostics.qtActions.get(),
                    RuntimeDiagnostics.hintPaints.get(),
                    RuntimeDiagnostics.gridPaints.get(),
                    RuntimeDiagnostics.indicatorPaints.get(),
                    RuntimeDiagnostics.practicePaints.get(),
                    RuntimeDiagnostics.zoomFrames.get(),
                    RuntimeDiagnostics.modeSwitches.get(),
                    RuntimeDiagnostics.inputEvents.get(),
                    RuntimeDiagnostics.inputTimeouts.get());
        }

        String delta(CounterSnapshot previous) {
            return "qtPumps:" + (qtPumps - previous.qtPumps) +
                   ",qtActions:" + (qtActions - previous.qtActions) +
                   ",hintPaints:" + (hintPaints - previous.hintPaints) +
                   ",gridPaints:" + (gridPaints - previous.gridPaints) +
                   ",indicatorPaints:" +
                   (indicatorPaints - previous.indicatorPaints) +
                   ",practicePaints:" + (practicePaints - previous.practicePaints) +
                   ",zoomFrames:" + (zoomFrames - previous.zoomFrames) +
                   ",modeSwitches:" + (modeSwitches - previous.modeSwitches) +
                   ",inputEvents:" + (inputEvents - previous.inputEvents) +
                   ",inputTimeouts:" + (inputTimeouts - previous.inputTimeouts);
        }

        @Override
        public String toString() {
            return "qtPumps:" + qtPumps +
                   ",qtActions:" + qtActions +
                   ",hintPaints:" + hintPaints +
                   ",gridPaints:" + gridPaints +
                   ",indicatorPaints:" + indicatorPaints +
                   ",practicePaints:" + practicePaints +
                   ",zoomFrames:" + zoomFrames +
                   ",modeSwitches:" + modeSwitches +
                   ",inputEvents:" + inputEvents +
                   ",inputTimeouts:" + inputTimeouts;
        }
    }
}
