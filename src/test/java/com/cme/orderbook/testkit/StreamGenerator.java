package com.cme.orderbook.testkit;

import com.cme.orderbook.book.BookSide;
import com.cme.orderbook.book.InstrumentBook;
import com.cme.orderbook.book.MbpBookBuilder;
import com.cme.orderbook.mdp.MdpMessageHandler;
import com.cme.orderbook.mdp.MdpPacketDecoder;
import mktdata.ChannelReset4Decoder;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MDUpdateAction;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.concurrent.UnsafeBuffer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Generates a deterministic, internally consistent incremental stream for several instruments,
 * maintaining a "truth" book as it goes. Every operation is valid for the book at that moment
 * (levels exist, RptSeq is contiguous per instrument), as an exchange would produce.
 *
 * <p>Snapshots as of any packet are captured at generation time, so tests can hand the channel
 * exactly what the exchange's snapshot feed would have published after sequence N.
 */
public final class StreamGenerator {
    private final Random random;
    private final int[] securityIds;
    private final int depth;
    private final MbpBookBuilder truth = new MbpBookBuilder();
    private final Map<Integer, Long> rptSeq = new HashMap<>();
    private final List<byte[]> packets = new ArrayList<>();
    private final Map<Long, byte[]> snapshotAfter = new HashMap<>();
    private final Map<Long, Map<Integer, byte[]>> snapshotAfterBySid = new HashMap<>();
    private final MdpPacketDecoder decoder = new MdpPacketDecoder();
    private long nextSnapshotSeq = 1;
    private long transactTime = 1_690_000_000_000_000_000L;

    public StreamGenerator(final long seed, final int[] securityIds, final int depth) {
        this.random = new Random(seed);
        this.securityIds = securityIds.clone();
        this.depth = depth;
        for (final int sid : securityIds) {
            truth.subscribe(sid, depth, 2);
            rptSeq.put(sid, 0L);
        }
        captureSnapshots(0);
    }

    public int[] securityIds() {
        return securityIds;
    }

    public int depth() {
        return depth;
    }

    /** The truth book in its state after every generated packet. */
    public InstrumentBook truth(final int securityId) {
        return truth.book(securityId);
    }

    /** Packet with sequence {@code seq} (1-based). */
    public byte[] packet(final long seq) {
        return packets.get((int) (seq - 1));
    }

    public int packetCount() {
        return packets.size();
    }

    /**
     * Snapshot-feed packet containing one SnapshotFullRefresh per instrument with
     * LastMsgSeqNumProcessed = {@code seq}, reflecting the books after packet {@code seq}.
     */
    public byte[] snapshotAfter(final long seq) {
        final byte[] p = snapshotAfter.get(seq);
        if (p == null) {
            throw new IllegalArgumentException("no snapshot captured for seq " + seq);
        }
        return p;
    }

    /** Generates {@code n} more packets, each with 1..4 random valid operations. */
    public StreamGenerator generate(final int n) {
        for (int i = 0; i < n; i++) {
            final long seq = packets.size() + 1;
            final int ops = 1 + random.nextInt(4);
            final Md.Entry[] entries = new Md.Entry[ops];
            for (int k = 0; k < ops; k++) {
                entries[k] = randomOp();
                applyToTruth(seq, entries[k]);
            }
            transactTime += 1 + random.nextInt(1_000_000);
            packets.add(Md.increment(seq, transactTime, entries));
            captureSnapshots(seq);
        }
        return this;
    }

    private Md.Entry randomOp() {
        final int sid = securityIds[random.nextInt(securityIds.length)];
        final InstrumentBook book = truth.book(sid);
        final boolean bid = random.nextBoolean();
        final BookSide side = bid ? book.bids() : book.offers();
        final MDEntryTypeBook type = bid ? MDEntryTypeBook.Bid : MDEntryTypeBook.Offer;
        final long rpt = rptSeq.merge(sid, 1L, Long::sum);
        final long base = 4_500_000_000_000L + sid * 1_000_000_000L;

        final int size = side.size();
        final int roll = random.nextInt(100);
        if (size == 0 || roll < 40) {
            final int level = 1 + random.nextInt(Math.min(size + 1, depth));
            final long px = base + (bid ? -level : level) * 250_000_000L + random.nextInt(4) * 1_000_000L;
            return new Md.Entry(MDUpdateAction.New, type, sid, level, px, 1 + random.nextInt(500), 1 + random.nextInt(20), rpt);
        }
        final int level = 1 + random.nextInt(size);
        if (roll < 75) {
            return new Md.Entry(MDUpdateAction.Change, type, sid, level, side.price(level), 1 + random.nextInt(500), 1 + random.nextInt(20), rpt);
        }
        if (roll < 95) {
            return new Md.Entry(MDUpdateAction.Delete, type, sid, level, side.price(level), 0, 0, rpt);
        }
        if (roll < 97) {
            return new Md.Entry(MDUpdateAction.DeleteThru, type, sid, level, 0, 0, 0, rpt);
        }
        return new Md.Entry(MDUpdateAction.DeleteFrom, type, sid, level, 0, 0, 0, rpt);
    }

    private void applyToTruth(final long seq, final Md.Entry e) {
        final byte[] one = Md.increment(seq, transactTime, e);
        decoder.decode(new UnsafeBuffer(one), 0, one.length, new MdpMessageHandler() {
            @Override
            public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
            }

            @Override
            public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
                if (!truth.applyIncrement(m)) {
                    throw new IllegalStateException("generator produced an invalid op: " + e);
                }
            }

            @Override
            public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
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
        });
    }

    /** Snapshot-feed packet for a single instrument as of packet {@code seq}. */
    public byte[] snapshotAfter(final long seq, final int securityId) {
        final Map<Integer, byte[]> bySid = snapshotAfterBySid.get(seq);
        if (bySid == null || !bySid.containsKey(securityId)) {
            throw new IllegalArgumentException("no snapshot captured for seq " + seq + " sid " + securityId);
        }
        return bySid.get(securityId);
    }

    private void captureSnapshots(final long seq) {
        final PacketWriter all = new PacketWriter();
        all.begin(nextSnapshotSeq++, transactTime);
        final Map<Integer, byte[]> bySid = new HashMap<>();
        for (final int sid : securityIds) {
            Md.writeSnapshotOf(all, truth.book(sid), seq, securityIds.length);
            bySid.put(sid, Md.snapshotOf(nextSnapshotSeq++, truth.book(sid), seq, securityIds.length));
        }
        snapshotAfter.put(seq, all.finish());
        snapshotAfterBySid.put(seq, bySid);
    }
}
