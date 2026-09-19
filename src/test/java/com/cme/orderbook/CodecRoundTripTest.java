package com.cme.orderbook;

import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MDUpdateAction;
import mktdata.MessageHeaderDecoder;
import mktdata.MessageHeaderEncoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Smoke test: the generated encoder and decoder agree with each other on a book increment. */
class CodecRoundTripTest {

    @Test
    void incrementalBookRoundTrip() {
        final UnsafeBuffer buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(256));
        final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
        final MDIncrementalRefreshBook46Encoder encoder = new MDIncrementalRefreshBook46Encoder();

        encoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
            .transactTime(1_700_000_000_000_000_123L);
        encoder.matchEventIndicator().lastQuoteMsg(true);
        final MDIncrementalRefreshBook46Encoder.NoMDEntriesEncoder entries = encoder.noMDEntriesCount(2);
        entries.next()
            .mDEntrySize(25)
            .securityID(998877)
            .rptSeq(41)
            .numberOfOrders(3)
            .mDPriceLevel((short) 1)
            .mDUpdateAction(MDUpdateAction.New)
            .mDEntryType(MDEntryTypeBook.Bid)
            .mDEntryPx().mantissa(4_512_250_000_000L);
        entries.next()
            .mDEntrySize(10)
            .securityID(998877)
            .rptSeq(42)
            .numberOfOrders(1)
            .mDPriceLevel((short) 1)
            .mDUpdateAction(MDUpdateAction.New)
            .mDEntryType(MDEntryTypeBook.Offer)
            .mDEntryPx().mantissa(4_512_500_000_000L);
        encoder.noOrderIDEntriesCount(0);

        final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
        final MDIncrementalRefreshBook46Decoder decoder = new MDIncrementalRefreshBook46Decoder();
        headerDecoder.wrap(buffer, 0);
        assertEquals(MDIncrementalRefreshBook46Decoder.TEMPLATE_ID, headerDecoder.templateId());
        assertEquals(1, headerDecoder.schemaId());
        assertEquals(13, headerDecoder.version());
        assertEquals(MDIncrementalRefreshBook46Decoder.BLOCK_LENGTH, headerDecoder.blockLength());
        decoder.wrapAndApplyHeader(buffer, 0, headerDecoder);

        assertEquals(1_700_000_000_000_000_123L, decoder.transactTime());
        assertTrue(decoder.matchEventIndicator().lastQuoteMsg());
        assertFalse(decoder.matchEventIndicator().endOfEvent());

        final MDIncrementalRefreshBook46Decoder.NoMDEntriesDecoder group = decoder.noMDEntries();
        assertEquals(2, group.count());

        assertTrue(group.hasNext());
        group.next();
        assertEquals(MDUpdateAction.New, group.mDUpdateAction());
        assertEquals(MDEntryTypeBook.Bid, group.mDEntryType());
        assertEquals(4_512_250_000_000L, group.mDEntryPx().mantissa());
        assertEquals(-9, group.mDEntryPx().exponent());
        assertEquals(25, group.mDEntrySize());
        assertEquals(998877, group.securityID());
        assertEquals(41, group.rptSeq());
        assertEquals(3, group.numberOfOrders());
        assertEquals(1, group.mDPriceLevel());

        assertTrue(group.hasNext());
        group.next();
        assertEquals(MDEntryTypeBook.Offer, group.mDEntryType());
        assertEquals(4_512_500_000_000L, group.mDEntryPx().mantissa());
        assertEquals(42, group.rptSeq());
        assertFalse(group.hasNext());

        assertEquals(0, decoder.noOrderIDEntries().count());
        assertEquals(encoder.encodedLength(), decoder.encodedLength());
    }
}
