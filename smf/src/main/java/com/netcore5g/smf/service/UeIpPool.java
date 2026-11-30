package com.netcore5g.smf.service;

/**
 * Allocates UE IPv4 addresses from a CIDR block, e.g. 10.45.0.0/16 (65,534 usable).
 *
 * DATA STRUCTURE: a java.util.BitSet with one bit per host address
 * (bit i = 1 means "base + i is in use") plus a "next" cursor.
 *  - Memory: 1 bit per address -> a /16 needs only 8 KB.
 *  - allocate(): nextClearBit(cursor) jumps over used addresses a 64-bit word at a time,
 *    so it's fast, and it wraps around once to reuse freed addresses.
 *  - release(): clear one bit, O(1).
 * Alternatives: a Queue<Integer> of free addresses is O(1) too but costs ~16+ bytes per
 * address (65k Integer objects); a HashSet of used addresses needs a scan to find a free one.
 *
 * THREAD SAFETY: allocate/release are synchronized. Two concurrent PDU session requests
 * must never get the same IP: without the lock both threads could read the same clear
 * bit before either sets it (a classic check-then-act race). The critical section is
 * tiny, so a single lock is not a bottleneck here.
 */
public class UeIpPool {

    private final int base;      // network address as an int, e.g. 10.45.0.0
    private final int size;      // number of addresses in the block (2^(32-prefix))
    private final java.util.BitSet used;
    private int cursor = 1;      // next offset to try; offset 0 is the network address

    public UeIpPool(String cidr) {
        String[] parts = cidr.split("/");
        int prefix = Integer.parseInt(parts[1]);
        if (prefix < 8 || prefix > 30) {
            throw new IllegalArgumentException("prefix must be between /8 and /30: " + cidr);
        }
        int mask = -1 << (32 - prefix);            // e.g. /16 -> 0xFFFF0000
        this.base = toInt(parts[0]) & mask;        // normalise 10.45.3.7/16 -> 10.45.0.0
        this.size = 1 << (32 - prefix);
        this.used = new java.util.BitSet(size);
        used.set(0);                               // network address: never assigned
        used.set(size - 1);                        // broadcast address: never assigned
    }

    /** @return a free address such as "10.45.0.1"; throws PoolExhaustedException if none left */
    public synchronized String allocate() {
        int offset = used.nextClearBit(cursor);
        if (offset >= size - 1) {                  // ran off the end: wrap around once
            offset = used.nextClearBit(1);
            if (offset >= size - 1) {
                throw new PoolExhaustedException("UE IP pool exhausted");
            }
        }
        used.set(offset);
        cursor = offset + 1;                       // round-robin: don't immediately reuse a just-freed IP
        return toDotted(base + offset);
    }

    /** Return an address to the pool. Unknown/out-of-range addresses are ignored. */
    public synchronized void release(String ip) {
        int offset = toInt(ip) - base;
        if (offset > 0 && offset < size - 1) {
            used.clear(offset);
        }
    }

    public synchronized int inUse() {
        return used.cardinality() - 2;             // minus network + broadcast
    }

    public int capacity() {
        return size - 2;
    }

    // --- dotted quad <-> int helpers (IPv4 is just a 32-bit number) ---

    static int toInt(String dotted) {
        String[] o = dotted.trim().split("\\.");
        if (o.length != 4) throw new IllegalArgumentException("not an IPv4 address: " + dotted);
        int v = 0;
        for (String part : o) {
            int b = Integer.parseInt(part);
            if (b < 0 || b > 255) throw new IllegalArgumentException("bad octet in " + dotted);
            v = (v << 8) | b;
        }
        return v;
    }

    static String toDotted(int v) {
        // >>> is an unsigned shift so addresses >= 128.0.0.0 (negative ints) still work
        return ((v >>> 24) & 0xFF) + "." + ((v >>> 16) & 0xFF) + "." + ((v >>> 8) & 0xFF) + "." + (v & 0xFF);
    }
}
