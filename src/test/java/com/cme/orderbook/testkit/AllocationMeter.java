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
     * then measures {@code measured} iterations three times and returns the smallest number of
     * bytes allocated by a run.
     *
     * <p>Why the minimum: HotSpot charges a few dozen bytes to the thread at tier-transition
     * points (observed at fixed iteration counts, e.g. ~7k, and never again across 26M packets in
     * a long probe). Those are one-off and land in at most one run. A genuine per-iteration
     * allocation of even one byte shows up as at least {@code measured} bytes in every run, so
     * requiring the minimum to be zero is still a strict guarantee.
     */
    public static long measure(final int warmup, final int measured, final Runnable body) {
        allocatedBytes(); // the first MXBean call initialises lazily; never charge that to the body
        for (int i = 0; i < warmup; i++) {
            body.run();
        }
        long min = Long.MAX_VALUE;
        for (int run = 0; run < 3; run++) {
            final long before = allocatedBytes();
            for (int i = 0; i < measured; i++) {
                body.run();
            }
            min = Math.min(min, allocatedBytes() - before);
        }
        return min;
    }
}
