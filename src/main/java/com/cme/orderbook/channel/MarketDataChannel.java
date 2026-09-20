package com.cme.orderbook.channel;

import com.cme.orderbook.book.InstrumentBook;
import com.cme.orderbook.book.MbpBookBuilder;
import com.cme.orderbook.mdp.MdpMessageHandler;
import com.cme.orderbook.mdp.MdpPacket;
import com.cme.orderbook.mdp.MdpPacketDecoder;
import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.DirectBuffer;

import java.util.Arrays;

import static java.nio.ByteOrder.LITTLE_ENDIAN;

/**
 * One MDP 3.0 channel: sequences the incremental feed, detects loss, and rebuilds books from the
 * snapshot feed with replay of buffered increments.
 *
 * <h2>State machine</h2>
 * <pre>
 *   RECOVERING (initial)
 *     incremental packet  -> copied into the ring buffer (duplicates dropped; a further gap or a
 *                            full buffer restarts buffering from the current packet)
 *     snapshot            -> accepted iff LastMsgSeqNumProcessed >= firstBufferedSeq - 1, i.e. the
 *                            snapshot provably contains everything that was lost; applied to the
 *                            instrument's book
 *     all subscribed instruments accepted and at least one packet buffered
 *                         -> replay the buffer in order (entries with RptSeq <= snapshot RptSeq are
 *                            dropped by the builder), expectedSeq = last buffered + 1, SYNCED
 *   SYNCED
 *     seq == expected     -> apply; a book inconsistency re-enters RECOVERING
 *     seq <  expected     -> duplicate (A/B feed arbitration), dropped
 *     seq >  expected     -> loss; RECOVERING, this packet is the first buffered
 *     snapshot            -> ignored
 *   any state
 *     ChannelReset        -> all books and RptSeq cleared, expectedSeq = seq + 1, SYNCED
 * </pre>
 *
 * <p>Snapshots for an instrument may arrive more than once during a recovery; the latest is kept.
 * Because acceptance is per instrument, a snapshot-feed packet loss just delays that instrument
 * to the next cycle rather than restarting anything.
 *
 * <p>Allocation-free after subscription. Not thread-safe: call from one feed thread.
 */
public final class MarketDataChannel {
    public static final int DEFAULT_BUFFER_PACKETS = 4096;
    public static final int DEFAULT_SLOT_BYTES = 2048;

    private static final long UNKNOWN = -1;

    private final MbpBookBuilder builder;
    private final ChannelListener listener;
    private final ChannelStats stats = new ChannelStats();
    private final PacketRingBuffer buffer;
    private final MdpPacketDecoder incrementalDecoder = new MdpPacketDecoder();
    private final MdpPacketDecoder snapshotDecoder = new MdpPacketDecoder();
    private final ApplyHandler applyHandler = new ApplyHandler();
    private final PeekHandler peekHandler = new PeekHandler();
    private final SnapshotHandler snapshotHandler = new SnapshotHandler();

    private InstrumentBook[] instruments = new InstrumentBook[0];

    private ChannelState state = ChannelState.RECOVERING;
    private long expectedSeq = UNKNOWN;
    private long firstBufferedSeq = UNKNOWN;
    private long lastBufferedSeq = UNKNOWN;
    private int snapshotsAcceptedThisRecovery;
    private long snapshotExpectedSeq = UNKNOWN;
    private boolean replaying;

    public MarketDataChannel() {
        this(new MbpBookBuilder(), ChannelListener.NONE, DEFAULT_BUFFER_PACKETS, DEFAULT_SLOT_BYTES);
    }

    public MarketDataChannel(final MbpBookBuilder builder, final ChannelListener listener,
                             final int bufferPackets, final int slotBytes) {
        this.builder = builder;
        this.listener = listener;
        this.buffer = new PacketRingBuffer(bufferPackets, slotBytes);
        if (builder.instrumentCount() != 0) {
            throw new IllegalArgumentException("subscribe through the channel, not the builder");
        }
        listener.onRecoveryStarted(RecoveryReason.COLD_START, UNKNOWN, UNKNOWN);
        stats.recoveriesStarted++;
    }

    public InstrumentBook subscribe(final int securityId) {
        return subscribe(securityId, MbpBookBuilder.DEFAULT_DEPTH, MbpBookBuilder.DEFAULT_IMPLIED_DEPTH);
    }

    /** Subscribe before feeding packets; subscribing allocates. */
    public InstrumentBook subscribe(final int securityId, final int depth, final int impliedDepth) {
        final InstrumentBook book = builder.subscribe(securityId, depth, impliedDepth);
        instruments = Arrays.copyOf(instruments, instruments.length + 1);
        instruments[instruments.length - 1] = book;
        return book;
    }

    public InstrumentBook book(final int securityId) {
        return builder.book(securityId);
    }

    public MbpBookBuilder builder() {
        return builder;
    }

    public ChannelState state() {
        return state;
    }

    public ChannelStats stats() {
        return stats;
    }

