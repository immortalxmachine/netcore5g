package com.netcore5g.smf.upf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

/**
 * SMF side of the SMF -> UPF control channel (see docs/CONTRACTS.md).
 *
 * WIRE FORMAT: [4-byte big-endian length N][N bytes UTF-8 JSON], one response per request.
 * Why a length prefix? TCP is a byte STREAM, not a message protocol: one write() can
 * arrive as two reads, or two writes as one read. The receiver needs to know where a
 * message ends. Options are a delimiter (e.g. newline, but then the payload must
 * escape it) or a length prefix (what we use, like PFCP, HTTP/2 and many binary
 * protocols). DataOutputStream.writeInt() writes big-endian ("network byte order").
 *
 * CONNECTION REUSE: we keep one TCP connection open instead of a 3-way handshake per
 * rule. Because it's shared by all request threads, send() is synchronized: otherwise
 * two threads could interleave their bytes on the socket, or read each other's response.
 * If the connection breaks we reconnect once and retry.
 */
public class TcpUpfControlClient implements UpfControl, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(TcpUpfControlClient.class);
    static final int MAX_FRAME = 64 * 1024;

    private final Supplier<InetSocketAddress> locator; // where is the UPF? (NRF discovery or config)
    private final ObjectMapper json = new ObjectMapper();
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private volatile String lastHost;

    public TcpUpfControlClient(Supplier<InetSocketAddress> locator) {
        this.locator = locator;
    }

    @Override
    public void install(ForwardingRule rule) {
        expectOk(send(Map.of("op", "INSTALL", "rule", rule)));
    }

    @Override
    public void delete(long ulTeid) {
        expectOk(send(Map.of("op", "DELETE", "ulTeid", ulTeid)));
    }

    public boolean ping() {
        try {
            return send(Map.of("op", "PING")).path("ok").asBoolean();
        } catch (UpfUnavailableException e) {
            return false;
        }
    }

    @Override
    public String upfHost() {
        return lastHost != null ? lastHost : locator.get().getHostString();
    }

    private void expectOk(JsonNode resp) {
        if (!resp.path("ok").asBoolean()) {
            throw new UpfUnavailableException("UPF rejected command: " + resp.path("msg").asText(), null);
        }
    }

    /** Send one request frame and read one response frame. Retries once on a broken connection. */
    synchronized JsonNode send(Object request) {
        try {
            byte[] body = json.writeValueAsBytes(request);
            for (int attempt = 1; ; attempt++) {
                try {
                    ensureConnected();
                    out.writeInt(body.length);   // 4-byte length prefix
                    out.write(body);
                    out.flush();
                    int len = in.readInt();      // blocks until the UPF answers (or timeout)
                    if (len < 0 || len > MAX_FRAME) throw new IOException("bad frame length " + len);
                    byte[] resp = in.readNBytes(len);
                    if (resp.length != len) throw new IOException("connection closed mid-frame");
                    return json.readTree(new String(resp, StandardCharsets.UTF_8));
                } catch (IOException e) {
                    closeQuietly();
                    if (attempt >= 2) throw e;   // second failure: give up
                    log.warn("UPF control connection failed ({}), reconnecting", e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new UpfUnavailableException("UPF control channel unavailable: " + e.getMessage(), e);
        }
    }

    private void ensureConnected() throws IOException {
        if (socket != null && socket.isConnected() && !socket.isClosed()) return;
        InetSocketAddress addr = locator.get();
        Socket s = new Socket();
        s.connect(addr, 2000);       // 2 s connect timeout
        s.setSoTimeout(3000);        // 3 s read timeout: never hang an HTTP request forever
        s.setTcpNoDelay(true);       // small request/response messages: disable Nagle batching
        socket = s;
        in = new DataInputStream(s.getInputStream());
        out = new DataOutputStream(s.getOutputStream());
        lastHost = addr.getHostString();
        log.info("Connected to UPF control at {}", addr);
    }

    private void closeQuietly() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
        socket = null;
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }
}
