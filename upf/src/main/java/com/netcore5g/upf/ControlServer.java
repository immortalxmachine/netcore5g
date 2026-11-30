package com.netcore5g.upf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * UPF side of the SMF -> UPF control channel (TCP, default port 8805, see docs/CONTRACTS.md).
 *
 * FRAMING: [4-byte big-endian length N][N bytes UTF-8 JSON]. TCP is a byte stream with no message
 * boundaries, so the length prefix tells us exactly how many bytes belong to one message.
 * One request frame -> exactly one response frame; the SMF reuses one connection for many requests.
 *
 * THREADING: one "acceptor" thread loops on ServerSocket.accept(); every accepted connection gets
 * its own handler thread from a CACHED pool (creates threads on demand, reuses idle ones).
 * Thread-per-connection is the simplest blocking-IO model and fine here: there are only a handful
 * of control connections (one per SMF). For tens of thousands of connections you'd use NIO
 * (Selector) or virtual threads instead.
 *
 * SAFETY: frames larger than 64 KiB (or negative lengths) close the connection, so a buggy or
 * malicious client can't make us allocate gigabytes. Bad JSON gets {"ok":false} but keeps the
 * connection, because the framing is still intact.
 */
public class ControlServer implements AutoCloseable {

    public static final int MAX_FRAME = 64 * 1024;

    private final RuleTable rules;
    private final ObjectMapper json = new ObjectMapper();
    private final ServerSocket serverSocket;
    private final ExecutorService handlers;
    private final Thread acceptor;
    /** Open client sockets, so close() can unblock handler threads stuck in a blocking read. */
    private final Set<Socket> openSockets = ConcurrentHashMap.newKeySet();
    private volatile boolean running = true;

    public ControlServer(int port, RuleTable rules) throws IOException {
        this.rules = rules;
        this.serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);               // allow quick restart while old sockets are in TIME_WAIT
        serverSocket.bind(new InetSocketAddress(port));   // port 0 = ephemeral (used by tests)
        AtomicInteger n = new AtomicInteger();
        this.handlers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "upf-control-conn-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.acceptor = new Thread(this::acceptLoop, "upf-control-acceptor");
    }

    public void start() {
        acceptor.start();
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();   // blocks until a client connects
                openSockets.add(s);
                handlers.execute(() -> handle(s));
            } catch (IOException e) {
                if (running) Log.warn("accept failed: " + e.getMessage());
                // when close() closes the ServerSocket, accept() throws and running is false -> exit
            }
        }
    }

    /** Serve one connection: read frame, answer frame, repeat until the client hangs up. */
    private void handle(Socket socket) {
        String peer = String.valueOf(socket.getRemoteSocketAddress());
        Log.info("control connection from " + peer);
        // try-with-resources closes the socket however we leave this block
        try (socket;
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
            socket.setTcpNoDelay(true);   // small request/response frames: send immediately (no Nagle delay)
            while (running) {
                int len;
                try {
                    len = in.readInt();     // reads exactly 4 bytes, big-endian
                } catch (EOFException e) {
                    break;                  // client closed the connection cleanly between frames
                }
                if (len < 0 || len > MAX_FRAME) {
                    Log.warn("frame length " + len + " from " + peer + " exceeds limit, closing connection");
                    break;                  // we can't resync the stream, so drop the connection
                }
                byte[] body = in.readNBytes(len);   // loops internally until len bytes or EOF
                if (body.length != len) break;      // connection died mid-frame
                Map<String, Object> response = handleRequest(body);
                byte[] resp = json.writeValueAsBytes(response);
                out.writeInt(resp.length);
                out.write(resp);
                out.flush();
            }
        } catch (SocketException e) {
            // connection reset by peer, or server shutting down: nothing to do
        } catch (IOException e) {
            Log.warn("control connection " + peer + " failed: " + e.getMessage());
        }
        openSockets.remove(socket);
        Log.info("control connection from " + peer + " closed");
    }

    /** Decode one JSON request and execute it. Package-private so tests can call it directly. */
    Map<String, Object> handleRequest(byte[] body) {
        try {
            JsonNode req = json.readTree(new String(body, StandardCharsets.UTF_8));
            String op = req.path("op").asText("");
            switch (op) {
                case "INSTALL": {
                    JsonNode ruleNode = req.get("rule");
                    if (ruleNode == null || !ruleNode.isObject()) return reply(false, "missing rule");
                    // Jackson maps JSON fields onto the record's components by name
                    ForwardingRule rule = json.treeToValue(ruleNode, ForwardingRule.class);
                    rules.add(rule);
                    Log.info("installed rule ulTeid=" + rule.ulTeid() + " dlTeid=" + rule.dlTeid()
                            + " ueIp=" + rule.ueIp() + " (active=" + rules.size() + ")");
                    return reply(true, "installed");
                }
                case "DELETE": {
                    JsonNode teid = req.get("ulTeid");
                    if (teid == null || !teid.canConvertToLong()) return reply(false, "missing ulTeid");
                    boolean existed = rules.delete(teid.asLong());
                    return existed ? reply(true, "deleted") : reply(false, "unknown ulTeid " + teid.asLong());
                }
                case "PING":
                    return reply(true, "pong");
                default:
                    return reply(false, "unknown op '" + op + "'");
            }
        } catch (IllegalArgumentException e) {
            return reply(false, e.getMessage());          // invalid rule contents
        } catch (IOException e) {
            String reason = e.getMessage() == null ? "unparseable" : e.getMessage().lines().findFirst().orElse("");
            return reply(false, "bad JSON: " + reason);
        }
    }

    private static Map<String, Object> reply(boolean ok, String msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("msg", msg);
        return m;
    }

    @Override
    public void close() {
        running = false;
        try {
            serverSocket.close();   // makes accept() throw, ending the acceptor thread
        } catch (IOException ignored) {
        }
        // A thread blocked in socket read() ignores interrupts; closing its socket is what wakes it.
        for (Socket s : openSockets) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        handlers.shutdownNow();
    }
}
