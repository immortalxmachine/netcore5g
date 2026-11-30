package com.netcore5g.upf;

import java.nio.ByteBuffer;

/**
 * The mandatory 8-byte GTPv1-U header (3GPP TS 29.281), without optional fields.
 * GTP-U is how a real gNB tunnels a UE's IP packets to the UPF over UDP port 2152.
 *
 * <pre>
 *  byte 0    : flags   = 0x30  (version=1 in the top 3 bits, PT=1 "this is GTP not GTP'", rest 0)
 *  byte 1    : msgType = 0xFF  (G-PDU = "this message carries a user packet")
 *  bytes 2-3 : length  = number of payload bytes AFTER this 8-byte header (uint16, big-endian)
 *  bytes 4-7 : TEID    = Tunnel Endpoint IDentifier (uint32, big-endian): which tunnel/session
 * </pre>
 *
 * WHY A RECORD: a decoded header is just two immutable values; the record gives us
 * constructor, accessors, equals/hashCode/toString for free.
 *
 * WHY long FOR THE TEID: Java has no unsigned int. A TEID like 0xFFFFFFFF would be -1 in
 * an int; storing it in a long (0..4294967295) keeps it positive and printable.
 *
 * WHY ByteBuffer: it reads/writes multi-byte numbers in big-endian ("network byte order")
 * by default, so we don't hand-write shifts like (b[2] & 0xFF) << 8 | (b[3] & 0xFF).
 */
public record GtpuHeader(long teid, int payloadLength) {

    public static final int HEADER_LENGTH = 8;
    public static final int FLAGS = 0x30;          // version 1, protocol type 1
    public static final int MSG_TYPE_GPDU = 0xFF;  // G-PDU
    public static final long MAX_TEID = 0xFFFF_FFFFL;
    public static final int MAX_PAYLOAD = 0xFFFF;  // the length field is only 16 bits

    /** Compact constructor: validation runs for every way a header is created. */
    public GtpuHeader {
        if (teid < 0 || teid > MAX_TEID) {
            throw new IllegalArgumentException("TEID out of uint32 range: " + teid);
        }
        if (payloadLength < 0 || payloadLength > MAX_PAYLOAD) {
            throw new IllegalArgumentException("payload length out of uint16 range: " + payloadLength);
        }
    }

    /** Write the 8 header bytes at the buffer's current position (advances it by 8). */
    public void writeTo(ByteBuffer buf) {
        buf.put((byte) FLAGS);
        buf.put((byte) MSG_TYPE_GPDU);
        buf.putShort((short) payloadLength); // cast keeps the low 16 bits; 65535 is stored as 0xFFFF
        buf.putInt((int) teid);              // cast keeps the low 32 bits; the bit pattern is what matters
    }

    /**
     * Build a complete GTP-U packet: header + payload[off .. off+len).
     * Used by the UPF on the downlink and by the traffic generator (gNB) on the uplink.
     */
    public static byte[] encapsulate(long teid, byte[] payload, int off, int len) {
        GtpuHeader h = new GtpuHeader(teid, len); // validates teid and length
        byte[] packet = new byte[HEADER_LENGTH + len];
        ByteBuffer buf = ByteBuffer.wrap(packet);
        h.writeTo(buf);
        buf.put(payload, off, len);
        return packet;
    }

    /**
     * Parse and validate the header of a received datagram.
     *
     * @param data   datagram bytes (may be a bigger reusable buffer)
     * @param length how many bytes of {@code data} were actually received
     * @throws IllegalArgumentException with a clear reason if the packet is not a valid G-PDU.
     *         The UPF catches this, counts the packet as dropped and moves on: a malformed
     *         packet from the network must never crash a worker thread.
     */
    public static GtpuHeader decode(byte[] data, int length) {
        if (data == null || length < HEADER_LENGTH || length > data.length) {
            throw new IllegalArgumentException("datagram too short for GTP-U header: " + length + " bytes");
        }
        ByteBuffer buf = ByteBuffer.wrap(data, 0, length);
        int flags = buf.get() & 0xFF;     // & 0xFF: Java bytes are signed, this makes 0xFF read as 255, not -1
        int version = flags >>> 5;        // top 3 bits
        if (version != 1) {
            throw new IllegalArgumentException("unsupported GTP version " + version);
        }
        if (flags != FLAGS) {
            // PT bit must be 1; E/S/PN flags (optional fields) are not supported in this simulator
            throw new IllegalArgumentException(String.format("unsupported GTP-U flags 0x%02X", flags));
        }
        int msgType = buf.get() & 0xFF;
        if (msgType != MSG_TYPE_GPDU) {
            throw new IllegalArgumentException(String.format("not a G-PDU, message type 0x%02X", msgType));
        }
        int payloadLength = buf.getShort() & 0xFFFF;  // unsigned 16-bit
        long teid = buf.getInt() & 0xFFFF_FFFFL;      // unsigned 32-bit
        if (payloadLength != length - HEADER_LENGTH) {
            // a truncated or padded datagram: the header lies about its size -> reject
            throw new IllegalArgumentException("GTP-U length field " + payloadLength
                    + " does not match actual payload " + (length - HEADER_LENGTH));
        }
        return new GtpuHeader(teid, payloadLength);
    }
}
