package com.netcore5g.trafficgen;

import com.netcore5g.upf.GtpuHeader;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class PayloadTest {

    @Test
    void writeThenRead() {
        byte[] buf = new byte[8 + 200];
        int ip = Payload.ipv4ToInt("10.45.0.1");
        Payload.write(buf, 8, 200, ip, 123456789L, 987654321L);
        assertEquals(ip, Payload.ueIp(buf, 8));
        assertEquals(123456789L, Payload.seq(buf, 8));
        assertEquals(987654321L, Payload.sendNanos(buf, 8));
        // contract layout: first 4 bytes of the inner packet are the UE IP, big-endian
        assertEquals(10, buf[8]);
        assertEquals(45, buf[9]);
        assertEquals(0, buf[10]);
        assertEquals(1, buf[11]);
    }

    @Test
    void fullUplinkPacketDecodesWithUpfCode() {
        byte[] buf = new byte[8 + 64];
        new GtpuHeader(4097, 64).writeTo(ByteBuffer.wrap(buf));
        Payload.write(buf, 8, 64, Payload.ipv4ToInt("10.45.1.2"), 5, 6);
        GtpuHeader h = GtpuHeader.decode(buf, buf.length);
        assertEquals(4097, h.teid());
        assertEquals(64, h.payloadLength());
        assertEquals(5, Payload.seq(buf, 8));
    }

    @Test
    void ipConversion() {
        assertEquals("10.45.100.1", Payload.intToIpv4(Payload.ipv4ToInt("10.45.100.1")));
        assertEquals("255.255.255.255", Payload.intToIpv4(Payload.ipv4ToInt("255.255.255.255")));
        assertThrows(IllegalArgumentException.class, () -> Payload.ipv4ToInt("10.45.0"));
        assertThrows(IllegalArgumentException.class, () -> Payload.ipv4ToInt("10.45.0.256"));
    }

    @Test
    void tooSmallPayloadRejected() {
        assertThrows(IllegalArgumentException.class, () -> Payload.write(new byte[19], 0, 19, 1, 1, 1));
    }
}
