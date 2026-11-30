package com.netcore5g.upf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Talks to a real ControlServer over a real localhost TCP socket, using the contract's framing. */
class ControlServerTest {

    private final ObjectMapper json = new ObjectMapper();
    private RuleTable rules;
    private ControlServer server;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;

    @BeforeEach
    void setUp() throws IOException {
        rules = new RuleTable();
        server = new ControlServer(0, rules);   // port 0 = ephemeral
        server.start();
        socket = new Socket("127.0.0.1", server.port());
        socket.setSoTimeout(3000);
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());
    }

    @AfterEach
    void tearDown() throws IOException {
        socket.close();
        server.close();
    }

    private JsonNode call(String requestJson) throws IOException {
        byte[] body = requestJson.getBytes(StandardCharsets.UTF_8);
        out.writeInt(body.length);
        out.write(body);
        out.flush();
        int len = in.readInt();
        return json.readTree(new String(in.readNBytes(len), StandardCharsets.UTF_8));
    }

    @Test
    void manyRequestsOnOneConnection() throws IOException {
        JsonNode ping = call("{\"op\":\"PING\"}");
        assertTrue(ping.get("ok").asBoolean());

        JsonNode installed = call("{\"op\":\"INSTALL\",\"rule\":{\"sessionId\":\"uuid\",\"ulTeid\":4097,\"dlTeid\":8193,"
                + "\"ueIp\":\"10.45.0.1\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":40000,\"dnHost\":\"127.0.0.1\",\"dnPort\":9000}}");
        assertTrue(installed.get("ok").asBoolean());
        assertEquals("installed", installed.get("msg").asText());
        assertNotNull(rules.byUlTeid(4097));
        assertNotNull(rules.byUeIp("10.45.0.1"));

        JsonNode deleted = call("{\"op\":\"DELETE\",\"ulTeid\":4097}");
        assertTrue(deleted.get("ok").asBoolean());
        assertNull(rules.byUlTeid(4097));

        JsonNode again = call("{\"op\":\"DELETE\",\"ulTeid\":4097}");
        assertFalse(again.get("ok").asBoolean());
    }

    @Test
    void errorsAnswerOkFalseAndKeepConnection() throws IOException {
        assertFalse(call("{\"op\":\"BOGUS\"}").get("ok").asBoolean());
        assertFalse(call("this is not json").get("ok").asBoolean());
        assertFalse(call("{\"op\":\"INSTALL\"}").get("ok").asBoolean());
        JsonNode bad = call("{\"op\":\"INSTALL\",\"rule\":{\"sessionId\":\"x\",\"ulTeid\":1,\"dlTeid\":2,"
                + "\"ueIp\":\"nope\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":1,\"dnHost\":\"127.0.0.1\",\"dnPort\":1}}");
        assertFalse(bad.get("ok").asBoolean());
        assertTrue(bad.get("msg").asText().contains("ueIp"));
        // connection still usable
        assertTrue(call("{\"op\":\"PING\"}").get("ok").asBoolean());
    }

    @Test
    void oversizeFrameClosesConnection() throws IOException {
        out.writeInt(ControlServer.MAX_FRAME + 1);
        out.flush();
        // the server closes without answering: our next read hits end-of-stream
        assertThrows(EOFException.class, () -> in.readInt());
    }

    @Test
    void secondConnectionWorksIndependently() throws IOException {
        try (Socket s2 = new Socket("127.0.0.1", server.port())) {
            DataOutputStream o2 = new DataOutputStream(s2.getOutputStream());
            DataInputStream i2 = new DataInputStream(s2.getInputStream());
            byte[] body = "{\"op\":\"PING\"}".getBytes(StandardCharsets.UTF_8);
            o2.writeInt(body.length);
            o2.write(body);
            o2.flush();
            int len = i2.readInt();
            assertTrue(json.readTree(i2.readNBytes(len)).get("ok").asBoolean());
        }
        assertTrue(call("{\"op\":\"PING\"}").get("ok").asBoolean());
    }
}
