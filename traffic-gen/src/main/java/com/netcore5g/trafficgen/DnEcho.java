package com.netcore5g.trafficgen;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

/**
 * The simulated Data Network (think: an internet server). Every inner packet the UPF forwards
 * uplink is sent straight back to the UPF's N6 port unchanged. Since the first 4 bytes are the
 * UE IP, the UPF can route the echo downlink to the right UE -> the gNB measures a full round trip.
 *
 * One thread, blocking receive-then-send loop: the echo work is trivial, so one thread keeps up.
 */
public class DnEcho implements AutoCloseable {

    private final DatagramSocket socket;
    private final InetSocketAddress upfN6;
    private final Thread thread;
    private volatile boolean running = true;
    private volatile long echoed;   // written by one thread only, so volatile (visibility) is enough here

    public DnEcho(int localPort, InetSocketAddress upfN6) throws SocketException {
        socket = new DatagramSocket(null);
        socket.setReceiveBufferSize(4 * 1024 * 1024);
        socket.setSendBufferSize(4 * 1024 * 1024);
        socket.bind(new InetSocketAddress(localPort));   // 0.0.0.0:dnPort so the UPF can reach us from anywhere
        this.upfN6 = upfN6;
        thread = new Thread(this::loop, "dn-echo");
    }

    public void start() {
        thread.start();
    }

    public int localPort() {
        return socket.getLocalPort();
    }

    public long echoed() {
        return echoed;
    }

    private void loop() {
        byte[] buf = new byte[65_535];
        DatagramPacket in = new DatagramPacket(buf, buf.length);
        DatagramPacket out = new DatagramPacket(buf, 0, upfN6);
        while (running) {
            try {
                in.setLength(buf.length);
                socket.receive(in);
                out.setData(buf, 0, in.getLength());  // same bytes, no copy
                socket.send(out);
                echoed++;                              // single writer: ++ on a volatile is safe ONLY because of that
            } catch (SocketException e) {
                if (socket.isClosed()) return;         // closed by stop(): normal exit
                // otherwise transient (e.g. UPF not running -> ICMP port unreachable): keep echoing
            } catch (IOException e) {
                if (running) System.err.println("DN echo failed: " + e.getMessage());
            }
        }
    }

    public void stop() throws InterruptedException {
        running = false;
        socket.close();
        thread.join();
    }

    @Override
    public void close() {
        running = false;
        socket.close();
    }
}
