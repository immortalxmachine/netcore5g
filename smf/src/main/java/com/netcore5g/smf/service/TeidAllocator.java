package com.netcore5g.smf.service;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Hands out unique Tunnel Endpoint IDs (TEIDs). A TEID is a 32-bit number in the
 * GTP-U header that tells the UPF which session (tunnel) a packet belongs to.
 *
 * AtomicLong.getAndIncrement() is a lock-free compare-and-swap, so concurrent
 * requests always get different values. TEID 0 is reserved in GTP-U, so we start
 * at 0x1000. We wrap inside the 32-bit range and skip 0.
 *
 * Simplification: in real 5G the gNB picks the downlink TEID and the UPF/SMF picks
 * the uplink one. Here the SMF allocates both to keep the flow short.
 */
public class TeidAllocator {

    private final AtomicLong next = new AtomicLong(0x1000);

    public long next() {
        long v = next.getAndIncrement() & 0xFFFFFFFFL; // keep it a uint32
        return v == 0 ? next() : v;
    }
}
