package com.cme.orderbook.book;

import java.util.Arrays;

/**
 * One side of a Market By Price book: up to {@code depth} price levels, 1-based, always
 * contiguous from level 1. Prices are PRICENULL9 mantissas (exponent -9), quantities and order
 * counts are raw Int32NULL values.
 *
 * <p>Operations implement CME MDP 3.0 positional semantics. Each returns {@code false} when the
 * referenced level is inconsistent with the current book (e.g. delete of a level that does not
 * exist); callers treat that as loss of sync.
 */
public final class BookSide {
    private final int depth;
    private final long[] price;
    private final int[] qty;
    private final int[] orders;
    private int size;

    BookSide(final int depth) {
        if (depth < 1) {
            throw new IllegalArgumentException("depth must be >= 1: " + depth);
        }
        this.depth = depth;
        this.price = new long[depth];
        this.qty = new int[depth];
        this.orders = new int[depth];
    }

    public int depth() {
        return depth;
    }

    /** Number of populated levels. */
    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    /** @param level 1-based, must be {@code <= size()} */
    public long price(final int level) {
        checkLevel(level);
        return price[level - 1];
    }

    public int qty(final int level) {
        checkLevel(level);
        return qty[level - 1];
    }

    public int orders(final int level) {
        checkLevel(level);
        return orders[level - 1];
    }

    private void checkLevel(final int level) {
        if (level < 1 || level > size) {
            throw new IndexOutOfBoundsException("level " + level + " not in [1, " + size + "]");
        }
    }

    void clear() {
        size = 0;
    }

    /** MDUpdateAction=New: insert at {@code level}, shifting deeper levels down; the tail beyond depth drops. */
    boolean insert(final int level, final long px, final int quantity, final int orderCount) {
        if (level < 1 || level > depth || level > size + 1) {
            return false;
        }
        final int i = level - 1;
        final int moved = Math.min(size, depth - 1) - i;
        if (moved > 0) {
            System.arraycopy(price, i, price, i + 1, moved);
            System.arraycopy(qty, i, qty, i + 1, moved);
            System.arraycopy(orders, i, orders, i + 1, moved);
        }
        price[i] = px;
        qty[i] = quantity;
        orders[i] = orderCount;
        if (size < depth) {
            size++;
        }
        return true;
    }

    /** MDUpdateAction=Change: update an existing level in place. */
    boolean change(final int level, final long px, final int quantity, final int orderCount) {
        if (level < 1 || level > size) {
            return false;
        }
        final int i = level - 1;
        price[i] = px;
        qty[i] = quantity;
        orders[i] = orderCount;
        return true;
    }

    /**
     * MDUpdateAction=Overlay: replace {@code level} in place, or append when it is the next empty
     * level. Snapshots and implied books are delivered this way.
     */
    boolean overlay(final int level, final long px, final int quantity, final int orderCount) {
        if (level < 1 || level > depth || level > size + 1) {
            return false;
        }
        final int i = level - 1;
        price[i] = px;
        qty[i] = quantity;
        orders[i] = orderCount;
        if (level > size) {
            size = level;
        }
        return true;
    }

    /** MDUpdateAction=Delete: remove {@code level}, shifting deeper levels up. */
    boolean delete(final int level) {
        if (level < 1 || level > size) {
            return false;
        }
        final int i = level - 1;
        final int moved = size - level;
        if (moved > 0) {
            System.arraycopy(price, i + 1, price, i, moved);
            System.arraycopy(qty, i + 1, qty, i, moved);
            System.arraycopy(orders, i + 1, orders, i, moved);
        }
        size--;
        return true;
    }

    /** MDUpdateAction=DeleteThru: remove levels 1 through {@code level} inclusive. */
    boolean deleteThru(final int level) {
        if (level < 1 || level > depth) {
            return false;
        }
        final int removed = Math.min(level, size);
        final int moved = size - removed;
        if (moved > 0) {
            System.arraycopy(price, removed, price, 0, moved);
            System.arraycopy(qty, removed, qty, 0, moved);
            System.arraycopy(orders, removed, orders, 0, moved);
        }
        size = moved;
        return true;
    }

    /** MDUpdateAction=DeleteFrom: remove {@code level} through the bottom of the book. */
    boolean deleteFrom(final int level) {
        if (level < 1 || level > depth) {
            return false;
        }
        if (level <= size) {
            size = level - 1;
        }
        return true;
    }

    /** Test/diagnostic aid; allocates. */
    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(price[i]).append('x').append(qty[i]).append('(').append(orders[i]).append(')');
        }
        return sb.append(']').toString();
    }

    /** Test aid: copies of the populated arrays. */
    public long[] prices() {
        return Arrays.copyOf(price, size);
    }

    public int[] qtys() {
        return Arrays.copyOf(qty, size);
    }

    public int[] orderCounts() {
        return Arrays.copyOf(orders, size);
    }
}
