package com.cme.orderbook.channel;

import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacketRingBufferTest {

    private static UnsafeBuffer packet(final int fill, final int len) {
        final byte[] b = new byte[len];
        java.util.Arrays.fill(b, (byte) fill);
        return new UnsafeBuffer(b);
    }

    @Test
    void storesInOrderAndReportsFull() {
        final PacketRingBuffer rb = new PacketRingBuffer(3, 16);
        assertTrue(rb.add(packet(1, 5), 0, 5, 101));
        assertTrue(rb.add(packet(2, 7), 0, 7, 102));
        assertTrue(rb.add(packet(3, 16), 0, 16, 103));
        assertTrue(rb.isFull());
        assertFalse(rb.add(packet(4, 1), 0, 1, 104));
        assertEquals(3, rb.size());
        assertEquals(101, rb.seq(0));
        assertEquals(5, rb.length(0));
        assertEquals(1, rb.store().getByte(rb.offset(0)));
        assertEquals(103, rb.seq(2));
        assertEquals(16, rb.length(2));
        assertEquals(3, rb.store().getByte(rb.offset(2) + 15));
    }

    @Test
    void wrapsAroundAfterClear() {
        final PacketRingBuffer rb = new PacketRingBuffer(2, 8);
        assertTrue(rb.add(packet(1, 8), 0, 8, 1));
        assertTrue(rb.add(packet(2, 8), 0, 8, 2));
        rb.clear();
        assertTrue(rb.isEmpty());
        assertTrue(rb.add(packet(3, 4), 0, 4, 3));
        assertEquals(3, rb.seq(0));
        assertEquals(3, rb.store().getByte(rb.offset(0)));
    }

    @Test
    void rejectsOversizedPacket() {
        final PacketRingBuffer rb = new PacketRingBuffer(2, 8);
        assertFalse(rb.add(packet(1, 9), 0, 9, 1));
        assertTrue(rb.isEmpty());
    }

    @Test
    void copiesFromOffset() {
        final PacketRingBuffer rb = new PacketRingBuffer(1, 8);
        final byte[] b = {9, 9, 9, 1, 2, 3, 9};
        assertTrue(rb.add(new UnsafeBuffer(b), 3, 3, 1));
        assertEquals(1, rb.store().getByte(rb.offset(0)));
        assertEquals(3, rb.store().getByte(rb.offset(0) + 2));
    }
}
