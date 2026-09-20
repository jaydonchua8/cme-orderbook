package com.cme.orderbook.channel;

import com.cme.orderbook.book.InstrumentBook;
import com.cme.orderbook.book.MbpBookBuilder;
import com.cme.orderbook.testkit.Md;
import com.cme.orderbook.testkit.StreamGenerator;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.cme.orderbook.testkit.BookAssert.assertEmpty;
import static com.cme.orderbook.testkit.BookAssert.assertLevels;
import static com.cme.orderbook.testkit.BookAssert.assertSameBook;
import static com.cme.orderbook.testkit.BookAssert.lvl;
import static com.cme.orderbook.testkit.Md.deleteBid;
import static com.cme.orderbook.testkit.Md.increment;
import static com.cme.orderbook.testkit.Md.newBid;
import static com.cme.orderbook.testkit.Md.snapBid;
import static com.cme.orderbook.testkit.Md.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sequence tracking and recovery. Streams come from {@link StreamGenerator}; after every recovery
 * the channel's books must equal the generator's truth, i.e. what an uninterrupted feed produces.
 */
class MarketDataChannelTest {
    static final int A = 11;
    static final int B = 22;
    static final int[] AB = {A, B};

    /** Records listener callbacks as strings for order assertions. */
    static final class Recorder implements ChannelListener {
        final List<String> events = new ArrayList<>();

        @Override
        public void onRecoveryStarted(final RecoveryReason reason, final long expectedSeq, final long receivedSeq) {
            events.add("recover " + reason + " expected=" + expectedSeq + " got=" + receivedSeq);
        }

        @Override
        public void onRecoveryComplete(final long first, final long last, final int replayed) {
            events.add("synced first=" + first + " last=" + last + " replayed=" + replayed);
        }

        @Override
        public void onChannelReset(final long seqNum) {
            events.add("reset seq=" + seqNum);
        }
    }

    static final class Harness {
        final Recorder listener = new Recorder();
        final MarketDataChannel ch;
        final StreamGenerator gen;

        Harness(final StreamGenerator gen) {
            this(gen, MarketDataChannel.DEFAULT_BUFFER_PACKETS);
        }

        Harness(final StreamGenerator gen, final int bufferPackets) {
            this.gen = gen;
            ch = new MarketDataChannel(new MbpBookBuilder(), listener, bufferPackets, MarketDataChannel.DEFAULT_SLOT_BYTES);
            for (final int sid : gen.securityIds()) {
                ch.subscribe(sid, gen.depth(), 2);
            }
        }

        void inc(final byte[] p) {
            ch.onIncrementalPacket(new UnsafeBuffer(p), 0, p.length);
        }

        void inc(final long seq) {
            inc(gen.packet(seq));
        }

        void inc(final long from, final long to) {
            for (long s = from; s <= to; s++) {
                inc(s);
            }
        }

        void snap(final byte[] p) {
            ch.onSnapshotPacket(new UnsafeBuffer(p), 0, p.length);
        }

        void snapAfter(final long seq) {
            snap(gen.snapshotAfter(seq));
        }

        void assertMatchesTruth() {
            assertEquals(ChannelState.SYNCED, ch.state(), () -> "state; " + ch.stats());
            for (final int sid : gen.securityIds()) {
                assertSameBook(gen.truth(sid), ch.book(sid));
            }
        }
    }

    static StreamGenerator stream(final long seed, final int packets) {
        return new StreamGenerator(seed, AB, 5).generate(packets);
    }

    // ------------------------------------------------------------------ cold start

    @Test
    void coldStartBuffersIncrementsUntilSnapshotThenReplays() {
        final Harness h = new Harness(stream(1, 10));
        assertEquals(ChannelState.RECOVERING, h.ch.state());

        h.inc(1, 6);
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals(6, h.ch.bufferedPackets());
        assertEmpty(h.ch.book(A).bids());
        assertEmpty(h.ch.book(B).bids());

        h.snapAfter(3); // covers everything before packet 1 (nothing) and more: L=3 >= 1-1
        h.inc(7, 10);
        h.assertMatchesTruth();
        assertEquals(List.of(
            "recover COLD_START expected=-1 got=-1",
            "synced first=1 last=6 replayed=6"), h.listener.events);
        assertEquals(6, h.ch.stats().packetsReplayed());
        assertEquals(4, h.ch.stats().packetsApplied());
        assertTrue(h.ch.builder().staleEntries() > 0, "entries from packets 1..3 were dropped by RptSeq");
        assertEquals(0, h.ch.builder().inconsistentEntries());
    }

