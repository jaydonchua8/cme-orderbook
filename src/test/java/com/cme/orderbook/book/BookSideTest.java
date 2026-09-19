package com.cme.orderbook.book;

import org.junit.jupiter.api.Test;

import static com.cme.orderbook.testkit.BookAssert.assertEmpty;
import static com.cme.orderbook.testkit.BookAssert.assertLevels;
import static com.cme.orderbook.testkit.BookAssert.lvl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Positional level semantics, checked against hand-written expectations. */
class BookSideTest {

    private static BookSide sideOf(final int depth, final long[]... levels) {
        final BookSide s = new BookSide(depth);
        for (final long[] l : levels) {
            assertTrue(s.insert(s.size() + 1, l[0], (int) l[1], (int) l[2]));
        }
        return s;
    }

    @Test
    void insertAtTopShiftsEverythingDown() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
        assertTrue(s.insert(1, 101, 9, 9));
        assertLevels(s, lvl(101, 9, 9), lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
    }

    @Test
    void insertInMiddleShiftsOnlyDeeperLevels() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
        assertTrue(s.insert(2, 995, 7, 7));
        assertLevels(s, lvl(100, 1, 1), lvl(995, 7, 7), lvl(99, 2, 2), lvl(98, 3, 3));
    }

    @Test
    void insertIntoFullBookDropsBottomLevel() {
        final BookSide s = sideOf(3, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
        assertTrue(s.insert(2, 995, 7, 7));
        assertLevels(s, lvl(100, 1, 1), lvl(995, 7, 7), lvl(99, 2, 2));
        assertEquals(3, s.size());
    }

    @Test
    void insertAtBottomOfFullBookReplacesBottom() {
        final BookSide s = sideOf(3, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
        assertTrue(s.insert(3, 985, 4, 4));
        assertLevels(s, lvl(100, 1, 1), lvl(99, 2, 2), lvl(985, 4, 4));
    }

    @Test
    void insertBeyondNextEmptyLevelIsInconsistent() {
        final BookSide s = sideOf(5, lvl(100, 1, 1));
        assertFalse(s.insert(3, 98, 1, 1));
        assertFalse(s.insert(0, 98, 1, 1));
        assertFalse(s.insert(6, 98, 1, 1));
        assertLevels(s, lvl(100, 1, 1));
    }

    @Test
    void changeUpdatesInPlace() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2));
        assertTrue(s.change(2, 99, 20, 5));
        assertLevels(s, lvl(100, 1, 1), lvl(99, 20, 5));
        assertFalse(s.change(3, 98, 1, 1), "change of a level that does not exist");
    }

    @Test
    void deleteShiftsDeeperLevelsUp() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3));
        assertTrue(s.delete(2));
        assertLevels(s, lvl(100, 1, 1), lvl(98, 3, 3));
        assertTrue(s.delete(2));
        assertLevels(s, lvl(100, 1, 1));
        assertTrue(s.delete(1));
        assertEmpty(s);
        assertFalse(s.delete(1));
    }

    @Test
    void deleteThruRemovesTopLevels() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3), lvl(97, 4, 4));
        assertTrue(s.deleteThru(2));
        assertLevels(s, lvl(98, 3, 3), lvl(97, 4, 4));
        assertTrue(s.deleteThru(5), "delete-thru past the populated levels empties the side");
        assertEmpty(s);
        assertFalse(s.deleteThru(6));
    }

    @Test
    void deleteFromRemovesBottomLevels() {
        final BookSide s = sideOf(5, lvl(100, 1, 1), lvl(99, 2, 2), lvl(98, 3, 3), lvl(97, 4, 4));
        assertTrue(s.deleteFrom(3));
        assertLevels(s, lvl(100, 1, 1), lvl(99, 2, 2));
        assertTrue(s.deleteFrom(4), "delete-from below the populated levels is a no-op");
        assertLevels(s, lvl(100, 1, 1), lvl(99, 2, 2));
        assertTrue(s.deleteFrom(1));
        assertEmpty(s);
    }

    @Test
    void overlayReplacesOrAppends() {
        final BookSide s = sideOf(3, lvl(100, 1, 1));
        assertTrue(s.overlay(1, 100, 5, 2));
        assertTrue(s.overlay(2, 99, 6, 3));
        assertLevels(s, lvl(100, 5, 2), lvl(99, 6, 3));
        assertFalse(s.overlay(4, 98, 1, 1), "overlay past the next empty level");
        assertFalse(s.overlay(3 + 1, 98, 1, 1));
    }

    @Test
    void accessorsRejectUnpopulatedLevels() {
        final BookSide s = sideOf(3, lvl(100, 1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> s.price(2));
        assertThrows(IndexOutOfBoundsException.class, () -> s.qty(0));
    }
}
