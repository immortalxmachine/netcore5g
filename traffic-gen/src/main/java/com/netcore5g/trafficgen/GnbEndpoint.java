package com.netcore5g.trafficgen;

import com.netcore5g.upf.GtpuHeader;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;

/**
 * The simulated gNB: ONE UDP socket used for both directions.
 *  - send():  called by the sender (main) thread, wraps an inner packet in GTP-U(ulTeid) -> UPF N3.
 *  - receiver thread: gets GTP-U(dlTeid) packets back from the UPF and computes RTT per packet.
 *
 * WHY A SEPARATE RECEIVER THREAD: receive() blocks. If the sender also had to receive, it would
 * either block (and miss its send schedule) or poll. With two threads, sending and receiving
 * happen truly in parallel, as on a real gNB. A DatagramSocket may be used for send() on one
 * thread and receive() on another at the same time.
 *
 * NO LOCKS FOR THE STATS: only the receiver thread writes received/receivedBytes/rtt[]. The main
 * thread reads them only AFTER stop(), which calls Thread.join(): join() creates a happens-before
 * edge, so everything the receiver wrote is guaranteed visible to the main thread afterwards.
 */
public class GnbEndpoint implements AutoCloseable {

    private static final int SOCKET_BUFFER_BYTES = 4 * 1024 * 1024;

    private final DatagramSocket socket;
    private final Thread receiver;
    private volatile boolean running = true;

    // --- sender-thread state (only the main thread touches these) ---
    private final byte[] sendBuf;
    private final ByteBuffer sendView;
    private final DatagramPacket sendPacket;
    private final int payloadBytes;

    // --- receiver-thread state (read by main thread only after join) ---
    private final long[] rttNanos;      // preallocated sample array, no boxing, no resizing
    private int samples;
    private long received;
    private long receivedBytes;
    private long malformed;

    public GnbEndpoint(int localPort, int payloadBytes, int maxSamples) throws SocketException {
        socket = new DatagramSocket(null);
        socket.setReceiveBufferSize(SOCKET_BUFFER_BYTES);
        socket.setSendBufferSize(SOCKET_BUFFER_BYTES);
        socket.bind(new InetSocketAddress(localPort));   // 0.0.0.0:port (0 = ephemeral), reachable from other hosts/pods
        this.payloadBytes = payloadBytes;
        sendBuf = new byte[GtpuHeader.HEADER_LENGTH + payloadBytes];
        sendView = ByteBuffer.wrap(sendBuf);
        sendPacket = new DatagramPacket(sendBuf, sendBuf.length);
        rttNanos = new long[maxSamples];
        receiver = new Thread(this::receiveLoop, "gnb-receiver");
    }

    public void start() {
        receiver.start();
    }

    public int localPort() {
        return socket.getLocalPort();
    }

    /**
     * Send one uplink packet. Reuses one buffer: DatagramSocket.send() copies the bytes into the
     * kernel before returning, so the buffer can be overwritten for the next packet right away.
     */
    public void send(UeSession ue, InetSocketAddress upfN3, long seq) throws IOException {
        sendView.clear();
        new GtpuHeader(ue.ulTeid(), payloadBytes).writeTo(sendView);
        Payload.write(sendBuf, GtpuHeader.HEADER_LENGTH, payloadBytes, ue.ueIp(), seq, System.nanoTime());
        sendPacket.setSocketAddress(upfN3);
        socket.send(sendPacket);
    }

    private void receiveLoop() {
        byte[] buf = new byte[65_535];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                p.setLength(buf.length);
                socket.receive(p);
                long now = System.nanoTime();          // take the time first, before any parsing
                GtpuHeader h;
                try {
                    h = GtpuHeader.decode(buf, p.getLength());
                } catch (IllegalArgumentException e) {
                    malformed++;
                    continue;
                }
                if (h.payloadLength() < Payload.MIN_SIZE) {
                    malformed++;
                    continue;
                }
                long rtt = now - Payload.sendNanos(buf, GtpuHeader.HEADER_LENGTH);
                received++;
                receivedBytes += h.payloadLength();
                if (samples < rttNanos.length) rttNanos[samples++] = rtt;  // beyond capacity: count, don't store
            } catch (SocketException e) {
                if (socket.isClosed()) return;         // socket closed by stop(): normal exit
                // otherwise a transient error (e.g. ICMP "port unreachable" reported on Windows): keep going
            } catch (IOException e) {
                if (running) System.err.println("gNB receive failed: " + e.getMessage());
            }
        }
    }

    /** Stop receiving and wait for the receiver thread (after this the stats are safe to read). */
    public void stop() throws InterruptedException {
        running = false;
        socket.close();
        receiver.join();
    }

    public long received() {
        return received;
    }

    public long receivedBytes() {
        return receivedBytes;
    }

    public long malformed() {
        return malformed;
    }

    public long[] rttNanos() {
        return rttNanos;
    }

    public int samples() {
        return samples;
    }

    @Override
    public void close() {
        running = false;
        socket.close();
    }
}
