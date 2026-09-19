package com.cme.orderbook.mdp;

import com.cme.orderbook.testkit.PacketWriter;
import com.cme.orderbook.testkit.RecordingHandler;
import mktdata.AdminHeartbeat12Encoder;
import mktdata.ChannelReset4Encoder;
import mktdata.MDEntryType;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MDUpdateAction;
import mktdata.MessageHeaderEncoder;
import mktdata.SnapshotFullRefresh52Encoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MdpPacketDecoderTest {
    private final PacketWriter writer = new PacketWriter();
    private final MdpPacketDecoder decoder = new MdpPacketDecoder();
    private final RecordingHandler handler = new RecordingHandler();

    private long decode(final byte[] packet) {
        return decoder.decode(new UnsafeBuffer(packet), 0, packet.length, handler);
    }

    @Test
    void framesMultipleMessagesInOnePacket() {
        writer.begin(1001, 1_690_000_000_000_000_000L);

        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(11);
        final MDIncrementalRefreshBook46Encoder.NoMDEntriesEncoder g = book.noMDEntriesCount(2);
        g.next().mDEntrySize(5).securityID(1).rptSeq(1).numberOfOrders(1).mDPriceLevel((short) 1)
            .mDUpdateAction(MDUpdateAction.New).mDEntryType(MDEntryTypeBook.Bid).mDEntryPx().mantissa(100);
        g.next().mDEntrySize(7).securityID(1).rptSeq(2).numberOfOrders(2).mDPriceLevel((short) 1)
            .mDUpdateAction(MDUpdateAction.New).mDEntryType(MDEntryTypeBook.Offer).mDEntryPx().mantissa(101);
        book.noOrderIDEntriesCount(0);
        writer.end(book);

        final SnapshotFullRefresh52Encoder snap = writer.snapshot()
            .lastMsgSeqNumProcessed(1000).totNumReports(1).securityID(1).rptSeq(2).transactTime(12);
        snap.noMDEntriesCount(1)
            .next().mDEntrySize(9).numberOfOrders(4).mDPriceLevel((byte) 1).mDEntryType(MDEntryType.Bid)
            .mDEntryPx().mantissa(100);
        writer.end(snap);

        final ChannelReset4Encoder reset = writer.channelReset().transactTime(13);
        reset.noMDEntriesCount(1).next().applID((short) 310);
        writer.end(reset);

        final byte[] packet = writer.finish();
        assertEquals(1001, decode(packet));

        assertEquals(List.of(
            "start seq=1001 time=1690000000000000000 msgs=3",
            "book seq=1001 tt=11 [New Bid sid=1 lvl=1 px=100 qty=5 n=1 rpt=1] [New Offer sid=1 lvl=1 px=101 qty=7 n=2 rpt=2]",
            "snap seq=1001 sid=1 last=1000 tot=1 rpt=2 [Bid lvl=1 px=100 qty=9 n=4]",
            "reset seq=1001 tt=13",
            "end seq=1001"
        ), handler.events);
    }

    @Test
    void sequenceNumberIsUnsigned32() {
        writer.begin(0xFFFF_FFF0L, 0);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(1);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(0);
        writer.end(book);
        assertEquals(0xFFFF_FFF0L, decode(writer.finish()));
    }

    @Test
    void skipsUnhandledTemplatesUsingMsgSize() {
        writer.begin(7, 0);
        final AdminHeartbeat12Encoder hb = new AdminHeartbeat12Encoder();
        hb.wrapAndApplyHeader(writer.buffer(), writer.openMessage(), new MessageHeaderEncoder());
        writer.end(hb);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(99);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(0);
        writer.end(book);

        decode(writer.finish());
        assertEquals(List.of(
            "start seq=7 time=0 msgs=2",
            "unhandled seq=7 template=12 v=13",
            "book seq=7 tt=99",
            "end seq=7"
        ), handler.events);
    }

    @Test
    void handlerMayIgnoreTrailingGroupAndStillReachNextMessage() {
        // First message carries a non-empty NoOrderIDEntries group that RecordingHandler never reads.
        writer.begin(8, 0);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(1);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(2)
            .next().orderID(1).mDOrderPriority(1).mDDisplayQty(1).referenceID((short) 1)
            .next().orderID(2).mDOrderPriority(2).mDDisplayQty(2).referenceID((short) 2);
        writer.end(book);
        final MDIncrementalRefreshBook46Encoder second = writer.incrementalBook().transactTime(2);
        second.noMDEntriesCount(0);
        second.noOrderIDEntriesCount(0);
        writer.end(second);

        decode(writer.finish());
        assertEquals(List.of("start seq=8 time=0 msgs=2", "book seq=8 tt=1", "book seq=8 tt=2", "end seq=8"),
            handler.events);
    }

    @Test
    void emptyPacketHasZeroMessages() {
        writer.begin(3, 5);
        decode(writer.finish());
        assertEquals(List.of("start seq=3 time=5 msgs=0", "end seq=3"), handler.events);
    }

    @Test
    void rejectsTruncatedHeader() {
        final byte[] packet = new byte[MdpPacket.PACKET_HEADER_LENGTH - 1];
        assertThrows(MalformedPacketException.class, () -> decode(packet));
        assertTrue(handler.events.isEmpty());
    }

    @Test
    void rejectsMsgSizeRunningPastPacketBeforeDispatchingAnything() {
        writer.begin(9, 0);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(1);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(0);
        writer.end(book);
        final byte[] packet = writer.finish();
        final UnsafeBuffer buf = new UnsafeBuffer(packet);
        final int msgSize = buf.getShort(MdpPacket.PACKET_HEADER_LENGTH, LITTLE_ENDIAN);
        buf.putShort(MdpPacket.PACKET_HEADER_LENGTH, (short) (msgSize + 1), LITTLE_ENDIAN);

        assertThrows(MalformedPacketException.class, () -> decode(packet));
        assertTrue(handler.events.isEmpty(), "nothing dispatched from a badly framed packet");
    }

    @Test
    void rejectsMsgSizeBelowMinimum() {
        writer.begin(9, 0);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(1);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(0);
        writer.end(book);
        final byte[] packet = writer.finish();
        new UnsafeBuffer(packet).putShort(MdpPacket.PACKET_HEADER_LENGTH, (short) (MdpPacket.MIN_MSG_SIZE - 1), LITTLE_ENDIAN);
        assertThrows(MalformedPacketException.class, () -> decode(packet));
    }

    @Test
    void rejectsForeignSchemaId() {
        writer.begin(9, 0);
        final MDIncrementalRefreshBook46Encoder book = writer.incrementalBook().transactTime(1);
        book.noMDEntriesCount(0);
        book.noOrderIDEntriesCount(0);
        writer.end(book);
        final byte[] packet = writer.finish();
        // schemaId sits 4 bytes into the SBE header
        final int schemaIdOffset = MdpPacket.PACKET_HEADER_LENGTH + MdpPacket.MSG_SIZE_LENGTH + 4;
        new UnsafeBuffer(packet).putShort(schemaIdOffset, (short) 2, LITTLE_ENDIAN);
        assertThrows(MalformedPacketException.class, () -> decode(packet));
    }
}
