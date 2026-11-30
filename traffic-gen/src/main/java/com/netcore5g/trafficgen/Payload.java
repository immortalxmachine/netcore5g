package com.netcore5g.trafficgen;

import java.nio.ByteBuffer;

/**
 * The inner packet (stands in for the UE's IP packet), per docs/CONTRACTS.md:
 * <pre>
 *   bytes 0-3   UE IPv4 address   (the UPF's downlink lookup key)
 *   bytes 4-11  sequence number   (long)
 *   bytes 12-19 send time         (System.nanoTime() at the gNB, long)
 *   bytes 20..  padding           (zeros up to --payload bytes)
 * </pre>
 * The SAME process stamps the time and later reads it back, so System.nanoTime() is valid here:
 * it's a monotonic clock (never jumps when NTP adjusts the wall clock) but its origin is
 * arbitrary per JVM, so it is only meaningful for differences measured inside one process.
 * That's why the traffic generator plays both gNB and DN: one clock measures the round trip.
 */
public final class Payload {

    public static final int MIN_SIZE = 20;

    private Payload() {
    }

    /** Write a payload of {@code size} bytes into {@code dst} starting at {@code off}. */
    public static void write(byte[] dst, int off, int size, int ueIp, long seq, long sendNanos) {
        if (size < MIN_SIZE) throw new IllegalArgumentException("payload must be >= " + MIN_SIZE + " bytes");
        ByteBuffer b = ByteBuffer.wrap(dst, off, size);
        b.putInt(ueIp).putLong(seq).putLong(sendNanos);
        // padding: the buffer is reused for every packet and padding is never touched, so it stays zero
    }

    public static int ueIp(byte[] src, int off) {
        return ByteBuffer.wrap(src).getInt(off);
    }

    public static long seq(byte[] src, int off) {
        return ByteBuffer.wrap(src).getLong(off + 4);
    }

    public static long sendNanos(byte[] src, int off) {
        return ByteBuffer.wrap(src).getLong(off + 12);
    }

    /** "10.45.0.1" -> int (IPv4 literal only). */
    public static int ipv4ToInt(String ip) {
        String[] p = ip.split("\\.");
        if (p.length != 4) throw new IllegalArgumentException("not an IPv4 address: " + ip);
        int v = 0;
        for (String part : p) {
            int octet = Integer.parseInt(part);
            if (octet < 0 || octet > 255) throw new IllegalArgumentException("not an IPv4 address: " + ip);
            v = (v << 8) | octet;
        }
        return v;
    }

    public static String intToIpv4(int v) {
        return ((v >>> 24) & 0xFF) + "." + ((v >>> 16) & 0xFF) + "." + ((v >>> 8) & 0xFF) + "." + (v & 0xFF);
    }
}
