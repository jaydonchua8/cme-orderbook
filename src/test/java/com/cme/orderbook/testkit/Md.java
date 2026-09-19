package com.cme.orderbook.testkit;

import mktdata.MDEntryType;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MDUpdateAction;
import mktdata.SnapshotFullRefresh52Encoder;

import static mktdata.MDUpdateAction.Change;
import static mktdata.MDUpdateAction.Delete;
import static mktdata.MDUpdateAction.DeleteFrom;
import static mktdata.MDUpdateAction.DeleteThru;
import static mktdata.MDUpdateAction.New;

/**
 * Compact builders for test streams. Every packet is produced by the generated SBE encoders via
 * {@link PacketWriter}; these are only a terser way to say what goes in it.
 */
public final class Md {
    private Md() {
    }

    /** One MD entry of an MDIncrementalRefreshBook46. Prices are PRICENULL9 mantissas. */
    public record Entry(MDUpdateAction action, MDEntryTypeBook type, int securityId, int level,
                        long px, int qty, int orders, long rptSeq) {
    }

    /** One book level of a SnapshotFullRefresh52. */
    public record SnapEntry(MDEntryType type, int level, long px, int qty, int orders) {
    }

    public static Entry bid(final MDUpdateAction a, final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return new Entry(a, MDEntryTypeBook.Bid, sid, lvl, px, qty, n, rpt);
    }

    public static Entry offer(final MDUpdateAction a, final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return new Entry(a, MDEntryTypeBook.Offer, sid, lvl, px, qty, n, rpt);
    }

    public static Entry impliedBid(final MDUpdateAction a, final int sid, final int lvl, final long px, final int qty, final long rpt) {
        return new Entry(a, MDEntryTypeBook.ImpliedBid, sid, lvl, px, qty, Integer.MAX_VALUE, rpt);
    }

    public static Entry impliedOffer(final MDUpdateAction a, final int sid, final int lvl, final long px, final int qty, final long rpt) {
        return new Entry(a, MDEntryTypeBook.ImpliedOffer, sid, lvl, px, qty, Integer.MAX_VALUE, rpt);
    }

    public static Entry newBid(final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return bid(New, sid, lvl, px, qty, n, rpt);
    }

    public static Entry newOffer(final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return offer(New, sid, lvl, px, qty, n, rpt);
    }

    public static Entry changeBid(final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return bid(Change, sid, lvl, px, qty, n, rpt);
    }

    public static Entry changeOffer(final int sid, final int lvl, final long px, final int qty, final int n, final long rpt) {
        return offer(Change, sid, lvl, px, qty, n, rpt);
    }

    public static Entry deleteBid(final int sid, final int lvl, final long px, final long rpt) {
        return bid(Delete, sid, lvl, px, 0, 0, rpt);
    }

    public static Entry deleteOffer(final int sid, final int lvl, final long px, final long rpt) {
        return offer(Delete, sid, lvl, px, 0, 0, rpt);
    }

    public static Entry deleteThruBids(final int sid, final int lvl, final long rpt) {
        return bid(DeleteThru, sid, lvl, 0, 0, 0, rpt);
    }

    public static Entry deleteFromOffers(final int sid, final int lvl, final long rpt) {
        return offer(DeleteFrom, sid, lvl, 0, 0, 0, rpt);
    }

    public static Entry bookReset(final int sid, final long rpt) {
        return new Entry(New, MDEntryTypeBook.BookReset, sid, 0, 0, 0, 0, rpt);
    }

    public static SnapEntry snapBid(final int lvl, final long px, final int qty, final int n) {
        return new SnapEntry(MDEntryType.Bid, lvl, px, qty, n);
    }

    public static SnapEntry snapOffer(final int lvl, final long px, final int qty, final int n) {
        return new SnapEntry(MDEntryType.Offer, lvl, px, qty, n);
    }

    public static SnapEntry snapImpliedBid(final int lvl, final long px, final int qty) {
        return new SnapEntry(MDEntryType.ImpliedBid, lvl, px, qty, Integer.MAX_VALUE);
    }

    public static SnapEntry snapImpliedOffer(final int lvl, final long px, final int qty) {
        return new SnapEntry(MDEntryType.ImpliedOffer, lvl, px, qty, Integer.MAX_VALUE);
    }

    /** A packet holding one MDIncrementalRefreshBook46 with the given entries. */
    public static byte[] increment(final long seq, final long transactTime, final Entry... entries) {
        final PacketWriter w = new PacketWriter();
        w.begin(seq, transactTime);
        writeIncrement(w, transactTime, entries);
        return w.finish();
    }

    /** Appends one MDIncrementalRefreshBook46 to an open packet. */
    public static void writeIncrement(final PacketWriter w, final long transactTime, final Entry... entries) {
        final MDIncrementalRefreshBook46Encoder m = w.incrementalBook().transactTime(transactTime);
        m.matchEventIndicator().endOfEvent(true);
        final MDIncrementalRefreshBook46Encoder.NoMDEntriesEncoder g = m.noMDEntriesCount(entries.length);
        for (final Entry e : entries) {
            g.next()
                .mDEntrySize(e.qty()).securityID(e.securityId()).rptSeq(e.rptSeq()).numberOfOrders(e.orders())
                .mDPriceLevel((short) e.level()).mDUpdateAction(e.action()).mDEntryType(e.type())
                .mDEntryPx().mantissa(e.px());
        }
        m.noOrderIDEntriesCount(0);
        w.end(m);
    }

    /** A packet holding one SnapshotFullRefresh52 for one instrument. */
    public static byte[] snapshot(final long seq, final int securityId, final long lastMsgSeqNumProcessed,
                                  final long totNumReports, final long rptSeq, final SnapEntry... entries) {
        final PacketWriter w = new PacketWriter();
        w.begin(seq, 0);
        writeSnapshot(w, securityId, lastMsgSeqNumProcessed, totNumReports, rptSeq, entries);
        return w.finish();
    }

    public static void writeSnapshot(final PacketWriter w, final int securityId, final long lastMsgSeqNumProcessed,
                                     final long totNumReports, final long rptSeq, final SnapEntry... entries) {
        final SnapshotFullRefresh52Encoder m = w.snapshot()
            .lastMsgSeqNumProcessed(lastMsgSeqNumProcessed).totNumReports(totNumReports)
            .securityID(securityId).rptSeq(rptSeq).transactTime(0).lastUpdateTime(0);
        final SnapshotFullRefresh52Encoder.NoMDEntriesEncoder g = m.noMDEntriesCount(entries.length);
        for (final SnapEntry e : entries) {
            g.next().mDEntrySize(e.qty()).numberOfOrders(e.orders()).mDPriceLevel((byte) e.level())
                .mDEntryType(e.type()).mDEntryPx().mantissa(e.px());
        }
        w.end(m);
    }

    public static byte[] channelReset(final long seq, final long transactTime) {
        final PacketWriter w = new PacketWriter();
        w.begin(seq, transactTime);
        final var m = w.channelReset().transactTime(transactTime);
        m.noMDEntriesCount(1).next().applID((short) 310);
        w.end(m);
        return w.finish();
    }
}
