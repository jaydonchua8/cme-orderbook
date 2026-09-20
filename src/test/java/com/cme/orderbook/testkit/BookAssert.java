package com.cme.orderbook.testkit;

import com.cme.orderbook.book.BookSide;
import com.cme.orderbook.book.InstrumentBook;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

public final class BookAssert {
    private BookAssert() {
    }

    /** Asserts the side holds exactly these levels, top first: {@code {px, qty, orders}} per level. */
    public static void assertLevels(final BookSide side, final long[]... levels) {
        final long[] px = new long[levels.length];
        final int[] qty = new int[levels.length];
        final int[] n = new int[levels.length];
        for (int i = 0; i < levels.length; i++) {
            px[i] = levels[i][0];
            qty[i] = (int) levels[i][1];
            n[i] = (int) levels[i][2];
        }
        assertEquals(levels.length, side.size(), () -> "level count, side=" + side);
        assertArrayEquals(px, side.prices(), () -> "prices, side=" + side);
        assertArrayEquals(qty, side.qtys(), () -> "quantities, side=" + side);
        assertArrayEquals(n, side.orderCounts(), () -> "order counts, side=" + side);
    }

    public static long[] lvl(final long px, final int qty, final int orders) {
        return new long[] {px, qty, orders};
    }

    public static void assertEmpty(final BookSide side) {
        assertEquals(0, side.size(), () -> "expected empty, side=" + side);
    }

    public static void assertSameSide(final String what, final BookSide expected, final BookSide actual) {
        assertEquals(expected.size(), actual.size(), () -> what + " size; expected=" + expected + " actual=" + actual);
        assertArrayEquals(expected.prices(), actual.prices(), () -> what + " prices; expected=" + expected + " actual=" + actual);
        assertArrayEquals(expected.qtys(), actual.qtys(), () -> what + " qtys; expected=" + expected + " actual=" + actual);
        assertArrayEquals(expected.orderCounts(), actual.orderCounts(), () -> what + " orders; expected=" + expected + " actual=" + actual);
    }

    /** Asserts every side and the RptSeq of {@code actual} equal {@code expected}. */
    public static void assertSameBook(final InstrumentBook expected, final InstrumentBook actual) {
        final String id = "sid " + expected.securityId() + " ";
        assertSameSide(id + "bids", expected.bids(), actual.bids());
        assertSameSide(id + "offers", expected.offers(), actual.offers());
        assertSameSide(id + "impliedBids", expected.impliedBids(), actual.impliedBids());
        assertSameSide(id + "impliedOffers", expected.impliedOffers(), actual.impliedOffers());
        assertEquals(expected.rptSeq(), actual.rptSeq(), id + "rptSeq");
    }
}
