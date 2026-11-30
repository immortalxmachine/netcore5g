package com.netcore5g.upf;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Injects artificial faults into the data plane so analytics/ can create labelled anomalies:
 *  - drop : drop a fraction (rate 0..1) of packets for durationMs
 *  - delay: add a fixed delay (ms) to every packet for durationMs
 *  - clear: back to normal
 * Faults expire on their own: every check compares "now" with the expiry time.
 *
 * THREAD SAFETY PATTERN: "volatile reference to an immutable object".
 * The whole fault configuration is one immutable record. Changing the fault = building a new
 * record and assigning it to the volatile field in ONE write. A worker thread reads the field
 * once per packet and then uses that local copy. Because the record never changes after
 * construction, a reader can never see a half-updated fault (e.g. new rate with old expiry),
 * and volatile guarantees the new reference is visible to all threads immediately.
 * No locks needed on the hot path.
 */
public class FaultInjector {

    /** Immutable fault state. type is "none", "drop" or "delay". */
    record Fault(String type, double rate, long delayMs, long expiresAtNanos) {
        boolean active(long now) {
            // compare by subtraction: System.nanoTime() values may overflow, differences don't lie
            return !"none".equals(type) && now - expiresAtNanos < 0;
        }
    }

    private static final Fault NONE = new Fault("none", 0, 0, 0);

    private volatile Fault current = NONE;

    public void drop(double rate, long durationMs) {
        if (!(rate >= 0 && rate <= 1)) throw new IllegalArgumentException("rate must be between 0 and 1");
        if (durationMs <= 0) throw new IllegalArgumentException("durationMs must be > 0");
        current = new Fault("drop", rate, 0, System.nanoTime() + durationMs * 1_000_000L);
    }

    public void delay(long ms, long durationMs) {
        if (ms < 0 || ms > 10_000) throw new IllegalArgumentException("ms must be between 0 and 10000");
        if (durationMs <= 0) throw new IllegalArgumentException("durationMs must be > 0");
        current = new Fault("delay", 0, ms, System.nanoTime() + durationMs * 1_000_000L);
    }

    public void clear() {
        current = NONE;
    }

    /** Should this packet be dropped? Called once per packet by a worker thread. */
    public boolean shouldDrop() {
        Fault f = current; // read the volatile field ONCE, then work on the local copy
        if (!"drop".equals(f.type()) || !f.active(System.nanoTime())) return false;
        // ThreadLocalRandom: each thread has its own generator, so no contention on a shared Random
        return ThreadLocalRandom.current().nextDouble() < f.rate();
    }

    /** Extra delay in ms to apply to this packet (0 when no delay fault is active). */
    public long delayMs() {
        Fault f = current;
        return "delay".equals(f.type()) && f.active(System.nanoTime()) ? f.delayMs() : 0;
    }

    /** Human-readable description, returned by POST /fault. */
    public String describe() {
        Fault f = current;
        if (!f.active(System.nanoTime())) return "none";
        long remainingMs = (f.expiresAtNanos() - System.nanoTime()) / 1_000_000L;
        return switch (f.type()) {
            case "drop" -> "drop rate=" + f.rate() + " remainingMs=" + remainingMs;
            case "delay" -> "delay ms=" + f.delayMs() + " remainingMs=" + remainingMs;
            default -> "none";
        };
    }
}
