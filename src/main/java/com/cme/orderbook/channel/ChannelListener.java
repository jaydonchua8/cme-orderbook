package com.cme.orderbook.channel;

/** Observability hooks. Called synchronously on the feed thread; implementations must not allocate. */
public interface ChannelListener {
    ChannelListener NONE = new ChannelListener() {
        @Override
        public void onRecoveryStarted(final RecoveryReason reason, final long expectedSeq, final long receivedSeq) {
        }

        @Override
        public void onRecoveryComplete(final long firstReplayedSeq, final long lastReplayedSeq, final int replayedPackets) {
        }

        @Override
        public void onChannelReset(final long seqNum) {
        }
    };

    void onRecoveryStarted(RecoveryReason reason, long expectedSeq, long receivedSeq);

    void onRecoveryComplete(long firstReplayedSeq, long lastReplayedSeq, int replayedPackets);

    void onChannelReset(long seqNum);
}
