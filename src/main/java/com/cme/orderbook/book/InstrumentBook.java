package com.cme.orderbook.book;

/**
 * Market By Price state for one instrument: direct bid/offer at the instrument's book depth, and
 * implied bid/offer at the (typically shallower) implied depth. Allocated once at subscription.
 */
public final class InstrumentBook {
    private final int securityId;
    private final BookSide bids;
    private final BookSide offers;
    private final BookSide impliedBids;
    private final BookSide impliedOffers;
    private long rptSeq;
    private long lastTransactTime;
    private long snapshotSeq = NO_SNAPSHOT;

    /** Value of {@link #snapshotSeq()} when no snapshot has been accepted in the current recovery. */
    public static final long NO_SNAPSHOT = -1;

    InstrumentBook(final int securityId, final int depth, final int impliedDepth) {
        this.securityId = securityId;
        this.bids = new BookSide(depth);
        this.offers = new BookSide(depth);
        this.impliedBids = new BookSide(impliedDepth);
        this.impliedOffers = new BookSide(impliedDepth);
    }

    public int securityId() {
        return securityId;
    }

    public BookSide bids() {
        return bids;
    }

    public BookSide offers() {
        return offers;
    }

    public BookSide impliedBids() {
        return impliedBids;
    }

    public BookSide impliedOffers() {
        return impliedOffers;
    }

    /**
     * RptSeq of the last MD entry applied to this instrument. After a snapshot this is the
     * snapshot's RptSeq; entries at or below it are stale and dropped.
     */
    public long rptSeq() {
        return rptSeq;
    }

    void rptSeq(final long value) {
        rptSeq = value;
    }

    /** TransactTime of the last message that touched this instrument, nanoseconds since epoch. */
    public long lastTransactTime() {
        return lastTransactTime;
    }

    void lastTransactTime(final long value) {
        lastTransactTime = value;
    }

    /**
     * Recovery bookkeeping: LastMsgSeqNumProcessed of the snapshot this book was last rebuilt
     * from, or {@link #NO_SNAPSHOT}. Owned by the channel's recovery logic.
     */
    public long snapshotSeq() {
        return snapshotSeq;
    }

    public void snapshotSeq(final long value) {
        snapshotSeq = value;
    }

    void clear() {
        bids.clear();
        offers.clear();
        impliedBids.clear();
        impliedOffers.clear();
    }

    /** Clears levels and forgets RptSeq; used when the channel resets. */
    void reset() {
        clear();
        rptSeq = 0;
        lastTransactTime = 0;
        snapshotSeq = NO_SNAPSHOT;
    }

    @Override
    public String toString() {
        return "InstrumentBook{" + securityId + " rptSeq=" + rptSeq
            + " bids=" + bids + " offers=" + offers
            + " impliedBids=" + impliedBids + " impliedOffers=" + impliedOffers + '}';
    }
}
