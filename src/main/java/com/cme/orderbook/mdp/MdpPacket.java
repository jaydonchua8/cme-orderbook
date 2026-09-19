package com.cme.orderbook.mdp;

import mktdata.MessageHeaderDecoder;

/**
 * Layout constants for a CME MDP 3.0 UDP packet.
 *
 * <pre>
 *  offset  size  field
 *  0       4     MsgSeqNum    uint32  packet sequence number, per channel/feed
 *  4       8     SendingTime  uint64  nanoseconds since Unix epoch
 *  12      2     MsgSize      uint16  length of this message including the 2-byte MsgSize field
 *  14      8     SBE message header (blockLength, templateId, schemaId, version)
 *  22      n     SBE message body (root block + repeating groups)
 *  ...           next message: MsgSize, SBE header, body — until end of packet
 * </pre>
 *
 * All fields are little-endian, as declared by the schema.
 */
public final class MdpPacket {
    public static final int SEQ_NUM_OFFSET = 0;
    public static final int SENDING_TIME_OFFSET = 4;
    public static final int PACKET_HEADER_LENGTH = 12;

    public static final int MSG_SIZE_LENGTH = 2;
    public static final int SBE_HEADER_LENGTH = MessageHeaderDecoder.ENCODED_LENGTH;
    /** Smallest legal MsgSize: the size field plus an SBE header with an empty body. */
    public static final int MIN_MSG_SIZE = MSG_SIZE_LENGTH + SBE_HEADER_LENGTH;

    public static final int SCHEMA_ID = MessageHeaderDecoder.SCHEMA_ID;

    private MdpPacket() {
    }
}
