package com.cme.orderbook.book;

import com.cme.orderbook.mdp.MdpMessageHandler;
import com.cme.orderbook.mdp.MdpPacketDecoder;
import com.cme.orderbook.testkit.AllocationMeter;
import com.cme.orderbook.testkit.PacketWriter;
import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static com.cme.orderbook.testkit.Md.changeBid;
import static com.cme.orderbook.testkit.Md.deleteBid;
import static com.cme.orderbook.testkit.Md.deleteFromOffers;
import static com.cme.orderbook.testkit.Md.deleteThruBids;
import static com.cme.orderbook.testkit.Md.newBid;
import static com.cme.orderbook.testkit.Md.newOffer;
import static com.cme.orderbook.testkit.Md.snapBid;
import static com.cme.orderbook.testkit.Md.snapOffer;
import static com.cme.orderbook.testkit.Md.writeIncrement;
import static com.cme.orderbook.testkit.Md.writeSnapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Decode + book application must not allocate either. */
class BookAllocationTest {
    static final int ES = 1;
    static final int NQ = 2;

    @Test
    void decodeAndApplyAllocatesNothing() {
        final MbpBookBuilder builder = new MbpBookBuilder();
        final InstrumentBook es = builder.subscribe(ES);
        final InstrumentBook nq = builder.subscribe(NQ);

        // One packet exercising every action on two instruments, plus a snapshot.
        final PacketWriter w = new PacketWriter();
        w.begin(1, 1);
        writeIncrement(w, 1,
            newBid(ES, 1, 100, 1, 1, 1), newBid(ES, 2, 99, 2, 2, 2), newBid(ES, 1, 101, 3, 3, 3),
            newOffer(ES, 1, 102, 1, 1, 4), newOffer(ES, 2, 103, 1, 1, 5),
            changeBid(ES, 2, 100, 9, 9, 6), deleteBid(ES, 1, 101, 7),
            newBid(NQ, 1, 500, 1, 1, 1), newOffer(NQ, 1, 501, 1, 1, 2));
        writeIncrement(w, 2,
            deleteThruBids(ES, 1, 8), deleteFromOffers(ES, 2, 9), deleteBid(NQ, 1, 500, 3));
        writeSnapshot(w, NQ, 1, 2, 10, snapBid(1, 500, 1, 1), snapBid(2, 499, 2, 2), snapOffer(1, 501, 3, 3));
        final byte[] packet = w.finish();
        final UnsafeBuffer buffer = new UnsafeBuffer(packet);

        final MdpPacketDecoder decoder = new MdpPacketDecoder();
        final int[] inconsistent = new int[1];
        final MdpMessageHandler handler = new MdpMessageHandler() {
            @Override
            public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
                // every iteration replays the same stream: rewind RptSeq so the stale filter lets
                // entries through, and clear levels so each iteration starts from the same state
                es.reset();
                nq.reset();
            }

            @Override
            public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
                if (!builder.applyIncrement(m)) {
                    inconsistent[0]++;
                }
            }

            @Override
            public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
                if (!builder.applySnapshot(m)) {
                    inconsistent[0]++;
                }
            }

            @Override
            public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
                builder.resetAll();
            }

            @Override
            public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
            }

            @Override
            public void onPacketEnd(final long seqNum) {
            }
        };

        final long bytes = AllocationMeter.measure(50_000, 200_000, () -> decoder.decode(buffer, 0, packet.length, handler));

        assertEquals(0L, bytes, "bytes allocated by decode + book apply");
        assertEquals(0, inconsistent[0]);
        assertEquals(0, builder.staleEntries());
        // final state after the last iteration, as a sanity check that work actually happened
        assertEquals(1, es.bids().size());
        assertEquals(1, es.offers().size());
        assertEquals(2, nq.bids().size());
        assertTrue(builder.inconsistentEntries() == 0);
    }
}
