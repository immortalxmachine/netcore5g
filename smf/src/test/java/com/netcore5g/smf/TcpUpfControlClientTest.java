package com.netcore5g.smf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.netcore5g.smf.upf.ForwardingRule;
import com.netcore5g.smf.upf.TcpUpfControlClient;
import com.netcore5g.smf.upf.UpfUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Talks to a tiny fake UPF control server on a real localhost TCP socket,
 * to check the length-prefixed framing byte for byte.
 */
class TcpUpfControlClientTest {

    private final ObjectMapper om = new ObjectMapper();
    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private ServerSocket server;

    /** Fake UPF: reads frames, records them, answers ok (or rejects DELETE). */
    private void startFakeUpf() throws IOException {
        server = new ServerSocket(0); // port 0 = let the OS pick a free port
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                while (true) {
                    int len = in.readInt();
                    JsonNode req = om.readTree(new String(in.readNBytes(len), StandardCharsets.UTF_8));
                    received.add(req);
                    boolean ok = !"DELETE".equals(req.path("op").asText());
                    byte[] resp = om.writeValueAsBytes(java.util.Map.of("ok", ok, "msg", ok ? "installed" : "no such teid"));
                    out.writeInt(resp.length);
                    out.write(resp);
                    out.flush();
                }
            } catch (IOException ignored) {
                // client closed
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        if (server != null) server.close();
    }

    @Test
    void installSendsContractJsonOverOneConnection() throws Exception {
        startFakeUpf();
        try (TcpUpfControlClient client = new TcpUpfControlClient(
                () -> new InetSocketAddress("127.0.0.1", server.getLocalPort()))) {
            assertTrue(client.ping());
            client.install(new ForwardingRule("s1", 4097, 8193, "10.45.0.1", "127.0.0.1", 40000, "127.0.0.1", 9000));
        }
        assertEquals("PING", received.get(0).path("op").asText());
        JsonNode rule = received.get(1).path("rule");
        assertEquals("INSTALL", received.get(1).path("op").asText());
        assertEquals(4097, rule.path("ulTeid").asLong());
        assertEquals(8193, rule.path("dlTeid").asLong());
        assertEquals("10.45.0.1", rule.path("ueIp").asText());
        assertEquals(9000, rule.path("dnPort").asInt());
    }

    @Test
    void rejectedCommandBecomesException() throws Exception {
        startFakeUpf();
        try (TcpUpfControlClient client = new TcpUpfControlClient(
                () -> new InetSocketAddress("127.0.0.1", server.getLocalPort()))) {
            UpfUnavailableException e = assertThrows(UpfUnavailableException.class, () -> client.delete(1));
            assertTrue(e.getMessage().contains("no such teid"));
        }
    }

    @Test
    void unreachableUpfBecomesException() throws Exception {
        int deadPort;
        try (ServerSocket s = new ServerSocket(0)) {
            deadPort = s.getLocalPort(); // grab a free port, then close it so nothing listens
        }
        try (TcpUpfControlClient client = new TcpUpfControlClient(
                () -> new InetSocketAddress("127.0.0.1", deadPort))) {
            assertFalse(client.ping());
            assertThrows(UpfUnavailableException.class, () -> client.delete(1));
        }
    }
}
