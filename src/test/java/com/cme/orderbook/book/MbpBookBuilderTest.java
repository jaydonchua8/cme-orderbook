package com.cme.orderbook.book;

import com.cme.orderbook.mdp.MdpMessageHandler;
import com.cme.orderbook.mdp.MdpPacketDecoder;
import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static com.cme.orderbook.testkit.BookAssert.assertEmpty;
import static com.cme.orderbook.testkit.BookAssert.assertLevels;
import static com.cme.orderbook.testkit.BookAssert.lvl;
import static com.cme.orderbook.testkit.Md.bookReset;
import static com.cme.orderbook.testkit.Md.changeBid;
import static com.cme.orderbook.testkit.Md.changeOffer;
import static com.cme.orderbook.testkit.Md.deleteBid;
import static com.cme.orderbook.testkit.Md.deleteFromOffers;
import static com.cme.orderbook.testkit.Md.deleteOffer;
import static com.cme.orderbook.testkit.Md.deleteThruBids;
import static com.cme.orderbook.testkit.Md.impliedBid;
import static com.cme.orderbook.testkit.Md.impliedOffer;
import static com.cme.orderbook.testkit.Md.increment;
import static com.cme.orderbook.testkit.Md.newBid;
import static com.cme.orderbook.testkit.Md.newOffer;
import static com.cme.orderbook.testkit.Md.snapBid;
import static com.cme.orderbook.testkit.Md.snapImpliedBid;
import static com.cme.orderbook.testkit.Md.snapOffer;
import static com.cme.orderbook.testkit.Md.snapshot;
import static mktdata.MDUpdateAction.New;
import static mktdata.MDUpdateAction.Overlay;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Encodes streams with the generated encoders, runs them through the real packet decoder into
 * the builder, and asserts the resulting book against levels written out by hand.
 */
class MbpBookBuilderTest {
    static final int ES = 100;
    static final int NQ = 200;

    /** 4512.25 etc. as PRICENULL9 mantissas. */
    static long px(final double p) {
        return Math.round(p * 1_000_000_000L);
    }

    final MbpBookBuilder builder = new MbpBookBuilder();
    final MdpPacketDecoder decoder = new MdpPacketDecoder();
    boolean lastConsistent = true;

    final MdpMessageHandler handler = new MdpMessageHandler() {
        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
            lastConsistent = builder.applyIncrement(m);
        }

        @Override
        public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
            lastConsistent = builder.applySnapshot(m);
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

    void feed(final byte[] packet) {
        decoder.decode(new UnsafeBuffer(packet), 0, packet.length, handler);
    }

    @Test
    void buildsTwoSidedBookFromNewEntries() {
        final InstrumentBook es = builder.subscribe(ES);
        feed(increment(1, 1000,
            newBid(ES, 1, px(4512.25), 10, 3, 1),
            newBid(ES, 2, px(4512.00), 20, 5, 2),
            newOffer(ES, 1, px(4512.50), 7, 2, 3),
            newOffer(ES, 2, px(4512.75), 14, 4, 4)));

        assertLevels(es.bids(), lvl(px(4512.25), 10, 3), lvl(px(4512.00), 20, 5));
        assertLevels(es.offers(), lvl(px(4512.50), 7, 2), lvl(px(4512.75), 14, 4));
        assertEquals(4, es.rptSeq());
        assertEquals(1000, es.lastTransactTime());
        assertTrue(lastConsistent);
    }

    @Test
    void newInsideBookShiftsAndTailDropsAtDepth() {
        final InstrumentBook es = builder.subscribe(ES, 3, 2);
        feed(increment(1, 1,
            newBid(ES, 1, px(100), 1, 1, 1),
            newBid(ES, 2, px(99), 2, 1, 2),
            newBid(ES, 3, px(98), 3, 1, 3)));
        // a better bid arrives at level 1: everything shifts down and 98 falls off the 3-deep book
        feed(increment(2, 2, newBid(ES, 1, px(101), 4, 1, 4)));
        assertLevels(es.bids(), lvl(px(101), 4, 1), lvl(px(100), 1, 1), lvl(px(99), 2, 1));

        // a new level 2 pushes 100 to level 3 and 99 out
        feed(increment(3, 3, newBid(ES, 2, px(100.5), 5, 2, 5)));
        assertLevels(es.bids(), lvl(px(101), 4, 1), lvl(px(100.5), 5, 2), lvl(px(100), 1, 1));
        assertTrue(lastConsistent);
    }

