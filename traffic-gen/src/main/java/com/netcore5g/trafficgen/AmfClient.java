package com.netcore5g.trafficgen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AMF mode: register each UE through the real control plane (AMF -> SMF -> UPF rule install),
 * exactly as a gNB would forward a UE's registration. Uses the JDK's java.net.http.HttpClient.
 */
public class AmfClient {

    private final String amfUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json = new ObjectMapper();

    public AmfClient(String amfUrl) {
        this.amfUrl = amfUrl.endsWith("/") ? amfUrl.substring(0, amfUrl.length() - 1) : amfUrl;
    }

    /** supi for UE number i (1-based): imsi-00101 + 10-digit zero-padded index, e.g. imsi-001010000000001. */
    public static String supi(int index) {
        return String.format("imsi-00101%010d", index);
    }

    /** POST /namf/v1/ue/register and read the PDU session from the response. */
    public UeSession register(String supi, String gnbHost, int gnbPort) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("supi", supi);
        body.put("gnbHost", gnbHost);
        body.put("gnbPort", gnbPort);
        HttpRequest req = HttpRequest.newBuilder(URI.create(amfUrl + "/namf/v1/ue/register"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("AMF register " + supi + " failed: HTTP " + resp.statusCode() + " " + resp.body());
        }
        return parseSession(json.readTree(resp.body()));
    }

    /** Pull the tunnel info out of {"supi":..,"state":..,"session":{...}}. Package-private for tests. */
    static UeSession parseSession(JsonNode ue) throws IOException {
        JsonNode s = ue.path("session");
        if (!s.isObject()) throw new IOException("AMF response has no session: " + ue);
        return new UeSession(ue.path("supi").asText(), s.path("sessionId").asText(),
                s.path("ulTeid").asLong(), s.path("dlTeid").asLong(),
                Payload.ipv4ToInt(s.path("ueIp").asText()),
                s.path("upfHost").asText(), s.path("upfN3Port").asInt());
    }

    /** Best-effort cleanup: deregistering releases the PDU session (and the UPF rule). */
    public void deregister(String supi) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(amfUrl + "/namf/v1/ue/" + supi + "/deregister"))
                    .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build();
            http.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            System.err.println("deregister " + supi + " failed: " + e.getMessage());
        }
    }
}
