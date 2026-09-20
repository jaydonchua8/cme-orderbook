package com.cme.orderbook.mdp;

import com.cme.orderbook.testkit.AllocationMeter;
import com.cme.orderbook.testkit.PacketWriter;
import mktdata.ChannelReset4Decoder;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MDUpdateAction;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Enforces the zero-allocation guarantee of the decode path. Decodes a realistic packet many
 * times after warm-up and requires that not a single byte was allocated on the thread.
 */
class DecodeAllocationTest {

    /** A handler that touches every field the book will need, without allocating. */
    static final class SummingHandler implements MdpMessageHandler {
        long checksum;
        int entries;

        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
            checksum += seqNum + sendingTime + messageCount;
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
            checksum += m.transactTime();
            final MDIncrementalRefreshBook46Decoder.NoMDEntriesDecoder g = m.noMDEntries();
            while (g.hasNext()) {
                g.next();
                checksum += g.mDUpdateAction().value() + g.mDEntryType().value() + g.securityID()
                    + g.mDPriceLevel() + g.mDEntryPx().mantissa() + g.mDEntrySize() + g.numberOfOrders() + g.rptSeq();
                entries++;
            }
        }

        @Override
        public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
            checksum += m.securityID();
        }

        @Override
        public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
            checksum += m.transactTime();
        }

        @Override
        public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
            checksum += templateId;
        }

        @Override
        public void onPacketEnd(final long seqNum) {
            checksum += seqNum;
        }
    }

    @Test
    void decodePathAllocatesNothing() {
        final PacketWriter writer = new PacketWriter();
        writer.begin(42, 1_690_000_000_000_000_000L);
        for (int msg = 0; msg < 3; msg++) {
            final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(msg);
            final MDIncrementalRefreshBook46Encoder.NoMDEntriesEncoder g = book.noMDEntriesCount(8);
            for (int i = 0; i < 8; i++) {
                g.next().mDEntrySize(10 + i).securityID(1000 + msg).rptSeq(i).numberOfOrders(i)
                    .mDPriceLevel((short) (1 + i % 4))
                    .mDUpdateAction(MDUpdateAction.get((short) (i % 3)))
                    .mDEntryType(i % 2 == 0 ? MDEntryTypeBook.Bid : MDEntryTypeBook.Offer)
                    .mDEntryPx().mantissa(1_000_000_000L * i);
            }
            book.noOrderIDEntriesCount(0);
            writer.end(book);
        }
        final byte[] packet = writer.finish();
        final UnsafeBuffer buffer = new UnsafeBuffer(packet);
        final MdpPacketDecoder decoder = new MdpPacketDecoder();
        final SummingHandler handler = new SummingHandler();

        final int measured = 200_000;
        final long bytes = AllocationMeter.measure(50_000, measured, () -> decoder.decode(buffer, 0, packet.length, handler));

        assertEquals(0L, bytes, "bytes allocated across " + measured + " packet decodes");
        assertTrue(handler.checksum != 0);
        assertEquals(24L * (50_000 + 3L * measured), handler.entries, "every entry of every message was visited");
    }
}