    @Test
    void coldStartSnapshotBeforeAnyPacketCompletesOnFirstPacket() {
        final Harness h = new Harness(stream(2, 5));
        h.snapAfter(2);
        assertEquals(ChannelState.RECOVERING, h.ch.state(), "nothing buffered yet, cannot place expectedSeq");
        assertEquals(0, h.ch.instrumentsAwaitingSnapshot());

        h.inc(3); // first buffered = 3, floor 2: snapshot at 2 is exactly sufficient
        assertEquals(ChannelState.SYNCED, h.ch.state());
        assertEquals(4, h.ch.expectedSeq());
        h.inc(4, 5);
        h.assertMatchesTruth();
    }

    @Test
    void coldStartSnapshotTooOldForFirstPacketIsInvalidated() {
        final Harness h = new Harness(stream(3, 6));
        h.snapAfter(1);
        h.inc(4); // floor 3 > 1: snapshot cannot cover packets 2..3
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals(2, h.ch.instrumentsAwaitingSnapshot());
        assertEquals(2, h.ch.stats().snapshotsInvalidated());

        h.snapAfter(2);
        assertEquals(2, h.ch.stats().snapshotsRejectedStale());
        h.snapAfter(3);
        h.inc(5, 6);
        h.assertMatchesTruth();
    }

    // ------------------------------------------------------------------ steady state

    @Test
    void steadyStateAppliesInOrderAndDropsDuplicates() {
        final Harness h = new Harness(stream(4, 12));
        h.snapAfter(0);
        h.inc(1);
        assertEquals(ChannelState.SYNCED, h.ch.state());
        // A/B feed arbitration: every packet arrives twice, sometimes the dup is late
        for (long s = 2; s <= 12; s++) {
            h.inc(s);
            h.inc(s);
            if (s > 3) {
                h.inc(s - 2);
            }
        }
        h.assertMatchesTruth();
        assertEquals(12, h.ch.stats().packetsApplied() + h.ch.stats().packetsReplayed());
        assertEquals(11 + 9, h.ch.stats().duplicatePackets());
        assertEquals(0, h.ch.stats().sequenceGaps());
        assertEquals(13, h.ch.expectedSeq());
    }

    // ------------------------------------------------------------------ gaps

    @Test
    void gapMidStreamRecoversFromSnapshotTakenAtLossPoint() {
        final Harness h = new Harness(stream(5, 12));
        h.snapAfter(0);
        h.inc(1, 5);
        assertEquals(ChannelState.SYNCED, h.ch.state());
        // packet 6 is lost
        h.inc(7, 9);
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals(3, h.ch.bufferedPackets());
        assertEquals(1, h.ch.stats().sequenceGaps());

        h.snapAfter(6); // exchange took the snapshot right after the lost packet
        h.inc(10, 12);
        h.assertMatchesTruth();
        assertEquals(List.of(
            "recover COLD_START expected=-1 got=-1",
            "synced first=1 last=1 replayed=1",
            "recover SEQUENCE_GAP expected=6 got=7",
            "synced first=7 last=9 replayed=3"), h.listener.events);
    }

    @Test
    void gapRecoversFromLaterSnapshotWithReplayFilteredByRptSeq() {
        final Harness h = new Harness(stream(6, 12));
        h.snapAfter(0);
        h.inc(1, 5);
        h.inc(7, 10); // 6 lost
        final long staleBefore = h.ch.builder().staleEntries();
        h.snapAfter(9); // snapshot already reflects 7..9; only 10 has anything new
        h.inc(11, 12);
        h.assertMatchesTruth();
        assertTrue(h.ch.builder().staleEntries() > staleBefore, "replayed entries covered by the snapshot were dropped");
        assertEquals(1 + 4, h.ch.stats().packetsReplayed(), "cold-start replay of packet 1, then 7..10");
    }

    @Test
    void snapshotTakenBeforeTheLossCannotRepairIt() {
        final Harness h = new Harness(stream(7, 10));
        h.snapAfter(0);
        h.inc(1, 5);
        h.inc(7, 8); // 6 lost
        h.snapAfter(5); // predates the loss: does not contain packet 6
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals(2, h.ch.stats().snapshotsRejectedStale());
        assertEquals(2, h.ch.instrumentsAwaitingSnapshot());

        h.snapAfter(6);
        h.inc(9, 10);
        h.assertMatchesTruth();
    }

