package com.cme.orderbook.book;

import mktdata.MDEntryType;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MDUpdateAction;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.collections.Int2ObjectHashMap;

/**
 * Applies decoded MDP 3.0 book messages to per-instrument {@link InstrumentBook}s.
 *
 * <p>Entries for instruments that were never {@link #subscribe subscribed} are ignored. Entries
 * whose RptSeq is at or below the instrument's current RptSeq are stale (already reflected by a
 * snapshot) and dropped; this is what makes replaying buffered increments after recovery safe.
 *
 * <p>Allocation-free once all instruments are subscribed.
 */
public final class MbpBookBuilder {
    public static final int DEFAULT_DEPTH = 10;
    public static final int DEFAULT_IMPLIED_DEPTH = 2;

    private final Int2ObjectHashMap<InstrumentBook> books = new Int2ObjectHashMap<>();
    private long staleEntries;
    private long inconsistentEntries;
    private long unknownInstrumentEntries;

    public InstrumentBook subscribe(final int securityId) {
        return subscribe(securityId, DEFAULT_DEPTH, DEFAULT_IMPLIED_DEPTH);
    }

    public InstrumentBook subscribe(final int securityId, final int depth, final int impliedDepth) {
        if (books.containsKey(securityId)) {
            throw new IllegalStateException("already subscribed: " + securityId);
        }
        final InstrumentBook book = new InstrumentBook(securityId, depth, impliedDepth);
        books.put(securityId, book);
        return book;
    }

    /** @return the book, or {@code null} if not subscribed */
    public InstrumentBook book(final int securityId) {
        return books.get(securityId);
    }

    public int instrumentCount() {
        return books.size();
    }

    public Iterable<InstrumentBook> books() {
        return books.values();
    }

    /** Entries dropped because their RptSeq was already covered by a snapshot. */
    public long staleEntries() {
        return staleEntries;
    }

    /** Entries that referenced a level inconsistent with the book; the caller should resync. */
    public long inconsistentEntries() {
        return inconsistentEntries;
    }

    public long unknownInstrumentEntries() {
        return unknownInstrumentEntries;
    }

    /** Clears every book and forgets RptSeq state, as required after a ChannelReset. */
    public void resetAll() {
        for (final InstrumentBook book : books.values()) {
            book.reset();
        }
    }

    /** Clears levels of every book but keeps RptSeq; used at the start of a snapshot cycle. */
    public void clearAll() {
        for (final InstrumentBook book : books.values()) {
            book.clear();
        }
    }

    /**
     * Applies every entry of an incremental book message.
     *
     * @return {@code false} if any entry was inconsistent with the current book state; the
     *         affected book is no longer trustworthy and the channel should recover
     */
    public boolean applyIncrement(final MDIncrementalRefreshBook46Decoder message) {
        final long transactTime = message.transactTime();
        final MDIncrementalRefreshBook46Decoder.NoMDEntriesDecoder entries = message.noMDEntries();
        boolean consistent = true;
        while (entries.hasNext()) {
            entries.next();
            final InstrumentBook book = books.get(entries.securityID());
            if (book == null) {
                unknownInstrumentEntries++;
                continue;
            }
            final long rptSeq = entries.rptSeq();
            if (rptSeq <= book.rptSeq()) {
                staleEntries++;
                continue;
            }
            book.rptSeq(rptSeq);
            book.lastTransactTime(transactTime);

            final MDEntryTypeBook entryType = entries.mDEntryType();
            if (entryType == MDEntryTypeBook.BookReset) {
                book.clear();
                continue;
            }
            final BookSide side = side(book, entryType);
            if (side == null) {
                continue; // MarketBestBid/Offer and unknown types are not part of the MBP book
            }
            final boolean ok = apply(side, entries.mDUpdateAction(), entries.mDPriceLevel(),
                entries.mDEntryPx().mantissa(), entries.mDEntrySize(), entries.numberOfOrders());
            if (!ok) {
                inconsistentEntries++;
                consistent = false;
            }
        }
        return consistent;
    }

    /**
     * Replaces an instrument's book with a snapshot. Non-book entry types in the snapshot
     * (trades, settlement, statistics) are ignored.
     *
     * @return {@code false} if the instrument is not subscribed or the snapshot is malformed
     */
    public boolean applySnapshot(final SnapshotFullRefresh52Decoder message) {
        final InstrumentBook book = books.get(message.securityID());
        if (book == null) {
            unknownInstrumentEntries++;
            return false;
        }
        book.clear();
        book.rptSeq(message.rptSeq());
        book.lastTransactTime(message.transactTime());

        final SnapshotFullRefresh52Decoder.NoMDEntriesDecoder entries = message.noMDEntries();
        boolean consistent = true;
        while (entries.hasNext()) {
            entries.next();
            final BookSide side = side(book, entries.mDEntryType());
            if (side == null) {
                continue;
            }
            final boolean ok = side.overlay(entries.mDPriceLevel(),
                entries.mDEntryPx().mantissa(), entries.mDEntrySize(), entries.numberOfOrders());
            if (!ok) {
                inconsistentEntries++;
                consistent = false;
            }
        }
        return consistent;
    }

    private static boolean apply(final BookSide side, final MDUpdateAction action, final int level,
                                 final long px, final int qty, final int orders) {
        return switch (action) {
            case New -> side.insert(level, px, qty, orders);
            case Change -> side.change(level, px, qty, orders);
            case Delete -> side.delete(level);
            case DeleteThru -> side.deleteThru(level);
            case DeleteFrom -> side.deleteFrom(level);
            case Overlay -> side.overlay(level, px, qty, orders);
            case NULL_VAL -> false;
        };
    }

    private static BookSide side(final InstrumentBook book, final MDEntryTypeBook type) {
        return switch (type) {
            case Bid -> book.bids();
            case Offer -> book.offers();
            case ImpliedBid -> book.impliedBids();
            case ImpliedOffer -> book.impliedOffers();
            default -> null;
        };
    }

    private static BookSide side(final InstrumentBook book, final MDEntryType type) {
        return switch (type) {
            case Bid -> book.bids();
            case Offer -> book.offers();
            case ImpliedBid -> book.impliedBids();
            case ImpliedOffer -> book.impliedOffers();
            default -> null;
        };
    }
}
