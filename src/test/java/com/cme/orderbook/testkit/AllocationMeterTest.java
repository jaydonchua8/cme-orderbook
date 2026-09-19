package com.cme.orderbook.testkit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards the zero-allocation tests against passing vacuously. */
class AllocationMeterTest {
    static long[] sink;

    @Test
    void detectsSmallAllocations() {
        final int measured = 10_000;
        final long bytes = AllocationMeter.measure(1_000, measured, () -> sink = new long[16]);
        // a long[16] is 16 header + 128 payload = 144 bytes on 64-bit HotSpot with compressed headers
        assertTrue(bytes >= 128L * measured, "meter saw " + bytes + " bytes for " + measured + " arrays");
    }

    @Test
    void reportsZeroForPureArithmetic() {
        final long[] acc = new long[1];
        final long bytes = AllocationMeter.measure(1_000, 10_000, () -> acc[0] += acc[0] * 31 + 7);
        assertEquals(0L, bytes);
    }
}
