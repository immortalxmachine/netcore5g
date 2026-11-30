package com.netcore5g.upf;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * Cumulative UPF counters, served as JSON on GET /metrics (format: docs/CONTRACTS.md).
 *
 * THE RACE WE ARE AVOIDING: with a plain {@code long packetsIn; packetsIn++;} the ++ is really
 * three steps: READ the value, ADD 1, WRITE it back. If two worker threads both read 41, both
 * compute 42 and both write 42, one increment is lost ("lost update"). With many threads
 * and millions of packets the counter silently drifts low. (volatile does NOT fix this: it
 * makes the read/write visible, but the read-add-write is still not atomic.)
 *
 * FIXES:
 *  - synchronized block: correct, but every packet would take the same lock -> threads queue up.
 *  - AtomicLong.incrementAndGet(): a lock-free CAS (compare-and-swap) loop. Correct, but under
 *    heavy contention all cores hammer ONE memory location / cache line and CAS retries pile up.
 *  - LongAdder (used here): keeps several internal cells, each thread usually updates a
 *    different cell, and sum() adds them up when someone reads. Writes are very cheap; reads are
 *    a bit more expensive. Perfect for "written per packet, read once per scrape" counters.
 *    Trade-off: sum() is not an atomic snapshot across cells while writers are active, which is
 *    fine for monitoring counters.
 */
public class UpfMetrics {

    final LongAdder packetsIn = new LongAdder();
    final LongAdder packetsOut = new LongAdder();
    final LongAdder packetsDropped = new LongAdder();
    final LongAdder bytesIn = new LongAdder();
    final LongAdder bytesOut = new LongAdder();
    /** Sum over all packets of (send completed - received) in ns; mean latency = delta(this)/delta(packetsIn). */
    final LongAdder processingNanosTotal = new LongAdder();

    /**
     * Per-session counters. One instance lives inside each RuleTable entry, so the data plane
     * finds it together with the rule in a single map lookup (no second lookup per packet).
     * "Bytes" here are the inner user-data bytes (the GTP-U header is excluded).
     */
    public static final class SessionCounters {
        final LongAdder ulPackets = new LongAdder();
        final LongAdder ulBytes = new LongAdder();
        final LongAdder dlPackets = new LongAdder();
        final LongAdder dlBytes = new LongAdder();
    }

    // --- tiny helpers used by the data plane; each is one LongAdder.add, safe from any thread ---

    void received(int bytes) {
        packetsIn.increment();
        bytesIn.add(bytes);
    }

    void sent(int bytes) {
        packetsOut.increment();
        bytesOut.add(bytes);
    }

    void dropped() {
        packetsDropped.increment();
    }

    void processingTime(long nanos) {
        processingNanosTotal.add(nanos);
    }

    public long packetsIn() {
        return packetsIn.sum();
    }

    public long packetsOut() {
        return packetsOut.sum();
    }

    public long packetsDropped() {
        return packetsDropped.sum();
    }

    /**
     * Build the /metrics document. LinkedHashMap keeps the key order of the contract,
     * which makes the JSON easier to read; Jackson turns the Map into JSON.
     */
    public Map<String, Object> snapshot(RuleTable rules) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timestampMs", System.currentTimeMillis());
        m.put("packetsIn", packetsIn.sum());
        m.put("packetsOut", packetsOut.sum());
        m.put("packetsDropped", packetsDropped.sum());
        m.put("bytesIn", bytesIn.sum());
        m.put("bytesOut", bytesOut.sum());
        m.put("processingNanosTotal", processingNanosTotal.sum());
        m.put("activeRules", rules.size());
        Map<String, Object> sessions = new LinkedHashMap<>();
        for (RuleTable.Entry e : rules.entries()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("ueIp", e.rule().ueIp());
            s.put("ulPackets", e.counters().ulPackets.sum());
            s.put("ulBytes", e.counters().ulBytes.sum());
            s.put("dlPackets", e.counters().dlPackets.sum());
            s.put("dlBytes", e.counters().dlBytes.sum());
            sessions.put(Long.toString(e.rule().ulTeid()), s); // JSON object keys are strings: "4097"
        }
        m.put("sessions", sessions);
        return m;
    }
}
