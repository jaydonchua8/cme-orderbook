package com.cme.orderbook.channel;

public enum RecoveryReason {
    COLD_START,
    /** Incremental packet sequence jumped forward; packets were lost. */
    SEQUENCE_GAP,
    /** An increment referenced a level inconsistent with the book. */
    INCONSISTENT_BOOK,
    /** A further loss while already buffering; buffering restarted from the new packet. */
    GAP_DURING_RECOVERY,
    /** Increment buffer filled before snapshots completed; buffering restarted. */
    BUFFER_OVERFLOW,
    /** A packet larger than a buffer slot could not be retained; treated as lost. */
    OVERSIZED_PACKET
}
