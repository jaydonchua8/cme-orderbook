package com.cme.orderbook.mdp;

import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MessageHeaderDecoder;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.DirectBuffer;

import static com.cme.orderbook.mdp.MdpPacket.MIN_MSG_SIZE;
import static com.cme.orderbook.mdp.MdpPacket.MSG_SIZE_LENGTH;
import static com.cme.orderbook.mdp.MdpPacket.PACKET_HEADER_LENGTH;
import static com.cme.orderbook.mdp.MdpPacket.SBE_HEADER_LENGTH;
import static com.cme.orderbook.mdp.MdpPacket.SCHEMA_ID;
import static com.cme.orderbook.mdp.MdpPacket.SENDING_TIME_OFFSET;
import static com.cme.orderbook.mdp.MdpPacket.SEQ_NUM_OFFSET;
import static java.nio.ByteOrder.LITTLE_ENDIAN;

/**
 * Frames an MDP 3.0 packet and dispatches each SBE message to an {@link MdpMessageHandler}.
 *
 * <p>Allocation-free for well-formed packets: every decoder is a flyweight created once here and
 * re-wrapped per message. Not thread-safe; one instance per feed thread.
 */
public final class MdpPacketDecoder {
    private final MessageHeaderDecoder header = new MessageHeaderDecoder();
    private final MDIncrementalRefreshBook46Decoder incrementalBook = new MDIncrementalRefreshBook46Decoder();
    private final SnapshotFullRefresh52Decoder snapshot = new SnapshotFullRefresh52Decoder();
    private final ChannelReset4Decoder channelReset = new ChannelReset4Decoder();

    /**
     * Decodes one packet occupying {@code [offset, offset + length)} of {@code buffer}.
     *
     * @return the packet sequence number
     * @throws MalformedPacketException if the packet cannot be framed
     */
    public long decode(final DirectBuffer buffer, final int offset, final int length, final MdpMessageHandler handler) {
        if (length < PACKET_HEADER_LENGTH) {
            throw new MalformedPacketException("packet shorter than header: " + length);
        }
        final int end = offset + length;
        final long seqNum = buffer.getInt(offset + SEQ_NUM_OFFSET, LITTLE_ENDIAN) & 0xFFFF_FFFFL;
        final long sendingTime = buffer.getLong(offset + SENDING_TIME_OFFSET, LITTLE_ENDIAN);

        handler.onPacketStart(seqNum, sendingTime, countMessages(buffer, offset + PACKET_HEADER_LENGTH, end));

        int pos = offset + PACKET_HEADER_LENGTH;
        while (pos < end) {
            final int msgSize = buffer.getShort(pos, LITTLE_ENDIAN) & 0xFFFF;
            final int msgEnd = pos + msgSize;
            // countMessages already validated msgSize against MIN_MSG_SIZE and end
            final int headerOffset = pos + MSG_SIZE_LENGTH;
            header.wrap(buffer, headerOffset);
            if (header.schemaId() != SCHEMA_ID) {
                throw new MalformedPacketException("unexpected schemaId " + header.schemaId() + " at seq " + seqNum);
            }
            final int bodyOffset = headerOffset + SBE_HEADER_LENGTH;
            final int blockLength = header.blockLength();
            final int version = header.version();
            if (bodyOffset + blockLength > msgEnd) {
                throw new MalformedPacketException("blockLength " + blockLength + " exceeds MsgSize at seq " + seqNum);
            }

            switch (header.templateId()) {
                case MDIncrementalRefreshBook46Decoder.TEMPLATE_ID -> {
                    incrementalBook.wrap(buffer, bodyOffset, blockLength, version);
                    handler.onIncrementalRefreshBook(seqNum, incrementalBook);
                }
                case SnapshotFullRefresh52Decoder.TEMPLATE_ID -> {
                    snapshot.wrap(buffer, bodyOffset, blockLength, version);
                    handler.onSnapshotFullRefresh(seqNum, snapshot);
                }
                case ChannelReset4Decoder.TEMPLATE_ID -> {
                    channelReset.wrap(buffer, bodyOffset, blockLength, version);
                    handler.onChannelReset(seqNum, channelReset);
                }
                default -> handler.onUnhandledMessage(seqNum, header.templateId(), version);
            }
            pos = msgEnd;
        }
        handler.onPacketEnd(seqNum);
        return seqNum;
    }

    /**
     * Walks the MsgSize chain once, validating framing before any message is dispatched so a
     * handler never sees a partially-good packet.
     */
    private static int countMessages(final DirectBuffer buffer, final int start, final int end) {
        int count = 0;
        int pos = start;
        while (pos < end) {
            if (end - pos < MSG_SIZE_LENGTH) {
                throw new MalformedPacketException("trailing bytes shorter than MsgSize field");
            }
            final int msgSize = buffer.getShort(pos, LITTLE_ENDIAN) & 0xFFFF;
            if (msgSize < MIN_MSG_SIZE) {
                throw new MalformedPacketException("MsgSize " + msgSize + " below minimum " + MIN_MSG_SIZE);
            }
            if (pos + msgSize > end) {
                throw new MalformedPacketException("MsgSize " + msgSize + " runs past end of packet");
            }
            pos += msgSize;
            count++;
        }
        return count;
    }
}
