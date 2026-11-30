package com.netcore5g.upf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Starts the whole UPF (all ports ephemeral) and calls its HTTP API like analytics/ would. */
class HttpApiTest {

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private UpfMain upf;
    private String base;

    @BeforeEach
    void setUp() throws Exception {
        upf = UpfMain.start(new UpfMain.Config(0, 0, 0, 0, 2, null, "localhost"));
        base = "http://127.0.0.1:" + upf.http.port();
    }

    @AfterEach
    void tearDown() {
        upf.close();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void health() throws Exception {
        HttpResponse<String> r = get("/actuator/health");
        assertEquals(200, r.statusCode());
        assertEquals("UP", json.readTree(r.body()).get("status").asText());
    }

    @Test
    void metricsHasContractFields() throws Exception {
        upf.rules.add(new ForwardingRule("s1", 4097, 8193, "10.45.0.1", "127.0.0.1", 40000, "127.0.0.1", 9000));
        HttpResponse<String> r = get("/metrics");
        assertEquals(200, r.statusCode());
        JsonNode m = json.readTree(r.body());
        for (String f : List.of("timestampMs", "packetsIn", "packetsOut", "packetsDropped", "bytesIn", "bytesOut",
                "processingNanosTotal", "activeRules", "sessions")) {
            assertTrue(m.has(f), "missing " + f);
        }
        assertEquals(1, m.get("activeRules").asInt());
        JsonNode s = m.get("sessions").get("4097");
        assertEquals("10.45.0.1", s.get("ueIp").asText());
        for (String f : List.of("ulPackets", "ulBytes", "dlPackets", "dlBytes")) {
            assertTrue(s.has(f), "missing session field " + f);
        }
    }

    @Test
    void faultEndpoint() throws Exception {
        HttpResponse<String> drop = post("/fault?type=drop&rate=0.5&durationMs=5000");
        assertEquals(200, drop.statusCode());
        JsonNode d = json.readTree(drop.body());
        assertTrue(d.get("ok").asBoolean());
        assertTrue(d.get("fault").asText().startsWith("drop"));

        assertEquals(200, post("/fault?type=delay&ms=20&durationMs=5000").statusCode());
        assertEquals(20, upf.faults.delayMs());

        HttpResponse<String> clear = post("/fault?type=clear");
        assertEquals(200, clear.statusCode());
        assertEquals("none", json.readTree(clear.body()).get("fault").asText());
    }

    @Test
    void faultBadParamsGive400() throws Exception {
        assertEquals(400, post("/fault?type=drop&rate=2&durationMs=5000").statusCode());
        assertEquals(400, post("/fault?type=drop&rate=abc&durationMs=5000").statusCode());
        assertEquals(400, post("/fault?type=delay&durationMs=5000").statusCode());
        assertEquals(400, post("/fault?type=explode").statusCode());
        assertEquals(400, post("/fault").statusCode());
        assertEquals(405, get("/fault?type=clear").statusCode());
    }
}