    @Test
    void changeDeleteDeleteThruDeleteFrom() {
        final InstrumentBook es = builder.subscribe(ES, 5, 2);
        feed(increment(1, 1,
            newBid(ES, 1, px(100), 1, 1, 1), newBid(ES, 2, px(99), 2, 2, 2),
            newBid(ES, 3, px(98), 3, 3, 3), newBid(ES, 4, px(97), 4, 4, 4),
            newOffer(ES, 1, px(101), 1, 1, 5), newOffer(ES, 2, px(102), 2, 2, 6),
            newOffer(ES, 3, px(103), 3, 3, 7), newOffer(ES, 4, px(104), 4, 4, 8)));

        feed(increment(2, 2, changeBid(ES, 2, px(99), 25, 6, 9), changeOffer(ES, 1, px(101), 11, 2, 10)));
        assertLevels(es.bids(), lvl(px(100), 1, 1), lvl(px(99), 25, 6), lvl(px(98), 3, 3), lvl(px(97), 4, 4));
        assertLevels(es.offers(), lvl(px(101), 11, 2), lvl(px(102), 2, 2), lvl(px(103), 3, 3), lvl(px(104), 4, 4));

        feed(increment(3, 3, deleteBid(ES, 1, px(100), 11), deleteOffer(ES, 3, px(103), 12)));
        assertLevels(es.bids(), lvl(px(99), 25, 6), lvl(px(98), 3, 3), lvl(px(97), 4, 4));
        assertLevels(es.offers(), lvl(px(101), 11, 2), lvl(px(102), 2, 2), lvl(px(104), 4, 4));

        feed(increment(4, 4, deleteThruBids(ES, 2, 13)));
        assertLevels(es.bids(), lvl(px(97), 4, 4));

        feed(increment(5, 5, deleteFromOffers(ES, 2, 14)));
        assertLevels(es.offers(), lvl(px(101), 11, 2));
        assertTrue(lastConsistent);
        assertEquals(14, es.rptSeq());
    }

    @Test
    void impliedSidesAreIndependentAndShallower() {
        final InstrumentBook es = builder.subscribe(ES, 10, 2);
        feed(increment(1, 1,
            newBid(ES, 1, px(100), 1, 1, 1),
            impliedBid(New, ES, 1, px(100.25), 5, 2),
            impliedBid(New, ES, 2, px(100), 6, 3),
            impliedOffer(Overlay, ES, 1, px(100.5), 7, 4)));
        assertLevels(es.bids(), lvl(px(100), 1, 1));
        assertLevels(es.impliedBids(), lvl(px(100.25), 5, Integer.MAX_VALUE), lvl(px(100), 6, Integer.MAX_VALUE));
        assertLevels(es.impliedOffers(), lvl(px(100.5), 7, Integer.MAX_VALUE));

        // implied depth is 2: a new top implied bid drops the bottom one
        feed(increment(2, 2, impliedBid(New, ES, 1, px(100.5), 1, 5)));
        assertLevels(es.impliedBids(), lvl(px(100.5), 1, Integer.MAX_VALUE), lvl(px(100.25), 5, Integer.MAX_VALUE));
        assertEmpty(es.offers());
    }

    @Test
    void routesEntriesToTheRightInstrumentAndIgnoresUnknown() {
        final InstrumentBook es = builder.subscribe(ES);
        final InstrumentBook nq = builder.subscribe(NQ);
        feed(increment(1, 1,
            newBid(ES, 1, px(100), 1, 1, 1),
            newBid(NQ, 1, px(15000), 2, 2, 1),
            newBid(300, 1, px(1), 3, 3, 1),
            newOffer(NQ, 1, px(15001), 4, 4, 2)));
        assertLevels(es.bids(), lvl(px(100), 1, 1));
        assertLevels(nq.bids(), lvl(px(15000), 2, 2));
        assertLevels(nq.offers(), lvl(px(15001), 4, 4));
        assertNull(builder.book(300));
        assertEquals(1, builder.unknownInstrumentEntries());
        assertTrue(lastConsistent);
    }

