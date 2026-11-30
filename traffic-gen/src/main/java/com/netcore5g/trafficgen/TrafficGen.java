package com.netcore5g.trafficgen;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/**
 * NetCore5G traffic generator: plays the gNB AND the Data Network so one process can measure
 * throughput, loss and round-trip latency through the UPF (all traffic is simulated).
 *
 * <pre>
 *  [gNB socket] --GTP-U(ulTeid)--> UPF:2152 --inner--> [DN socket :9000]
 *  [gNB socket] <--GTP-U(dlTeid)-- UPF:2153 <--echo--  [DN socket]
 * </pre>
 *
 * Flow: open sockets -> set up sessions (direct: install rules ourselves; amf: register UEs via
 * AMF) -> paced sending for --duration s -> drain -> compute results -> write JSON -> clean up.
 */
public class TrafficGen {

    /** Cap on stored RTT samples (8 bytes each -> 80 MB max). Beyond it packets are counted, not stored. */
    static final int MAX_SAMPLES = 10_000_000;

    public static void main(String[] argv) throws Exception {
        Args args;
        try {
            args = Args.parse(argv);
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            System.err.println(Args.USAGE);
            System.exit(2);
            return;
        }
        LoadTestResult r;
        try {
            r = new TrafficGen().run(args);
        } catch (IOException e) {
            // e.g. UPF/AMF not reachable, port already in use: one clear line instead of a stack trace
            System.err.println("load test failed: " + e);
            System.exit(1);
            return;
        }
        System.out.print(r.table());
        System.out.println("results written to " + Path.of(args.out()).toAbsolutePath());
    }

    public LoadTestResult run(Args a) throws Exception {
        long expected = (long) a.ratePps() * a.durationS();
        int maxSamples = (int) Math.min(expected + 1024, MAX_SAMPLES);
        InetSocketAddress upfN6 = new InetSocketAddress(a.upfHost(), a.upfN6Port());

        List<UeSession> sessions = new ArrayList<>();
        UpfControlClient control = null;
        AmfClient amf = null;
        try (GnbEndpoint gnb = new GnbEndpoint(a.gnbPort(), a.payloadBytes(), maxSamples);
             DnEcho dn = new DnEcho(a.dnPort(), upfN6)) {
            gnb.start();
            dn.start();
            log("gNB socket on 0.0.0.0:" + gnb.localPort() + ", DN echo on 0.0.0.0:" + dn.localPort()
                    + " -> UPF N6 " + upfN6);

            // ---- 1. session setup ----
            if (a.mode().equals("direct")) {
                control = new UpfControlClient(a.upfHost(), a.upfControlPort());
                for (int i = 0; i < a.ues(); i++) {
                    UeSession s = directSession(i, a);
                    control.install(s, a.gnbHost(), gnb.localPort(), a.dnHost(), dn.localPort());
                    sessions.add(s);
                }
                log("installed " + sessions.size() + " rules directly on UPF " + a.upfHost() + ":" + a.upfControlPort());
            } else {
                amf = new AmfClient(a.amfUrl());
                for (int i = 1; i <= a.ues(); i++) {
                    sessions.add(amf.register(AmfClient.supi(i), a.gnbHost(), gnb.localPort()));
                }
                log("registered " + sessions.size() + " UEs via AMF " + a.amfUrl());
            }

            // Resolve each UE's UPF address ONCE (not per packet).
            InetSocketAddress[] n3 = new InetSocketAddress[sessions.size()];
            for (int i = 0; i < n3.length; i++) {
                n3[i] = new InetSocketAddress(sessions.get(i).upfHost(), sessions.get(i).upfN3Port());
                if (n3[i].isUnresolved()) throw new IOException("cannot resolve UPF host " + sessions.get(i).upfHost());
            }

            // ---- 2. paced sending ----
            log(String.format("sending %d pps for %d s across %d UEs (%d B payload)...",
                    a.ratePps(), a.durationS(), a.ues(), a.payloadBytes()));
            long sent = sendPaced(gnb, sessions, n3, a.ratePps(), a.durationS());

            // ---- 3. drain: packets still in flight (queues, sockets) get time to come back ----
            Thread.sleep(a.drainMs());
            gnb.stop();
            dn.stop();
            if (gnb.malformed() > 0) log("ignored " + gnb.malformed() + " malformed downlink packets");

            // ---- 4. results ----
            LoadTestResult r = LoadTestResult.compute(a, sent, gnb.received(), gnb.receivedBytes(),
                    gnb.rttNanos(), gnb.samples());
            r.writeTo(Path.of(a.out()));
            return r;
        } finally {
            // ---- 5. cleanup: leave the UPF/AMF as we found them ----
            if (control != null) {
                int deleted = 0;
                for (UeSession s : sessions) {
                    try {
                        if (control.delete(s.ulTeid())) deleted++;
                    } catch (IOException e) {
                        log("rule delete failed: " + e.getMessage());
                        break;
                    }
                }
                log("deleted " + deleted + " rules");
                control.close();
            }
            if (amf != null) {
                for (UeSession s : sessions) amf.deregister(s.id());
                log("deregistered " + sessions.size() + " UEs");
            }
        }
    }

    /** Direct mode identities: TEIDs in a high range and UE IPs 10.45.100.1+ to stay clear of SMF allocations. */
    static UeSession directSession(int i, Args a) {
        long ulTeid = 0x100000L + i;
        long dlTeid = 0x200000L + i;
        int ueIp = Payload.ipv4ToInt("10.45." + (100 + i / 250) + "." + (1 + i % 250));
        return new UeSession("ue-" + (i + 1), "direct-" + (i + 1), ulTeid, dlTeid, ueIp, a.upfHost(), a.upfN3Port());
    }

    /**
     * PACING without busy-spinning.
     * Packet k is due at start + k * interval. Each loop iteration:
     *   1. sends EVERY packet whose due time has passed (a "batch"),
     *   2. then parks the thread until the next packet is due.
     * LockSupport.parkNanos gives the CPU back to the OS instead of spinning in a while-loop on
     * nanoTime (which would burn a whole core). The OS timer is coarse (~1 ms on Linux, up to
     * ~15.6 ms on Windows), so a thread often wakes up late; because step 1 sends everything that
     * became due meanwhile, the AVERAGE rate stays exact, packets just leave in small bursts.
     * Computing due times from the START (not "last send + interval") means timing errors never
     * accumulate: a late wake-up is caught up instead of making the whole test slower.
     *
     * @return number of packets successfully handed to the OS
     */
    static long sendPaced(GnbEndpoint gnb, List<UeSession> ues, InetSocketAddress[] n3, int rate, int durationS)
            throws IOException {
        final long total = (long) rate * durationS;
        final double intervalNs = 1e9 / rate;
        final long start = System.nanoTime();
        long k = 0;      // next packet index = sequence number
        long sent = 0;
        while (k < total) {
            long elapsed = System.nanoTime() - start;
            long due = Math.min(total, (long) (elapsed / intervalNs) + 1);  // packets due by now
            while (k < due) {
                int ue = (int) (k % ues.size());   // round-robin across UEs
                try {
                    gnb.send(ues.get(ue), n3[ue], k);
                    sent++;
                } catch (IOException e) {
                    // e.g. ICMP port unreachable surfaced on Windows; count it as not sent and keep going
                }
                k++;
            }
            if (k < total) {
                long wait = start + (long) (k * intervalNs) - System.nanoTime();
                if (wait > 0) LockSupport.parkNanos(wait);
            }
        }
        return sent;
    }

    private static void log(String msg) {
        System.out.println("[traffic-gen] " + msg);
    }
}