    @Test
    void secondGapDuringRecoveryRestartsBufferingAndInvalidatesOldSnapshots() {
        final Harness h = new Harness(stream(8, 14));
        h.snapAfter(0);
        h.inc(1, 5);
        h.inc(7);                   // 6 lost, floor = 6
        h.snap(h.gen.snapshotAfter(6, A)); // A accepted, B still awaited
        assertEquals(1, h.ch.instrumentsAwaitingSnapshot());

        h.inc(9);                   // 8 lost too: buffer restarts at 9, floor = 8
        assertEquals(1, h.ch.bufferedPackets());
        assertEquals(2, h.ch.instrumentsAwaitingSnapshot(), "A's snapshot at 6 no longer covers the loss of 8");
        assertEquals(1, h.ch.stats().snapshotsInvalidated());

        h.snap(h.gen.snapshotAfter(7, A)); // still too old
        assertEquals(1, h.ch.stats().snapshotsRejectedStale());
        h.snap(h.gen.snapshotAfter(8, A));
        h.snap(h.gen.snapshotAfter(8, B));
        h.inc(10, 14);
        h.assertMatchesTruth();
        assertEquals("recover GAP_DURING_RECOVERY expected=8 got=9", h.listener.events.get(3));
        assertEquals("synced first=9 last=9 replayed=1", h.listener.events.get(4));
    }

    @Test
    void bufferOverflowRestartsAndStillRecovers() {
        final Harness h = new Harness(stream(9, 20), 3);
        h.snapAfter(0);
        h.inc(1, 5);
        h.inc(7, 10); // 6 lost; buffer holds 7,8,9 then overflows on 10 -> restart with 10 only
        assertEquals(1, h.ch.stats().bufferOverflows());
        assertEquals(1, h.ch.bufferedPackets());

        h.snapAfter(8);  // floor is now 9
        assertEquals(2, h.ch.stats().snapshotsRejectedStale());
        h.snapAfter(9);
        h.inc(11, 20);
        h.assertMatchesTruth();
    }

    @Test
    void duplicatesDuringRecoveryAreDropped() {
        final Harness h = new Harness(stream(10, 10));
        h.snapAfter(0);
        h.inc(1, 5);
        h.inc(7);
        h.inc(7);
        h.inc(8);
        h.inc(7);
        assertEquals(2, h.ch.bufferedPackets());
        assertEquals(2, h.ch.stats().duplicatePackets());
        h.snapAfter(6);
        h.inc(9, 10);
        h.assertMatchesTruth();
    }

    @Test
    void recoveryWaitsForEverySubscribedInstrument() {
        final Harness h = new Harness(stream(11, 8));
        h.inc(1, 4);
        h.snap(h.gen.snapshotAfter(2, A));
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals(1, h.ch.instrumentsAwaitingSnapshot());
        h.snap(h.gen.snapshotAfter(4, A)); // a fresher one for A replaces, does not double count
        assertEquals(1, h.ch.instrumentsAwaitingSnapshot());
        h.snap(h.gen.snapshotAfter(3, B));
        h.inc(5, 8);
        h.assertMatchesTruth();
    }

    // ------------------------------------------------------------------ book inconsistency

    @Test
    void inconsistentIncrementTriggersRecovery() {
        final Harness h = new Harness(stream(12, 8));
        h.snapAfter(0);
        h.inc(1, 5);
        // a packet claiming to delete bid level 5 of A when the book is shallower than that
        final long bogusRpt = h.ch.book(A).rptSeq() + 1;
        h.inc(increment(6, 0, deleteBid(A, 5, 0, bogusRpt)));
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        assertEquals("recover INCONSISTENT_BOOK expected=6 got=6", h.listener.events.get(2));

        h.inc(7);           // floor = 6
        h.snapAfter(5);
        assertEquals(2, h.ch.stats().snapshotsRejectedStale());
        h.snapAfter(6);
        h.inc(8);
        h.assertMatchesTruth();
    }

    // ------------------------------------------------------------------ channel reset

    @Test
    void channelResetWhileSyncedClearsBooksAndRestartsSequence() {
        final Harness h = new Harness(stream(13, 5));
        h.snapAfter(0);
        h.inc(1, 5);
        h.assertMatchesTruth();

        h.inc(Md.channelReset(1, 0)); // seq 1 would look like a duplicate; must still be honoured
        assertEquals(ChannelState.SYNCED, h.ch.state());
        assertEquals(2, h.ch.expectedSeq());
        assertEmpty(h.ch.book(A).bids());
        assertEmpty(h.ch.book(B).offers());
        assertEquals(0, h.ch.book(A).rptSeq());
        assertEquals(1, h.ch.stats().channelResets());

        h.inc(increment(2, 0, newBid(A, 1, 100, 5, 1, 1)));
        assertLevels(h.ch.book(A).bids(), lvl(100, 5, 1));
        assertEquals(3, h.ch.expectedSeq());
    }

