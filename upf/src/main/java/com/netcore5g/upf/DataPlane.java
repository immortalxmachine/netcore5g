package com.netcore5g.upf;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The UPF user plane: two UDP sockets and a worker pool.
 *
 * <pre>
 *  gNB --GTP-U(ulTeid)+inner--> [N3 socket :2152] --strip header--> [N6 socket] --inner--> DN
 *  gNB <--GTP-U(dlTeid)+inner-- [N3 socket]  <--add header-- [N6 socket :2153] <--inner--  DN
 * </pre>
 * Uplink output leaves through the N6 socket and downlink output through the N3 socket, like a
 * real UPF whose N6 interface faces the internet and N3 interface faces the radio network.
 *
 * THREADING MODEL:
 *  - ONE receiver thread per socket. It only does receive() -> copy bytes -> submit to the pool.
 *    Keeping it tiny means it gets back to receive() fast, so the kernel's socket buffer
 *    doesn't overflow.
 *  - A FIXED pool of UPF_WORKERS threads does the real work: decode, lookup, (fault), send.
 *  - WHY COPY the datagram: the receiver reuses ONE buffer for every receive(). If we handed
 *    that buffer to a worker, the next receive() would overwrite it while the worker still reads.
 *
 * POOL SIZING: per-packet work here is mostly CPU (parse 8 bytes, a hash lookup, a memcpy) plus
 * a non-blocking UDP send, so the classic rule is threads ~= number of cores (more threads than
 * cores just adds context switches). For IO-bound work that BLOCKS (e.g. waiting on a database)
 * you would use more threads, roughly cores * (1 + waitTime/computeTime). The delay fault makes
 * the workers sleep, i.e. temporarily IO-bound-like, which is exactly how an overloaded UPF behaves.
 *
 * BACKPRESSURE: the pool's queue is a BOUNDED ArrayBlockingQueue. If packets arrive faster than
 * workers can process them, an unbounded queue (the default of Executors.newFixedThreadPool!)
 * would grow until the JVM runs out of memory, and latency would grow without limit as packets
 * sit in the queue. Instead, when the queue is full we DROP the packet and count it. That is what
 * real routers do (tail drop): for UDP traffic a late packet is often worthless anyway, and
 * dropping keeps latency bounded. The alternative CallerRunsPolicy would make the receiver thread
 * do the work itself, which stops it from receiving, so the kernel would drop instead, invisibly.
 */
public class DataPlane implements AutoCloseable {

    /** UDP datagrams can't exceed 65,507 payload bytes over IPv4; 64 KiB buffer covers all of them. */
    private static final int MAX_DATAGRAM = 65_535;
    /** 4 MiB kernel buffers absorb bursts (the OS may cap this, e.g. Linux net.core.rmem_max). */
    private static final int SOCKET_BUFFER_BYTES = 4 * 1024 * 1024;

    private final RuleTable rules;
    private final UpfMetrics metrics;
    private final FaultInjector faults;
    private final DatagramSocket n3;
    private final DatagramSocket n6;
    private final ThreadPoolExecutor workers;
    private final Thread n3Receiver;
    private final Thread n6Receiver;
    private volatile boolean running = true;

