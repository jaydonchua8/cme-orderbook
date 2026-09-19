package com.cme.orderbook.mdp;

/**
 * Thrown when a packet cannot be framed: truncated header, MsgSize that runs past the packet, or
 * a message from a different schema. This is an error path; it is the only place the decoder
 * allocates, and it never fires for well-formed input.
 */
public final class MalformedPacketException extends RuntimeException {
    public MalformedPacketException(final String message) {
        super(message);
    }
}
