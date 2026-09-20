# cme-orderbook

A Market By Price limit order book fed by a zero-allocation decoder for CME MDP 3.0 market
data, built and verified entirely against packets encoded from CME's real SBE schema.

There is no live feed here. Every packet the decoder sees in tests and benchmarks is produced by
the *encoders* generated from the same schema, so the round trip is exercised against the
published wire format rather than a hand-written approximation of it.

## Schema

`schema/templates_FixBinary.xml` is CME's production MDP 3.0 template (schema id 1, version 13),
retrieved unmodified from `ftp://ftp.cmegroup.com/SBEFix/Production/Templates/`. Provenance,
size and SHA-256 are in [`schema/PROVENANCE.md`](schema/PROVENANCE.md);
`SchemaProvenanceTest` fails the build if the file changes.

Java codecs are generated at build time by [Real Logic's SBE tool](https://github.com/real-logic/simple-binary-encoding)
into `build/generated/sbe` (package `mktdata`). They are not committed; the schema is the source
of truth. `./gradlew generateSbe` regenerates them.

## Layout

```
schema/                         CME schema + provenance
src/main/java/com/cme/orderbook/
  mdp/      MdpPacketDecoder    frames a packet, dispatches SBE messages to MdpMessageHandler
            MdpPacket           wire-layout constants
  book/     BookSide            one side: fixed-depth positional price levels
            InstrumentBook      direct + implied sides, RptSeq, recovery bookkeeping
            MbpBookBuilder      applies MDIncrementalRefreshBook46 / SnapshotFullRefresh52
  channel/  MarketDataChannel   sequencing, gap detection, snapshot recovery, replay
            PacketRingBuffer    preallocated store for increments received while recovering
            ChannelStats, ChannelListener, ChannelState, RecoveryReason
src/test/java/com/cme/orderbook/
  testkit/  PacketWriter        frames packets per the wire format using the generated encoders
            Md                  terse builders for increments, snapshots, channel resets
            StreamGenerator     deterministic valid multi-instrument streams + exchange-side snapshots
            AllocationMeter     per-thread allocation counter used to enforce zero allocation
src/jmh/java/com/cme/orderbook/
            DecodeBenchmark     decode-only, decode+book, full channel; gc profiler
```

## Wire format

An MDP 3.0 UDP packet (all little-endian, as the schema declares):

```
offset  size  field
0       4     MsgSeqNum     uint32   per-channel packet sequence number
4       8     SendingTime   uint64   ns since Unix epoch
12      2     MsgSize       uint16   length of the message *including* this field
14      8     SBE message header: blockLength, templateId, schemaId, version (uint16 each)
22      n     message body: root block, then repeating groups
...           next MsgSize / header / body until the end of the packet
```

`MdpPacketDecoder.decode(buffer, offset, length, handler)` validates the whole `MsgSize` chain
before dispatching anything, then wraps a flyweight decoder per message and calls the handler.
Advancing by `MsgSize` (not the decoder's own encoded length) means a handler may stop reading a
message early — e.g. ignore the `NoOrderIDEntries` group — and the next message is still found.
Templates it does not model go to `onUnhandledMessage`. Malformed framing throws
`MalformedPacketException`; that is the only allocation in the decoder and never fires on
well-formed input.

Handled templates: `MDIncrementalRefreshBook46`, `SnapshotFullRefresh52`, `ChannelReset4`.

## Book

`BookSide` holds up to `depth` levels in parallel `long[] price` (PRICENULL9 mantissa, exponent
−9), `int[] qty`, `int[] orders`; levels are 1-based and always contiguous from the top. The
operations implement CME's positional MBP semantics:

| MDUpdateAction | effect |
|---|---|
| New        | insert at level L, deeper levels shift down, the level beyond `depth` drops |
| Change     | update qty / orders at L in place |
| Delete     | remove L, deeper levels shift up |
| DeleteThru | remove levels 1..L |
| DeleteFrom | remove levels L..depth |
| Overlay    | replace L in place (snapshots, implied books) |

An operation that references a level inconsistent with the book (delete of a level that does not
exist, insert beyond the next empty level) returns `false` rather than guessing; the channel
treats that as loss of sync.

`InstrumentBook` has four sides — direct bid/offer at the instrument's depth, implied bid/offer at
the implied depth (CME publishes 2). `MbpBookBuilder` routes entries by `SecurityID` to
subscribed instruments (Agrona `Int2ObjectHashMap`, no boxing) and drops **stale** entries whose
`RptSeq` is at or below the instrument's current `RptSeq`. That single rule is what makes replay
after recovery safe: a snapshot sets the instrument's `RptSeq`, and replaying buffered increments
then applies exactly the entries the snapshot did not contain. `MDEntryType=BookReset` clears the
instrument; `ChannelReset` clears everything including `RptSeq`.

## Sequencing and recovery

`MarketDataChannel` owns one channel's incremental and snapshot feeds. You feed it packets from
both (`onIncrementalPacket`, `onSnapshotPacket`); when to join the snapshot multicast group is
your call — poll `state()`.

```
RECOVERING (initial)
  incremental packet -> copied into the ring buffer
                        duplicates (seq <= last buffered) dropped
                        a further gap, a full buffer or an oversized packet restarts
                        buffering from the current packet
  snapshot           -> accepted iff LastMsgSeqNumProcessed >= firstBufferedSeq - 1
                        (it provably contains everything that was lost); applied to the book
  all subscribed instruments accepted, buffer non-empty
                     -> replay the buffer in order; RptSeq filter drops what the snapshot
                        already reflects; expectedSeq = last buffered + 1; SYNCED
SYNCED
  seq == expected    -> apply; a book inconsistency re-enters RECOVERING
  seq <  expected    -> duplicate (A/B feed arbitration), dropped
  seq >  expected    -> loss; RECOVERING with this packet as the first buffered
  snapshot           -> ignored
any state
  ChannelReset       -> books and RptSeq cleared, expectedSeq = seq + 1, SYNCED
```

Points that matter in practice:

- **Snapshot age.** A snapshot taken *before* the loss cannot repair it — the lost packets are
  neither in the snapshot nor in the buffer. Hence the `LastMsgSeqNumProcessed >= firstBufferedSeq - 1`
  rule. Before the first packet is buffered (cold start, or after an inconsistency) any snapshot
  is provisionally accepted; when the first packet arrives, snapshots that do not reach its floor
  are invalidated and awaited again.
- **Per-instrument acceptance.** Each instrument's snapshot is judged and applied on its own, so
  a lost snapshot-feed packet defers that instrument to the next cycle instead of restarting the
  recovery. A fresher snapshot for an already accepted instrument replaces it.
- **Restarts keep what is still valid.** After a second gap or a buffer overflow the buffer is
  cleared and the floor moves up; accepted snapshots are re-checked against the new floor rather
  than discarded wholesale.
- **ChannelReset is honoured on arrival**, even when the packet's sequence number looks like a
  duplicate (CME restarts numbering after one). Dropped and to-be-buffered packets are peeked for
  it. A reset can therefore never sit inside the replay buffer.
- **Heartbeats.** A loss of the most recent packet is invisible until the next packet arrives;
  on a real channel that is at worst the next `AdminHeartbeat12`, which consumes a sequence
  number like any other packet and is dispatched as an unhandled template.

`ChannelStats` counts every branch (applied, duplicates, gaps, buffered, replayed, restarts,
overflows, snapshots accepted / rejected-stale / invalidated / ignored, resets).
`ChannelListener` gets recovery start/complete and reset callbacks.

## Zero allocation

This is enforced, not aspired to:

- `DecodeAllocationTest`, `BookAllocationTest` and `ChannelAllocationTest` read HotSpot's
  per-thread allocation counter (`com.sun.management.ThreadMXBean`) around 200k packet decodes
  (5k × 65 packets for the channel) and assert **exactly 0 bytes**. `AllocationMeterTest` proves
  the meter detects a 144-byte allocation, so the zero is not vacuous.
- The meter takes the minimum of three measured runs after warm-up: HotSpot charges a few dozen
  bytes to the thread at tier-transition points (observed at fixed iteration counts, and never
  again across a 26-million-packet probe). A real per-iteration leak shows in every run.
- JMH's gc profiler reports `gc.alloc.rate.norm` ≈ 10⁻⁴ B/op and `gc.count = 0` on all three
  benchmarks (the residual is JMH's own iteration bookkeeping).

How: every decoder/encoder is a flyweight created once; groups are iterated with
`hasNext()/next()` (never enhanced-for or `toString`); book storage is primitive arrays; the
instrument map is `Int2ObjectHashMap`; the recovery buffer is one preallocated direct buffer with
fixed slots; enums come from the generated `get(value)` switch. Subscribing allocates, decoding
does not.

## Benchmarks

`./gradlew jmh` (JMH 1.37, 1 fork, 3×2 s warm-up, 5×2 s measurement, gc profiler). Apple Silicon,
Temurin 21.0.12.1:

| benchmark | what | ns/op | alloc |
|---|---|---|---|
| `decodeOnly` | frame + decode a 3-message, 24-entry packet, read every field | 212.5 ± 0.6 | 0.001 B/op |
| `decodeAndApplyBook` | one packet of a realistic 4-instrument stream (avg 2.5 entries) → books | 80.5 ± 11.3 | ≈10⁻⁴ B/op |
| `channelPacket` | same stream through `MarketDataChannel` (sequencing + decode + book) | 85.7 ± 5.7 | ≈10⁻⁴ B/op |

`gc.count = 0` for all three. Roughly 9 ns per MD entry decoded; the channel's sequencing adds
about 5 ns per packet over the bare builder.

## Tests

`./gradlew test` — 61 tests.

- **Codec round trip**: encode with the generated encoder, decode with the generated decoder,
  every field asserted.
- **Framing**: multi-message packets, unsigned sequence numbers, unhandled templates skipped by
  `MsgSize`, handler ignoring a trailing group, truncated / oversize / undersize / foreign-schema
  packets rejected before anything is dispatched.
- **Book**: every action against hand-written level arrays, depth overflow, implied depth,
  multi-instrument routing, stale `RptSeq` filtering, snapshot replacement, resets.
- **Recovery**: streams come from `StreamGenerator`, which emits valid operations for several
  instruments while maintaining a truth book and capturing the exchange-side snapshot as of every
  sequence number. Each scenario ends by asserting the channel's books equal the truth: cold start,
  snapshot older than the first packet, steady state with A/B duplicates, gap with snapshot taken
  at / after the loss, snapshot taken before the loss rejected, second gap during recovery with
  snapshot invalidation, buffer overflow, duplicates while recovering, per-instrument completion,
  inconsistent increment, `ChannelReset` in each state, snapshot-feed edge cases, and a 30-seed
  randomised soak with 6% loss, duplication, late duplicates and lagging snapshots (500 seeds
  were run once during development; all converged).

## Build

Java 21, Gradle 8.14 via the wrapper. Agrona 2.x reaches `jdk.internal.misc.Unsafe`, so any JVM
running this code needs `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED` (plus `java.nio`
and `sun.nio.ch`); the build passes them to tests and JMH.

```
./gradlew test        # generates codecs, runs the suite
./gradlew jmh         # benchmarks; results in build/results/jmh/results.txt
./gradlew generateSbe # codecs only, into build/generated/sbe
```

## Not covered, on purpose

- **No live feed.** Nothing here opens a socket. Multicast join, A/B arbitration timing and
  TCP replay are outside the scope; the channel consumes packets from whoever receives them.
- **Market By Order** (`MDIncrementalRefreshOrderBook47`, `SnapshotFullRefreshOrderBook53`) is
  not built. The framing, sequencing and recovery machinery carry over unchanged; it is the
  natural next step.
- **Instrument definitions** (`54`–`58`) are not decoded; book depth is configured at
  subscription (default 10 direct, 2 implied, CME's standard for outrights).
- **Strict `RptSeq` continuity** is not checked. `RptSeq` increments per instrument across *all*
  incremental templates (trades, statistics, …), so enforcing `RptSeq == last + 1` requires
  decoding every incremental template on the channel. The stale filter (`RptSeq <= last`) is
  applied; packet-level sequence numbers are the loss detector.
- **Per-instrument recovery.** A book inconsistency re-snapshots the whole channel rather than
  the one instrument; simpler, and correct.
- Snapshot-feed sequence gaps are counted, not acted on, because acceptance is per instrument.