    public DataPlane(int n3Port, int n6Port, int workerCount, int queueCapacity,
                     RuleTable rules, UpfMetrics metrics, FaultInjector faults) throws SocketException {
        this.rules = rules;
        this.metrics = metrics;
        this.faults = faults;
        this.n3 = openSocket(n3Port);
        this.n6 = openSocket(n6Port);

        AtomicInteger threadNo = new AtomicInteger();
        this.workers = new ThreadPoolExecutor(
                workerCount, workerCount,                     // fixed size: core == max
                0L, TimeUnit.MILLISECONDS,                    // keep-alive irrelevant for a fixed pool
                new ArrayBlockingQueue<>(queueCapacity),      // bounded queue = backpressure
                r -> {
                    Thread t = new Thread(r, "upf-worker-" + threadNo.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                },
                // Rejection policy when the queue is full: drop the packet and count it.
                (task, executor) -> metrics.dropped());
        // Pre-start the threads so the first packets don't pay thread-creation cost.
        workers.prestartAllCoreThreads();

        this.n3Receiver = new Thread(() -> receiveLoop(n3, true), "upf-n3-receiver");
        this.n6Receiver = new Thread(() -> receiveLoop(n6, false), "upf-n6-receiver");
    }

    private static DatagramSocket openSocket(int port) throws SocketException {
        DatagramSocket s = new DatagramSocket(null);  // unbound, so options can be set before bind
        s.setReuseAddress(false);
        s.setReceiveBufferSize(SOCKET_BUFFER_BYTES);
        s.setSendBufferSize(SOCKET_BUFFER_BYTES);
        s.bind(new InetSocketAddress(port));          // 0.0.0.0:port; port 0 = OS picks a free port
        return s;
    }

    public void start() {
        n3Receiver.start();
        n6Receiver.start();
    }

    public int n3Port() {
        return n3.getLocalPort();
    }

    public int n6Port() {
        return n6.getLocalPort();
    }

    /** Receiver thread body: receive, copy, hand off. Ends when the socket is closed. */
    private void receiveLoop(DatagramSocket socket, boolean uplink) {
        byte[] buf = new byte[MAX_DATAGRAM];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                packet.setLength(buf.length);  // reset: receive() shrinks length to the last datagram's size
                socket.receive(packet);        // blocks until a datagram arrives
                long receivedAt = System.nanoTime();
                int len = packet.getLength();
                metrics.received(len);
                byte[] copy = Arrays.copyOf(buf, len);
                // If the queue is full, the rejection handler counts a drop; execute() does not throw.
                workers.execute(() -> process(copy, len, uplink, receivedAt));
            } catch (SocketException e) {
                if (socket.isClosed()) return;  // socket closed by close(): normal shutdown
                // Otherwise transient, e.g. Windows reports an ICMP "port unreachable" from an earlier
                // send as an error on the next receive. One bad peer must not stop the data plane.
                Log.warn("socket error: " + e.getMessage());
            } catch (IOException e) {
                Log.warn("receive failed: " + e.getMessage());
            } catch (RejectedExecutionException e) {
                return;                         // pool shut down
            }
        }
    }

    /** Worker body: everything per packet. Never throws: a bad packet only bumps a counter. */
    private void process(byte[] data, int len, boolean uplink, long receivedAt) {
        try {
            if (faults.shouldDrop()) {
                metrics.dropped();
                return;
            }
            long delay = faults.delayMs();
            if (delay > 0) {
                Thread.sleep(delay);  // simulated congestion: blocks this worker like a slow UPF would
            }
            boolean forwarded = uplink ? uplink(data, len) : downlink(data, len);
            if (!forwarded) metrics.dropped();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // pool shutting down; restore the flag and stop
            metrics.dropped();
        } catch (IllegalArgumentException e) {
            metrics.dropped();                  // malformed GTP-U header
        } catch (IOException e) {
            metrics.dropped();                  // send failed (e.g. socket closed during shutdown)
        } finally {
            // receive -> send completion (or drop), including any injected delay
            metrics.processingTime(System.nanoTime() - receivedAt);
        }
    }

    /** gNB -> DN: decode GTP-U, find the rule by ulTeid, strip the 8-byte header, send inner packet. */
    private boolean uplink(byte[] data, int len) throws IOException {
        GtpuHeader h = GtpuHeader.decode(data, len);      // throws IllegalArgumentException if malformed
        RuleTable.Entry rule = rules.byUlTeid(h.teid());
        if (rule == null) return false;                   // unknown tunnel
        int innerLen = h.payloadLength();
        // offset 8 = skip the header without copying again
        n6.send(new DatagramPacket(data, GtpuHeader.HEADER_LENGTH, innerLen, rule.dnAddress()));
        metrics.sent(innerLen);
        rule.counters().ulPackets.increment();
        rule.counters().ulBytes.add(innerLen);
        return true;
    }

    /** DN -> gNB: first 4 bytes are the UE IP; find the rule, prepend GTP-U(dlTeid), send. */
    private boolean downlink(byte[] data, int len) throws IOException {
        if (len < 4) return false;                        // can't even read an IPv4 address
        int ueIp = ByteBuffer.wrap(data, 0, 4).getInt();
        RuleTable.Entry rule = rules.byUeIp(ueIp);
        if (rule == null) return false;                   // unknown UE
        if (len > GtpuHeader.MAX_PAYLOAD) return false;   // would not fit the 16-bit length field
        byte[] out = GtpuHeader.encapsulate(rule.rule().dlTeid(), data, 0, len);
        // DatagramSocket.send is thread-safe: several workers may send on n3 at the same time
        n3.send(new DatagramPacket(out, out.length, rule.gnbAddress()));
        metrics.sent(out.length);
        rule.counters().dlPackets.increment();
        rule.counters().dlBytes.add(len);
        return true;
    }

    @Override
    public void close() {
        running = false;
        n3.close();   // unblocks receive() in the receiver threads with a SocketException
        n6.close();
        workers.shutdownNow();
        try {
            n3Receiver.join(1000);
            n6Receiver.join(1000);
            workers.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