    @Test
    void channelResetWhileRecoveringSyncsImmediately() {
        final Harness h = new Harness(stream(14, 6));
        h.snapAfter(0);
        h.inc(1, 3);
        h.inc(5, 6); // 4 lost
        assertEquals(ChannelState.RECOVERING, h.ch.state());
        h.inc(Md.channelReset(1, 0));
        assertEquals(ChannelState.SYNCED, h.ch.state());
        assertEquals(0, h.ch.bufferedPackets());
        assertEquals(2, h.ch.expectedSeq());
        assertEmpty(h.ch.book(A).bids());
    }

    @Test
    void channelResetArrivingWhileBufferingDiscardsTheBufferAndSyncs() {
        final Harness h = new Harness(stream(15, 4));
        h.snapAfter(0);
        h.inc(1, 2);
        h.inc(4); // 3 lost
        assertEquals(1, h.ch.bufferedPackets());
        h.inc(Md.channelReset(5, 0)); // everything before the reset is moot, including the loss
        assertEquals(ChannelState.SYNCED, h.ch.state());
        assertEquals(0, h.ch.bufferedPackets());
        assertEquals(6, h.ch.expectedSeq());
        h.inc(increment(6, 0, newBid(A, 1, 777, 1, 1, 1)));
        assertLevels(h.ch.book(A).bids(), lvl(777, 1, 1));
        assertEmpty(h.ch.book(B).bids());
        assertEquals(1, h.ch.stats().channelResets());
        assertEquals(0, h.ch.stats().snapshotsRejectedStale());
    }

    // ------------------------------------------------------------------ snapshot feed edge cases

    @Test
    void snapshotsIgnoredWhenSyncedAndForUnknownInstruments() {
        final Harness h = new Harness(stream(16, 3));
        h.snap(snapshot(1, 999, 0, 3, 1, snapBid(1, 1, 1, 1)));
        assertEquals(1, h.ch.stats().snapshotsIgnored());
        h.snapAfter(0);
        h.inc(1, 3);
        h.assertMatchesTruth();
        h.snap(h.gen.snapshotAfter(1, A)); // would corrupt the book if applied
        assertEquals(2, h.ch.stats().snapshotsIgnored());
        h.assertMatchesTruth();
    }

    @Test
    void snapshotFeedForwardJumpIsCountedNotFatal() {
        final Harness h = new Harness(stream(17, 3));
        h.snap(h.gen.snapshotAfter(0, A)); // generator snapshot packets carry increasing seq numbers
        h.snap(h.gen.snapshotAfter(1, B)); // skips the ones captured in between
        assertEquals(1, h.ch.stats().snapshotFeedGaps());
        h.inc(1, 3);
        h.assertMatchesTruth();
    }

    // ------------------------------------------------------------------ soak

    @Test
    void randomisedLossDuplicationAndLateSnapshotsAlwaysConvergeToTruth() {
        for (long seed = 100; seed < 130; seed++) {
            final java.util.Random rnd = new java.util.Random(seed);
            final int n = 150 + rnd.nextInt(150);
            final StreamGenerator gen = new StreamGenerator(seed, AB, 5).generate(n);
            final Harness h = new Harness(gen, 8 + rnd.nextInt(24));

            for (long s = 1; s <= n; s++) {
                final int r = rnd.nextInt(100);
                if (r < 6) {
                    continue; // lost
                }
                h.inc(s);
                if (r < 20) {
                    h.inc(s); // duplicated
                }
                if (r >= 20 && r < 26 && s > 3) {
                    h.inc(s - 1 - rnd.nextInt(3)); // late duplicate from the other feed
                }
                if (s % 9 == 0) {
                    // snapshot feed lags the incremental feed by a few packets
                    final long lag = rnd.nextInt(7);
                    final long at = Math.max(0, s - lag);
                    if (rnd.nextBoolean()) {
                        h.snapAfter(at);
                    } else {
                        h.snap(gen.snapshotAfter(at, AB[rnd.nextInt(2)]));
                    }
                }
            }
            // A loss of the very last packet is invisible until something follows it; on a real
            // channel that is a heartbeat. Deliver one more packet, then the final snapshot cycle.
            gen.generate(1);
            h.inc(n + 1);
            h.snapAfter(n + 1);
            try {
                h.assertMatchesTruth();
            } catch (final AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage() + " " + h.ch.stats() + " " + h.listener.events, e);
            }
            assertEquals(0, h.ch.builder().inconsistentEntries(), "seed " + seed);
        }
    }
}