    /** Next incremental sequence number expected, or -1 before the first sync. */
    public long expectedSeq() {
        return expectedSeq;
    }

    /** Packets currently held for replay. */
    public int bufferedPackets() {
        return buffer.size();
    }

    /** Subscribed instruments still lacking an acceptable snapshot in this recovery. */
    public int instrumentsAwaitingSnapshot() {
        return state == ChannelState.SYNCED ? 0 : instruments.length - snapshotsAcceptedThisRecovery;
    }

    // ---------------------------------------------------------------- incremental feed

    public void onIncrementalPacket(final DirectBuffer packet, final int offset, final int length) {
        if (length < MdpPacket.PACKET_HEADER_LENGTH) {
            incrementalDecoder.decode(packet, offset, length, peekHandler); // throws MalformedPacketException
            return;
        }
        final long seq = packet.getInt(offset + MdpPacket.SEQ_NUM_OFFSET, LITTLE_ENDIAN) & 0xFFFF_FFFFL;

        if (state == ChannelState.SYNCED) {
            if (seq == expectedSeq) {
                expectedSeq = seq + 1;
                stats.packetsApplied++;
                incrementalDecoder.decode(packet, offset, length, applyHandler);
                return;
            }
            if (seq < expectedSeq) {
                stats.duplicatePackets++;
                peekForChannelReset(packet, offset, length, seq);
                return;
            }
            stats.sequenceGaps++;
            enterRecovery(RecoveryReason.SEQUENCE_GAP, expectedSeq, seq);
            bufferPacket(packet, offset, length, seq);
            return;
        }

        // RECOVERING
        if (lastBufferedSeq != UNKNOWN && seq <= lastBufferedSeq) {
            stats.duplicatePackets++;
            peekForChannelReset(packet, offset, length, seq);
            return;
        }
        if (lastBufferedSeq != UNKNOWN && seq != lastBufferedSeq + 1) {
            restartBuffering(RecoveryReason.GAP_DURING_RECOVERY, lastBufferedSeq + 1, seq);
        }
        bufferPacket(packet, offset, length, seq);
    }

    private void bufferPacket(final DirectBuffer packet, final int offset, final int length, final long seq) {
        // A dropped or buffered packet still has to be inspected for ChannelReset: CME restarts
        // sequence numbering after one, so it would otherwise look like a duplicate forever.
        if (peekForChannelReset(packet, offset, length, seq)) {
            return;
        }
        if (buffer.isFull()) {
            stats.bufferOverflows++;
            restartBuffering(RecoveryReason.BUFFER_OVERFLOW, firstBufferedSeq, seq);
        }
        if (!buffer.add(packet, offset, length, seq)) {
            // Too large for a slot: we cannot keep it, so treat it as lost and require a snapshot
            // that covers it (the next packet buffered will set the floor above this one).
            restartBuffering(RecoveryReason.OVERSIZED_PACKET, seq, seq + 1);
            return;
        }
        stats.packetsBuffered++;
        lastBufferedSeq = seq;
        if (firstBufferedSeq == UNKNOWN) {
            firstBufferedSeq = seq;
            invalidateSnapshotsBefore(seq - 1);
        }
        completeRecoveryIfReady();
    }

    private boolean peekForChannelReset(final DirectBuffer packet, final int offset, final int length, final long seq) {
        peekHandler.sawChannelReset = false;
        incrementalDecoder.decode(packet, offset, length, peekHandler);
        if (peekHandler.sawChannelReset) {
            handleChannelReset(seq);
            return true;
        }
        return false;
    }

    private void handleChannelReset(final long seq) {
        // Reached at arrival time for every packet (applied, dropped or about to be buffered), so a
        // reset never sits inside the replay buffer: everything before it is moot.
        stats.channelResets++;
        builder.resetAll();
        snapshotsAcceptedThisRecovery = 0;
        buffer.clear();
        firstBufferedSeq = UNKNOWN;
        lastBufferedSeq = UNKNOWN;
        expectedSeq = seq + 1;
        state = ChannelState.SYNCED;
        listener.onChannelReset(seq);
    }

    private void enterRecovery(final RecoveryReason reason, final long expected, final long received) {
        state = ChannelState.RECOVERING;
        buffer.clear();
        firstBufferedSeq = UNKNOWN;
        lastBufferedSeq = UNKNOWN;
        for (final InstrumentBook book : instruments) {
            book.snapshotSeq(InstrumentBook.NO_SNAPSHOT);
        }
        snapshotsAcceptedThisRecovery = 0;
        stats.recoveriesStarted++;
        listener.onRecoveryStarted(reason, expected, received);
    }

    /**
     * Discards the buffer and starts again with the next packet as the floor. Snapshots already
     * accepted stay valid only if they also cover the new floor; that is checked when the next
     * packet is buffered.
     */
    private void restartBuffering(final RecoveryReason reason, final long expected, final long received) {
        buffer.clear();
        firstBufferedSeq = UNKNOWN;
        lastBufferedSeq = UNKNOWN;
        stats.recoveriesRestarted++;
        listener.onRecoveryStarted(reason, expected, received);
    }