    @Test
    void staleRptSeqEntriesAreDropped() {
        final InstrumentBook es = builder.subscribe(ES);
        feed(increment(1, 1, newBid(ES, 1, px(100), 1, 1, 5)));
        // rptSeq 5 again and 3: both already reflected, must not touch the book
        feed(increment(2, 2, newBid(ES, 1, px(200), 9, 9, 5), newBid(ES, 1, px(300), 9, 9, 3)));
        assertLevels(es.bids(), lvl(px(100), 1, 1));
        assertEquals(2, builder.staleEntries());
        assertEquals(5, es.rptSeq());
        // rptSeq 6 applies
        feed(increment(3, 3, newBid(ES, 1, px(101), 2, 2, 6)));
        assertLevels(es.bids(), lvl(px(101), 2, 2), lvl(px(100), 1, 1));
    }

    @Test
    void inconsistentLevelIsReportedNotSilentlyApplied() {
        final InstrumentBook es = builder.subscribe(ES);
        feed(increment(1, 1, newBid(ES, 1, px(100), 1, 1, 1)));
        feed(increment(2, 2, deleteBid(ES, 3, px(0), 2)));
        assertFalse(lastConsistent);
        assertEquals(1, builder.inconsistentEntries());
        assertLevels(es.bids(), lvl(px(100), 1, 1));
    }

    @Test
    void bookResetEntryClearsThatInstrumentOnly() {
        final InstrumentBook es = builder.subscribe(ES);
        final InstrumentBook nq = builder.subscribe(NQ);
        feed(increment(1, 1, newBid(ES, 1, px(100), 1, 1, 1), newOffer(ES, 1, px(101), 1, 1, 2), newBid(NQ, 1, px(5), 1, 1, 1)));
        feed(increment(2, 2, bookReset(ES, 3)));
        assertEmpty(es.bids());
        assertEmpty(es.offers());
        assertLevels(nq.bids(), lvl(px(5), 1, 1));
        assertEquals(3, es.rptSeq());
    }

    @Test
    void snapshotReplacesBookAndSetsRptSeq() {
        final InstrumentBook es = builder.subscribe(ES, 10, 2);
        feed(increment(1, 1, newBid(ES, 1, px(1), 1, 1, 1), newOffer(ES, 1, px(2), 1, 1, 2)));

        feed(snapshot(1, ES, 1, 1, 40,
            snapBid(1, px(100), 10, 2), snapBid(2, px(99), 20, 3),
            snapOffer(1, px(101), 5, 1),
            snapImpliedBid(1, px(100.25), 3),
            new com.cme.orderbook.testkit.Md.SnapEntry(mktdata.MDEntryType.Trade, 0, px(100.5), 1, 1),
            new com.cme.orderbook.testkit.Md.SnapEntry(mktdata.MDEntryType.SettlementPrice, 0, px(98), 0, 0)));

        assertLevels(es.bids(), lvl(px(100), 10, 2), lvl(px(99), 20, 3));
        assertLevels(es.offers(), lvl(px(101), 5, 1));
        assertLevels(es.impliedBids(), lvl(px(100.25), 3, Integer.MAX_VALUE));
        assertEmpty(es.impliedOffers());
        assertEquals(40, es.rptSeq());
        assertTrue(lastConsistent);

        // increments at or below the snapshot's RptSeq are stale; 41 applies
        feed(increment(2, 2, newBid(ES, 1, px(200), 1, 1, 40), newBid(ES, 1, px(100.25), 4, 1, 41)));
        assertLevels(es.bids(), lvl(px(100.25), 4, 1), lvl(px(100), 10, 2), lvl(px(99), 20, 3));
    }

    @Test
    void snapshotForUnknownInstrumentIsIgnored() {
        builder.subscribe(ES);
        feed(snapshot(1, NQ, 1, 1, 1, snapBid(1, px(1), 1, 1)));
        assertFalse(lastConsistent);
        assertEquals(1, builder.unknownInstrumentEntries());
    }

    @Test
    void channelResetClearsAllBooksAndRptSeq() {
        final InstrumentBook es = builder.subscribe(ES);
        final InstrumentBook nq = builder.subscribe(NQ);
        feed(increment(1, 1, newBid(ES, 1, px(100), 1, 1, 7), newBid(NQ, 1, px(5), 1, 1, 9)));
        feed(com.cme.orderbook.testkit.Md.channelReset(2, 2));
        assertEmpty(es.bids());
        assertEmpty(nq.bids());
        assertEquals(0, es.rptSeq());
        assertEquals(0, nq.rptSeq());
        // after a reset RptSeq restarts from 1
        feed(increment(3, 3, newBid(ES, 1, px(100), 1, 1, 1)));
        assertLevels(es.bids(), lvl(px(100), 1, 1));
    }
}
