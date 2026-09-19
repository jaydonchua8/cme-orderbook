package com.cme.orderbook.testkit;

import com.cme.orderbook.book.BookSide;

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
}
