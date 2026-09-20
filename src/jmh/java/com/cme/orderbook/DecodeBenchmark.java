package com.cme.orderbook;

import com.cme.orderbook.book.MbpBookBuilder;
import com.cme.orderbook.channel.MarketDataChannel;
import com.cme.orderbook.mdp.MdpMessageHandler;
import com.cme.orderbook.mdp.MdpPacketDecoder;
import com.cme.orderbook.testkit.Md;
import com.cme.orderbook.testkit.PacketWriter;
import com.cme.orderbook.testkit.StreamGenerator;
import mktdata.ChannelReset4Decoder;
import mktdata.MDEntryTypeBook;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.MDIncrementalRefreshBook46Encoder;
import mktdata.MDUpdateAction;
import mktdata.SnapshotFullRefresh52Decoder;
import org.agrona.concurrent.UnsafeBuffer;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

import java.util.concurrent.TimeUnit;

/**
 * Decode-path benchmarks. Run with {@code ./gradlew jmh}; the gc profiler's
 * {@code gc.alloc.rate.norm} is the allocation-per-operation figure.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class DecodeBenchmark {
    static final int MESSAGES_PER_PACKET = 3;
    static final int ENTRIES_PER_MESSAGE = 8;

    /** Decode-only handler: reads every field the book would, folds into a checksum. */
    static final class SummingHandler implements MdpMessageHandler {
        long checksum;

        @Override
        public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
            checksum += seqNum + sendingTime;
        }

        @Override
        public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
            checksum += m.transactTime();
            final MDIncrementalRefreshBook46Decoder.NoMDEntriesDecoder g = m.noMDEntries();
            while (g.hasNext()) {
                g.next();
                checksum += g.mDUpdateAction().value() + g.mDEntryType().value() + g.securityID()
                    + g.mDPriceLevel() + g.mDEntryPx().mantissa() + g.mDEntrySize() + g.numberOfOrders() + g.rptSeq();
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
    }

    // --- decodeOnly: a fixed dense packet, 3 messages x 8 entries
    UnsafeBuffer densePacket;
    int densePacketLength;
    final MdpPacketDecoder decoder = new MdpPacketDecoder();
    final SummingHandler summing = new SummingHandler();

    // --- decodeAndApply / channel: a generated valid stream cycled with a reset
    static final int[] SIDS = {1, 2, 3, 4};
    static final int STREAM_PACKETS = 1024;
    UnsafeBuffer[] stream;
    int streamIndex;
    int streamEntries;

    MbpBookBuilder builder;
    MdpMessageHandler builderHandler;

    MarketDataChannel channel;
    UnsafeBuffer resetPacket;

    @Setup
    public void setup() {
        final PacketWriter w = new PacketWriter();
        w.begin(42, 1_690_000_000_000_000_000L);
        for (int msg = 0; msg < MESSAGES_PER_PACKET; msg++) {
            final MDIncrementalRefreshBook46Encoder book = w.incrementalBook().transactTime(msg);
            final MDIncrementalRefreshBook46Encoder.NoMDEntriesEncoder g = book.noMDEntriesCount(ENTRIES_PER_MESSAGE);
            for (int i = 0; i < ENTRIES_PER_MESSAGE; i++) {
                g.next().mDEntrySize(10 + i).securityID(1000 + msg).rptSeq(i).numberOfOrders(i)
                    .mDPriceLevel((short) (1 + i % 4))
                    .mDUpdateAction(MDUpdateAction.get((short) (i % 3)))
                    .mDEntryType(i % 2 == 0 ? MDEntryTypeBook.Bid : MDEntryTypeBook.Offer)
                    .mDEntryPx().mantissa(1_000_000_000L * i);
            }
            book.noOrderIDEntriesCount(0);
            w.end(book);
        }
        final byte[] dense = w.finish();
        densePacket = new UnsafeBuffer(dense);
        densePacketLength = dense.length;

        final StreamGenerator gen = new StreamGenerator(1, SIDS, 10).generate(STREAM_PACKETS);
        stream = new UnsafeBuffer[STREAM_PACKETS];
        for (int i = 0; i < STREAM_PACKETS; i++) {
            stream[i] = new UnsafeBuffer(gen.packet(i + 1));
        }

        builder = new MbpBookBuilder();
        for (final int sid : SIDS) {
            builder.subscribe(sid, 10, 2);
        }
        builderHandler = new MdpMessageHandler() {
            @Override
            public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
            }

            @Override
            public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
                if (!builder.applyIncrement(m)) {
                    throw new IllegalStateException("stream inconsistent at seq " + seqNum);
                }
            }

            @Override
            public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
            }

            @Override
            public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
                builder.resetAll();
            }

            @Override
            public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
            }

            @Override
            public void onPacketEnd(final long seqNum) {
            }
        };

        channel = new MarketDataChannel();
        for (final int sid : SIDS) {
            channel.subscribe(sid, 10, 2);
        }
        final byte[] snap = gen.snapshotAfter(0);
        channel.onSnapshotPacket(new UnsafeBuffer(snap), 0, snap.length);
        resetPacket = new UnsafeBuffer(Md.channelReset(0, 0));
    }

    /** Frame + decode a 3-message, 24-entry packet, touching every field. */
    @Benchmark
    public long decodeOnly() {
        decoder.decode(densePacket, 0, densePacketLength, summing);
        return summing.checksum;
    }

    /** Decode one packet of a realistic stream and apply it to the MBP books. */
    @Benchmark
    public void decodeAndApplyBook(final Blackhole bh) {
        if (streamIndex == 0) {
            decoder.decode(resetPacket, 0, resetPacket.capacity(), builderHandler);
        }
        final UnsafeBuffer p = stream[streamIndex];
        decoder.decode(p, 0, p.capacity(), builderHandler);
        streamIndex = (streamIndex + 1) % STREAM_PACKETS;
        bh.consume(builder.book(1).rptSeq());
    }

    /** Full path: channel sequencing, decode, book apply. Every 1024th op also carries a reset. */
    @Benchmark
    public void channelPacket(final Blackhole bh) {
        if (streamIndex == 0) {
            channel.onIncrementalPacket(resetPacket, 0, resetPacket.capacity());
        }
        final UnsafeBuffer p = stream[streamIndex];
        channel.onIncrementalPacket(p, 0, p.capacity());
        streamIndex = (streamIndex + 1) % STREAM_PACKETS;
        bh.consume(channel.expectedSeq());
    }

}