    private void invalidateSnapshotsBefore(final long floorSeq) {
        for (final InstrumentBook book : instruments) {
            final long snapSeq = book.snapshotSeq();
            if (snapSeq != InstrumentBook.NO_SNAPSHOT && snapSeq < floorSeq) {
                book.snapshotSeq(InstrumentBook.NO_SNAPSHOT);
                snapshotsAcceptedThisRecovery--;
                stats.snapshotsInvalidated++;
            }
        }
    }

    private void completeRecoveryIfReady() {
        if (state != ChannelState.RECOVERING || replaying
            || firstBufferedSeq == UNKNOWN
            || snapshotsAcceptedThisRecovery < instruments.length) {
            return;
        }
        final long first = firstBufferedSeq;
        final long last = lastBufferedSeq;

        state = ChannelState.SYNCED;
        replaying = true;
        int replayed = 0;
        try {
            for (int i = 0; i < buffer.size() && state == ChannelState.SYNCED; i++) {
                expectedSeq = buffer.seq(i) + 1;
                stats.packetsReplayed++;
                replayed++;
                incrementalDecoder.decode(buffer.store(), buffer.offset(i), buffer.length(i), applyHandler);
            }
        } finally {
            replaying = false;
        }
        if (state == ChannelState.SYNCED) {
            buffer.clear();
            firstBufferedSeq = UNKNOWN;
            lastBufferedSeq = UNKNOWN;
            stats.recoveriesCompleted++;
            listener.onRecoveryComplete(first, last, replayed);
        }
        // else: replay hit an inconsistency and enterRecovery already reset the buffer; the
        // remaining buffered packets are covered by the next snapshot because the new floor is
        // above the corrupting packet.
    }

    // ---------------------------------------------------------------- snapshot feed

    public void onSnapshotPacket(final DirectBuffer packet, final int offset, final int length) {
        snapshotDecoder.decode(packet, offset, length, snapshotHandler);
    }

    private void onSnapshot(final SnapshotFullRefresh52Decoder m) {
        if (state != ChannelState.RECOVERING) {
            stats.snapshotsIgnored++;
            return;
        }
        final InstrumentBook book = builder.book(m.securityID());
        if (book == null) {
            stats.snapshotsIgnored++;
            return;
        }
        final long lastProcessed = m.lastMsgSeqNumProcessed();
        if (firstBufferedSeq != UNKNOWN && lastProcessed < firstBufferedSeq - 1) {
            stats.snapshotsRejectedStale++;
            return;
        }
        final boolean firstForInstrument = book.snapshotSeq() == InstrumentBook.NO_SNAPSHOT;
        if (!builder.applySnapshot(m)) {
            // malformed level sequence: the book is partially written, keep waiting for a good one
            if (!firstForInstrument) {
                snapshotsAcceptedThisRecovery--;
            }
            book.snapshotSeq(InstrumentBook.NO_SNAPSHOT);
            stats.snapshotsIgnored++;
            return;
        }
        book.snapshotSeq(lastProcessed);
        if (firstForInstrument) {
            snapshotsAcceptedThisRecovery++;
        }
        stats.snapshotsAccepted++;
        completeRecoveryIfReady();
    }

    // ---------------------------------------------------------------- handlers

    /** Live and replay path: applies book messages, honours ChannelReset. */
    private final class ApplyHandler implements MdpMessageHandler {
        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
            if (state != ChannelState.SYNCED) {
                return; // an earlier message in this packet already broke sync
            }
            if (!builder.applyIncrement(m)) {
                enterRecovery(RecoveryReason.INCONSISTENT_BOOK, seqNum, seqNum);
            }
        }

        @Override
        public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
            // Snapshots do not travel on the incremental feed; ignore rather than trust.
            stats.snapshotsIgnored++;
        }

        @Override
        public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
            handleChannelReset(seqNum);
        }

        @Override
        public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
        }

        @Override
        public void onPacketEnd(final long seqNum) {
        }
    }

    /** Used on dropped and buffered packets: only looks for ChannelReset. */
    private static final class PeekHandler implements MdpMessageHandler {
        boolean sawChannelReset;

        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
        }

        @Override
        public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
        }

        @Override
        public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
            sawChannelReset = true;
        }

        @Override
        public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
        }

        @Override
        public void onPacketEnd(final long seqNum) {
        }
    }

    private final class SnapshotHandler implements MdpMessageHandler {
        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
            // Only a forward jump is loss; a jump back is a new cycle or a duplicate. Per-instrument
            // acceptance means a lost snapshot packet just defers that instrument to the next cycle.
            if (snapshotExpectedSeq != UNKNOWN && seqNum > snapshotExpectedSeq) {
                stats.snapshotFeedGaps++;
            }
            snapshotExpectedSeq = seqNum + 1;
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
        }

        @Override
        public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
            onSnapshot(m);
        }

        @Override
        public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
        }

        @Override
        public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
        }

        @Override
        public void onPacketEnd(final long seqNum) {
        }
    }
}
