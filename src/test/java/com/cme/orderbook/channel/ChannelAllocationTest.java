package com.cme.orderbook.channel;

import com.cme.orderbook.testkit.AllocationMeter;
import com.cme.orderbook.testkit.Md;
import com.cme.orderbook.testkit.StreamGenerator;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The full steady-state path — channel sequencing, decode, book apply — allocates nothing. */
class ChannelAllocationTest {

    @Test
    void syncedChannelAllocatesNothingPerPacket() {
        final int[] sids = {1, 2, 3};
        final StreamGenerator gen = new StreamGenerator(7, sids, 10).generate(64);
        final MarketDataChannel ch = new MarketDataChannel();
        for (final int sid : sids) {
            ch.subscribe(sid, 10, 2);
        }
        final byte[] snap = gen.snapshotAfter(0);
        ch.onSnapshotPacket(new UnsafeBuffer(snap), 0, snap.length);

        final UnsafeBuffer[] packets = new UnsafeBuffer[gen.packetCount()];
        for (int i = 0; i < packets.length; i++) {
            packets[i] = new UnsafeBuffer(gen.packet(i + 1));
        }
        final byte[] resetBytes = Md.channelReset(0, 0);
        final UnsafeBuffer reset = new UnsafeBuffer(resetBytes);

        // Each iteration: a ChannelReset (seq 0) then the 64-packet stream (seq 1..64) with packet 1
        // delivered twice — live apply, duplicate drop and reset paths are all covered.
        final Runnable iteration = () -> {
            ch.onIncrementalPacket(reset, 0, resetBytes.length);
            ch.onIncrementalPacket(packets[0], 0, packets[0].capacity());
            for (final UnsafeBuffer p : packets) {
                ch.onIncrementalPacket(p, 0, p.capacity());
            }
        };

        final int iterations = 2_000 + 3 * 5_000; // warm-up plus three measured runs
        final long bytes = AllocationMeter.measure(2_000, 5_000, iteration);
        assertEquals(0L, bytes, "bytes allocated by the synced channel path");
        assertEquals(ChannelState.SYNCED, ch.state());
        assertEquals(0, ch.builder().inconsistentEntries());
        assertEquals(iterations, ch.stats().channelResets());
        // the reset (seq 0) is first classified as a duplicate, then honoured; the very first one
        // arrived while still recovering and was not
        assertEquals(2L * iterations - 1, ch.stats().duplicatePackets());
        assertEquals((long) iterations * packets.length, ch.stats().packetsApplied());
        assertEquals(0, ch.stats().sequenceGaps());
    }
}
