package com.netcore5g.upf;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end forwarding over REAL localhost UDP sockets:
 * test "gNB" socket -> UPF N3 -> test "DN" socket, and back DN -> UPF N6 -> gNB.
 */
class DataPlaneTest {

    private RuleTable rules;
    private UpfMetrics metrics;
    private FaultInjector faults;
    private DataPlane dp;
    private DatagramSocket gnb;
    private DatagramSocket dn;
    private InetAddress localhost;

    @BeforeEach
    void setUp() throws IOException {
        rules = new RuleTable();
        metrics = new UpfMetrics();
        faults = new FaultInjector();
        dp = new DataPlane(0, 0, 2, 1024, rules, metrics, faults);
        dp.start();
        localhost = InetAddress.getLoopbackAddress();
        gnb = new DatagramSocket(0, localhost);
        dn = new DatagramSocket(0, localhost);
        gnb.setSoTimeout(2000);
        dn.setSoTimeout(2000);
        rules.add(new ForwardingRule("s1", 4097, 8193, "10.45.0.1",
                "127.0.0.1", gnb.getLocalPort(), "127.0.0.1", dn.getLocalPort()));
    }

    @AfterEach
    void tearDown() {
        gnb.close();
        dn.close();
        dp.close();
    }

    private static byte[] inner(String ueIp, long seq) {
        ByteBuffer b = ByteBuffer.allocate(40);
        b.putInt(RuleTable.ipv4ToInt(ueIp)).putLong(seq).putLong(System.nanoTime());
        return b.array();
    }

    private static byte[] receive(DatagramSocket s) throws IOException {
        DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
        s.receive(p);
        return Arrays.copyOf(p.getData(), p.getLength());
    }

    @Test
    void uplinkThenDownlink() throws IOException {
        byte[] inner = inner("10.45.0.1", 42);

        // uplink: gNB sends GTP-U(ulTeid)+inner to N3; DN must get exactly the inner packet
        byte[] gtp = GtpuHeader.encapsulate(4097, inner, 0, inner.length);
        gnb.send(new DatagramPacket(gtp, gtp.length, localhost, dp.n3Port()));
        byte[] atDn = receive(dn);
        assertArrayEquals(inner, atDn);

        // downlink: DN echoes inner to N6; gNB must get GTP-U(dlTeid)+inner
        dn.send(new DatagramPacket(atDn, atDn.length, localhost, dp.n6Port()));
        byte[] atGnb = receive(gnb);
        GtpuHeader h = GtpuHeader.decode(atGnb, atGnb.length);
        assertEquals(8193, h.teid());
        assertArrayEquals(inner, Arrays.copyOfRange(atGnb, 8, atGnb.length));

        assertEquals(2, metrics.packetsIn());
        assertEquals(2, metrics.packetsOut());
        assertEquals(0, metrics.packetsDropped());
        RuleTable.Entry e = rules.byUlTeid(4097);
        assertEquals(1, e.counters().ulPackets.sum());
        assertEquals(1, e.counters().dlPackets.sum());
        assertEquals(inner.length, e.counters().ulBytes.sum());
        assertTrue(metrics.processingNanosTotal.sum() > 0);
    }

    @Test
    void unknownTeidUnknownUeAndGarbageAreDroppedAndCounted() throws Exception {
        byte[] inner = inner("10.45.0.1", 1);
        byte[] unknownTeid = GtpuHeader.encapsulate(9999, inner, 0, inner.length);
        gnb.send(new DatagramPacket(unknownTeid, unknownTeid.length, localhost, dp.n3Port()));
        byte[] garbage = {1, 2, 3};
        gnb.send(new DatagramPacket(garbage, garbage.length, localhost, dp.n3Port()));
        byte[] unknownUe = inner("10.45.9.9", 2);
        dn.send(new DatagramPacket(unknownUe, unknownUe.length, localhost, dp.n6Port()));

        waitFor(() -> metrics.packetsDropped() == 3);
        assertEquals(3, metrics.packetsIn());
        assertEquals(0, metrics.packetsOut());
        dn.setSoTimeout(200);
        assertThrows(SocketTimeoutException.class, () -> receive(dn)); // nothing was forwarded
    }

    @Test
    void dropFaultDropsEverything() throws Exception {
        faults.drop(1.0, 60_000);
        byte[] inner = inner("10.45.0.1", 1);
        byte[] gtp = GtpuHeader.encapsulate(4097, inner, 0, inner.length);
        for (int i = 0; i < 50; i++) {
            gnb.send(new DatagramPacket(gtp, gtp.length, localhost, dp.n3Port()));
        }
        waitFor(() -> metrics.packetsIn() == 50 && metrics.packetsDropped() == 50);
        assertEquals(0, metrics.packetsOut());

        faults.clear();  // and back to normal
        gnb.send(new DatagramPacket(gtp, gtp.length, localhost, dp.n3Port()));
        assertArrayEquals(inner, receive(dn));
    }

    @Test
    void delayFaultAddsLatency() throws Exception {
        faults.delay(100, 60_000);
        byte[] inner = inner("10.45.0.1", 1);
        byte[] gtp = GtpuHeader.encapsulate(4097, inner, 0, inner.length);
        long t0 = System.nanoTime();
        gnb.send(new DatagramPacket(gtp, gtp.length, localhost, dp.n3Port()));
        receive(dn);
        assertTrue(System.nanoTime() - t0 >= 90_000_000L, "packet should be delayed ~100 ms");
        assertTrue(metrics.processingNanosTotal.sum() >= 90_000_000L);
    }

    /** Poll a condition for up to 3 s (UDP + worker threads are asynchronous). */
    private static void waitFor(java.util.function.BooleanSupplier cond) throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("condition not met within 3 s");
            Thread.sleep(10);
        }
    }
}
