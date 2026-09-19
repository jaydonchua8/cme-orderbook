package com.cme.orderbook.testkit;

import com.cme.orderbook.mdp.MdpPacket;
import mktdata.ChannelReset4Encoder;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MessageHeaderEncoder;
import mktdata.SnapshotFullRefresh52Encoder;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.sbe.MessageEncoderFlyweight;

import java.nio.ByteBuffer;

import static java.nio.ByteOrder.LITTLE_ENDIAN;

/**
 * Builds MDP 3.0 packets with the generated encoders, framed exactly as the wire format:
 * packet header, then per message a MsgSize (inclusive of itself), SBE header, body.
 *
 * <pre>
 *   writer.begin(seq, sendingTime);
 *   var m = writer.incrementalBook().transactTime(...);
 *   ... fill groups ...
 *   writer.end(m);
 *   byte[] packet = writer.finish();
 * </pre>
 */
public final class PacketWriter {
    private final UnsafeBuffer buffer;
    private final MessageHeaderEncoder header = new MessageHeaderEncoder();
    private final MDIncrementalRefreshBook46Encoder incrementalBook = new MDIncrementalRefreshBook46Encoder();
    private final SnapshotFullRefresh52Encoder snapshot = new SnapshotFullRefresh52Encoder();
    private final ChannelReset4Encoder channelReset = new ChannelReset4Encoder();

    private int pos;
    private int msgSizePos = -1;

    public PacketWriter() {
        this(64 * 1024);
    }

    public PacketWriter(final int capacity) {
        buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(capacity));
    }

    public PacketWriter begin(final long seqNum, final long sendingTime) {
        pos = 0;
        msgSizePos = -1;
        buffer.putInt(MdpPacket.SEQ_NUM_OFFSET, (int) seqNum, LITTLE_ENDIAN);
        buffer.putLong(MdpPacket.SENDING_TIME_OFFSET, sendingTime, LITTLE_ENDIAN);
        pos = MdpPacket.PACKET_HEADER_LENGTH;
        return this;
    }

    public MDIncrementalRefreshBook46Encoder incrementalBook() {
        return incrementalBook.wrapAndApplyHeader(buffer, openMessage(), header);
    }

    public SnapshotFullRefresh52Encoder snapshot() {
        return snapshot.wrapAndApplyHeader(buffer, openMessage(), header);
    }

    public ChannelReset4Encoder channelReset() {
        return channelReset.wrapAndApplyHeader(buffer, openMessage(), header);
    }

    /** Opens a message with an arbitrary header, for templates without a dedicated helper. */
    public int openMessage() {
        if (msgSizePos >= 0) {
            throw new IllegalStateException("previous message not ended");
        }
        msgSizePos = pos;
        pos += MdpPacket.MSG_SIZE_LENGTH;
        return pos;
    }

    public PacketWriter end(final MessageEncoderFlyweight encoder) {
        return endWithBodyLength(encoder.encodedLength());
    }

    public PacketWriter endWithBodyLength(final int bodyLength) {
        if (msgSizePos < 0) {
            throw new IllegalStateException("no open message");
        }
        final int msgSize = MdpPacket.MSG_SIZE_LENGTH + MdpPacket.SBE_HEADER_LENGTH + bodyLength;
        buffer.putShort(msgSizePos, (short) msgSize, LITTLE_ENDIAN);
        pos = msgSizePos + msgSize;
        msgSizePos = -1;
        return this;
    }

    /** Raw access, for tests that need to corrupt a packet. */
    public MutableDirectBuffer buffer() {
        return buffer;
    }

    public int length() {
        if (msgSizePos >= 0) {
            throw new IllegalStateException("message still open");
        }
        return pos;
    }

    public byte[] finish() {
        final byte[] out = new byte[length()];
        buffer.getBytes(0, out);
        return out;
    }
}
