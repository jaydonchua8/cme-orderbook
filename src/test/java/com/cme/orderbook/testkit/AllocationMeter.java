package com.cme.orderbook.testkit;

import java.lang.management.ManagementFactory;

/** Measures bytes allocated on the current thread via HotSpot's per-thread allocation counter. */
public final class AllocationMeter {
    private static final com.sun.management.ThreadMXBean THREADS =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    static {
        THREADS.setThreadAllocatedMemoryEnabled(true);
    }

    private AllocationMeter() {
    }

    public static long allocatedBytes() {
        return THREADS.getCurrentThreadAllocatedBytes();
    }

    /**
     * Runs {@code warmup} iterations to let the JIT settle and any lazy initialisation happen,
     * then measures {@code measured} iterations and returns bytes allocated by them.
     *
     * <p>The measurement loop is executed twice and the second run reported: the first time a
     * loop crosses the tiered-compilation thresholds HotSpot charges ~100 bytes to the thread
     * (observed once, never again), which would otherwise mask as a false positive. A genuine
     * per-iteration allocation shows up identically in both runs.
     */
    public static long measure(final int warmup, final int measured, final Runnable body) {
        allocatedBytes(); // the first MXBean call initialises lazily; never charge that to the body
        for (int i = 0; i < warmup; i++) {
            body.run();
        }
        long result = 0;
        for (int run = 0; run < 2; run++) {
            final long before = allocatedBytes();
            for (int i = 0; i < measured; i++) {
                body.run();
            }
            result = allocatedBytes() - before;
        }
        return result;
    }
}
