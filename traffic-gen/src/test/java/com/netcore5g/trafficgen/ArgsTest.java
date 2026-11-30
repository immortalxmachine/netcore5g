package com.netcore5g.trafficgen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ArgsTest {

    @Test
    void defaults() {
        Args a = Args.parse(new String[0]);
        assertEquals("direct", a.mode());
        assertEquals(10, a.ues());
        assertEquals(1000, a.ratePps());
        assertEquals(10, a.durationS());
        assertEquals(200, a.payloadBytes());
        assertEquals("http://localhost:8082", a.amfUrl());
        assertEquals("127.0.0.1", a.gnbHost());
        assertEquals(0, a.gnbPort());
        assertEquals(9000, a.dnPort());
        assertEquals(2152, a.upfN3Port());
        assertEquals(2153, a.upfN6Port());
        assertEquals(8805, a.upfControlPort());
        assertEquals("results/loadtest.json", a.out());
        assertNull(a.upfWorkersLabel());
    }

    @Test
    void parsesAllForms() {
        Args a = Args.parse(new String[]{"--mode", "amf", "--ues", "50", "--rate=5000", "--duration", "10",
                "--out", "x/y.json", "--gnb-port", "40000", "--dn-port", "9100", "--upf-workers-label", "4",
                "--amf-url", "http://amf:8082"});
        assertEquals("amf", a.mode());
        assertEquals(50, a.ues());
        assertEquals(5000, a.ratePps());
        assertEquals("x/y.json", a.out());
        assertEquals(40000, a.gnbPort());
        assertEquals(9100, a.dnPort());
        assertEquals(4, a.upfWorkersLabel());
        assertEquals("http://amf:8082", a.amfUrl());
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--mode", "x"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--ues", "0"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--rate", "abc"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--payload", "10"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--bogus", "1"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--ues"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"positional"}));
        assertThrows(IllegalArgumentException.class, () -> Args.parse(new String[]{"--gnb-port", "70000"}));
    }

    @Test
    void supiFormat() {
        assertEquals("imsi-001010000000001", AmfClient.supi(1));
        assertEquals("imsi-001010000000050", AmfClient.supi(50));
    }
}
