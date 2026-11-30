package com.netcore5g.upf;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class GtpuHeaderTest {

    @Test
    void encapsulateThenDecodeRoundTrips() {
        byte[] inner = {1, 2, 3, 4, 5};
        byte[] packet = GtpuHeader.encapsulate(4097, inner, 0, inner.length);

        assertEquals(8 + 5, packet.length);
        assertEquals((byte) 0x30, packet[0]);
        assertEquals((byte) 0xFF, packet[1]);
        GtpuHeader h = GtpuHeader.decode(packet, packet.length);
        assertEquals(4097, h.teid());
        assertEquals(5, h.payloadLength());
        assertArrayEquals(inner, Arrays.copyOfRange(packet, 8, packet.length));
    }

    @Test
    void largestTeidStaysPositive() {
        byte[] packet = GtpuHeader.encapsulate(0xFFFF_FFFFL, new byte[0], 0, 0);
        assertEquals(0xFFFF_FFFFL, GtpuHeader.decode(packet, packet.length).teid());
    }

    @Test
    void decodeUsesOnlyReceivedLengthOfBiggerBuffer() {
        byte[] packet = GtpuHeader.encapsulate(7, new byte[]{9, 9}, 0, 2);
        byte[] big = Arrays.copyOf(packet, 1000);   // like a reused 64 KiB receive buffer
        assertEquals(7, GtpuHeader.decode(big, packet.length).teid());
    }

    @Test
    void rejectsTooShort() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GtpuHeader.decode(new byte[7], 7));
        assertTrue(e.getMessage().contains("too short"));
        assertThrows(IllegalArgumentException.class, () -> GtpuHeader.decode(null, 0));
    }

    @Test
    void rejectsWrongVersion() {
        byte[] p = GtpuHeader.encapsulate(1, new byte[0], 0, 0);
        p[0] = 0x50; // version 2
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GtpuHeader.decode(p, p.length));
        assertTrue(e.getMessage().contains("version"));
    }

    @Test
    void rejectsOptionalFieldFlags() {
        byte[] p = GtpuHeader.encapsulate(1, new byte[0], 0, 0);
        p[0] = 0x32; // S flag set
        assertThrows(IllegalArgumentException.class, () -> GtpuHeader.decode(p, p.length));
    }

    @Test
    void rejectsWrongMessageType() {
        byte[] p = GtpuHeader.encapsulate(1, new byte[0], 0, 0);
        p[1] = 0x01; // echo request
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GtpuHeader.decode(p, p.length));
        assertTrue(e.getMessage().contains("G-PDU"));
    }

    @Test
    void rejectsLengthMismatch() {
        byte[] p = GtpuHeader.encapsulate(1, new byte[10], 0, 10);
        ByteBuffer.wrap(p).putShort(2, (short) 11); // header claims 11 bytes, only 10 present
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GtpuHeader.decode(p, p.length));
        assertTrue(e.getMessage().contains("length"));
    }

    @Test
    void rejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException.class, () -> new GtpuHeader(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new GtpuHeader(0x1_0000_0000L, 0));
        assertThrows(IllegalArgumentException.class, () -> new GtpuHeader(1, 65536));
    }
}
