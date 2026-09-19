package com.cme.orderbook.testkit;

import com.cme.orderbook.mdp.MdpMessageHandler;
import mktdata.ChannelReset4Decoder;
import mktdata.MDIncrementalRefreshBook46Decoder;
import mktdata.SnapshotFullRefresh52Decoder;

import java.util.ArrayList;
import java.util.List;

/** Records a readable trace of every callback, for asserting dispatch order in tests. */
public final class RecordingHandler implements MdpMessageHandler {
    public final List<String> events = new ArrayList<>();

    @Override
    public void onPacketStart(final long seqNum, final long sendingTime, final int messageCount) {
        events.add("start seq=" + seqNum + " time=" + sendingTime + " msgs=" + messageCount);
    }

    @Override
    public void onIncrementalRefreshBook(final long seqNum, final MDIncrementalRefreshBook46Decoder m) {
        final StringBuilder sb = new StringBuilder("book seq=").append(seqNum).append(" tt=").append(m.transactTime());
        final MDIncrementalRefreshBook46Decoder.NoMDEntriesDecoder g = m.noMDEntries();
        while (g.hasNext()) {
            g.next();
            sb.append(" [").append(g.mDUpdateAction()).append(' ').append(g.mDEntryType())
                .append(" sid=").append(g.securityID()).append(" lvl=").append(g.mDPriceLevel())
                .append(" px=").append(g.mDEntryPx().mantissa()).append(" qty=").append(g.mDEntrySize())
                .append(" n=").append(g.numberOfOrders()).append(" rpt=").append(g.rptSeq()).append(']');
        }
        events.add(sb.toString());
    }

    @Override
    public void onSnapshotFullRefresh(final long seqNum, final SnapshotFullRefresh52Decoder m) {
        final StringBuilder sb = new StringBuilder("snap seq=").append(seqNum)
            .append(" sid=").append(m.securityID()).append(" last=").append(m.lastMsgSeqNumProcessed())
            .append(" tot=").append(m.totNumReports()).append(" rpt=").append(m.rptSeq());
        final SnapshotFullRefresh52Decoder.NoMDEntriesDecoder g = m.noMDEntries();
        while (g.hasNext()) {
            g.next();
            sb.append(" [").append(g.mDEntryType()).append(" lvl=").append(g.mDPriceLevel())
                .append(" px=").append(g.mDEntryPx().mantissa()).append(" qty=").append(g.mDEntrySize())
                .append(" n=").append(g.numberOfOrders()).append(']');
        }
        events.add(sb.toString());
    }

    @Override
    public void onChannelReset(final long seqNum, final ChannelReset4Decoder m) {
        events.add("reset seq=" + seqNum + " tt=" + m.transactTime());
    }

    @Override
    public void onUnhandledMessage(final long seqNum, final int templateId, final int schemaVersion) {
        events.add("unhandled seq=" + seqNum + " template=" + templateId + " v=" + schemaVersion);
    }

    @Override
    public void onPacketEnd(final long seqNum) {
        events.add("end seq=" + seqNum);
    }
}
