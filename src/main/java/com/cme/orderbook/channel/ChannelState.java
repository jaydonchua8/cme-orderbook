package com.cme.orderbook.channel;

public enum ChannelState {
    /** Books are not trustworthy: buffering increments, consuming snapshots. Initial state. */
    RECOVERING,
    /** Increments are applied live; snapshot packets are ignored. */
    SYNCED
}
