package com.cme.orderbook.channel;

/** Monotonic counters for the channel; read from any thread with the usual caveats. */
public final class ChannelStats {
    long packetsApplied;
    long duplicatePackets;
    long sequenceGaps;
    long packetsBuffered;
    long packetsReplayed;
    long recoveriesStarted;
    long recoveriesRestarted;
    long recoveriesCompleted;
    long bufferOverflows;
    long snapshotsAccepted;
    long snapshotsRejectedStale;
    long snapshotsInvalidated;
    long snapshotsIgnored;
    long snapshotFeedGaps;
    long channelResets;

    public long packetsApplied() {
        return packetsApplied;
    }

    public long duplicatePackets() {
        return duplicatePackets;
    }

    public long sequenceGaps() {
        return sequenceGaps;
    }

    public long packetsBuffered() {
        return packetsBuffered;
    }

    public long packetsReplayed() {
        return packetsReplayed;
    }

    public long recoveriesStarted() {
        return recoveriesStarted;
    }

    public long recoveriesRestarted() {
        return recoveriesRestarted;
    }

    public long recoveriesCompleted() {
        return recoveriesCompleted;
    }

    public long bufferOverflows() {
        return bufferOverflows;
    }

    public long snapshotsAccepted() {
        return snapshotsAccepted;
    }

    /** Snapshots whose LastMsgSeqNumProcessed predates the loss and therefore cannot repair it. */
    public long snapshotsRejectedStale() {
        return snapshotsRejectedStale;
    }

    /** Accepted snapshots later found to predate the first buffered packet. */
    public long snapshotsInvalidated() {
        return snapshotsInvalidated;
    }

    /** Snapshots received while synced or for unsubscribed instruments. */
    public long snapshotsIgnored() {
        return snapshotsIgnored;
    }

    public long snapshotFeedGaps() {
        return snapshotFeedGaps;
    }

    public long channelResets() {
        return channelResets;
    }

    @Override
    public String toString() {
        return "ChannelStats{applied=" + packetsApplied + ", dup=" + duplicatePackets + ", gaps=" + sequenceGaps
            + ", buffered=" + packetsBuffered + ", replayed=" + packetsReplayed
            + ", recoveries=" + recoveriesStarted + "/" + recoveriesRestarted + "/" + recoveriesCompleted
            + ", overflows=" + bufferOverflows + ", snapAccepted=" + snapshotsAccepted
            + ", snapStale=" + snapshotsRejectedStale + ", snapInvalidated=" + snapshotsInvalidated
            + ", snapIgnored=" + snapshotsIgnored + ", snapFeedGaps=" + snapshotFeedGaps
            + ", resets=" + channelResets + '}';
    }
}
