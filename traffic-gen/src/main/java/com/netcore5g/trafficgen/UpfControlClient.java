package com.netcore5g.trafficgen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Direct mode only: we act as the SMF and install/delete rules on the UPF ourselves, using the
 * same length-prefixed JSON protocol over ONE reused TCP connection (docs/CONTRACTS.md).
 * Used from a single thread, so no synchronization needed.
 */
public class UpfControlClient implements AutoCloseable {

    private static final int MAX_FRAME = 64 * 1024;
    private final ObjectMapper json = new ObjectMapper();
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;

    public UpfControlClient(String host, int port) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 2000);
        socket.setSoTimeout(3000);
        socket.setTcpNoDelay(true);
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());
    }

    public void install(UeSession s, String gnbHost, int gnbPort, String dnHost, int dnPort) throws IOException {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("sessionId", s.sessionId());
        rule.put("ulTeid", s.ulTeid());
        rule.put("dlTeid", s.dlTeid());
        rule.put("ueIp", Payload.intToIpv4(s.ueIp()));
        rule.put("gnbHost", gnbHost);
        rule.put("gnbPort", gnbPort);
        rule.put("dnHost", dnHost);
        rule.put("dnPort", dnPort);
        expectOk(call(Map.of("op", "INSTALL", "rule", rule)));
    }

    public boolean delete(long ulTeid) throws IOException {
        return call(Map.of("op", "DELETE", "ulTeid", ulTeid)).path("ok").asBoolean();
    }

    public boolean ping() throws IOException {
        return call(Map.of("op", "PING")).path("ok").asBoolean();
    }

    private JsonNode call(Object request) throws IOException {
        byte[] body = json.writeValueAsBytes(request);
        out.writeInt(body.length);   // 4-byte big-endian length prefix
        out.write(body);
        out.flush();
        int len = in.readInt();
        if (len < 0 || len > MAX_FRAME) throw new IOException("bad frame length " + len);
        return json.readTree(new String(in.readNBytes(len), StandardCharsets.UTF_8));
    }

    private static void expectOk(JsonNode resp) throws IOException {
        if (!resp.path("ok").asBoolean()) throw new IOException("UPF rejected rule: " + resp.path("msg").asText());
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
