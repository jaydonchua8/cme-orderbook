package com.cme.orderbook.mdp;

import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.SnapshotFullRefresh52Decoder;

/**
 * Receives decoded MDP 3.0 messages. Decoders passed to callbacks are flyweights owned by the
 * {@link MdpPacketDecoder} and are only valid for the duration of the callback.
 *
 * <p>Repeating groups must be consumed in schema order within a callback; the packet decoder
 * advances to the next message using MsgSize, so a handler may stop reading a message early.
 */
public interface MdpMessageHandler {
    /** Start of a packet. {@code sendingTime} is nanoseconds since the Unix epoch. */
    void onPacketStart(long seqNum, long sendingTime, int messageCount);

    void onIncrementalRefreshBook(long seqNum, MDIncrementalRefreshBook46Decoder message);

    void onSnapshotFullRefresh(long seqNum, SnapshotFullRefresh52Decoder message);

    void onChannelReset(long seqNum, ChannelReset4Decoder message);

    /** Any template this handler does not model. The message is skipped by the framing loop. */
    void onUnhandledMessage(long seqNum, int templateId, int schemaVersion);

    /** End of a packet; every message in it has been dispatched. */
    void onPacketEnd(long seqNum);
}
