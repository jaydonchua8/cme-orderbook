package com.cme.orderbook.channel;

import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.ByteBuffer;

/**
 * Bounded FIFO of packet copies, preallocated as one direct buffer of fixed-size slots. Holds
 * increments received while recovering, for replay once snapshots complete.
 */
final class PacketRingBuffer {
    private final UnsafeBuffer store;
    private final int slotBytes;
    private final int capacity;
    private final int[] lengths;
    private final long[] seqs;
    private int head;
    private int size;

    PacketRingBuffer(final int capacity, final int slotBytes) {
        if (capacity < 1 || slotBytes < 1) {
            throw new IllegalArgumentException("capacity and slotBytes must be >= 1");
        }
        this.capacity = capacity;
        this.slotBytes = slotBytes;
        this.store = new UnsafeBuffer(ByteBuffer.allocateDirect(capacity * slotBytes));
        this.lengths = new int[capacity];
        this.seqs = new long[capacity];
    }

    int capacity() {
        return capacity;
    }

    int slotBytes() {
        return slotBytes;
    }

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    boolean isFull() {
        return size == capacity;
    }

    void clear() {
        head = 0;
        size = 0;
    }

    /**
     * @return {@code false} if the buffer is full or the packet exceeds a slot; nothing is stored
     */
    boolean add(final DirectBuffer src, final int offset, final int length, final long seq) {
        if (size == capacity || length > slotBytes) {
            return false;
        }
        final int slot = (head + size) % capacity;
        store.putBytes(slot * slotBytes, src, offset, length);
        lengths[slot] = length;
        seqs[slot] = seq;
        size++;
        return true;
    }

    /** @param i 0-based position from the oldest entry */
    long seq(final int i) {
        return seqs[slot(i)];
    }

    int length(final int i) {
        return lengths[slot(i)];
    }

    int offset(final int i) {
        return slot(i) * slotBytes;
    }

    DirectBuffer store() {
        return store;
    }

    private int slot(final int i) {
        if (i < 0 || i >= size) {
            throw new IndexOutOfBoundsException(i + " not in [0, " + size + ")");
        }
        return (head + i) % capacity;
    }
}
