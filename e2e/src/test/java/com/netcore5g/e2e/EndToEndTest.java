package com.netcore5g.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Whole-system test with NO mocks:
 *   1. start NRF, UPF, SMF, AMF as real processes (java -jar) on free ports
 *   2. wait until AMF, SMF and UPF have registered with the NRF
 *   3. register a UE at the AMF -> AMF finds the SMF via NRF -> SMF allocates IP/TEIDs and
 *      installs a rule on the UPF over TCP
 *   4. send a GTP-U packet (uplink) to the UPF, receive the de-tunnelled packet at a fake DN socket,
 *      echo it back to the UPF N6 port, and receive it re-tunnelled (downlink) at a fake gNB socket
 *   5. deregister and check the UPF removed the rule
 * The GTP-U header is built by hand here on purpose (independent of the UPF's own codec),
 * so a symmetric bug in the UPF encoder/decoder could not hide.
 */
class EndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final List<Process> PROCS = new ArrayList<>();
    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize(); // tests run in e2e/

    private static int nrfPort, amfPort, smfPort, upfHttp, upfCtl, upfN3, upfN6;
    private static DatagramSocket gnb, dn;   // the test plays gNB and data network

    @BeforeAll
    static void startCore() throws Exception {
        gnb = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        dn = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        gnb.setSoTimeout(5000);
        dn.setSoTimeout(5000);

        nrfPort = freeTcp(); amfPort = freeTcp(); smfPort = freeTcp(); upfHttp = freeTcp(); upfCtl = freeTcp();
        upfN3 = freeUdp(); upfN6 = freeUdp();
        String nrfUrl = "http://127.0.0.1:" + nrfPort;

        start("nrf", Map.of("NRF_PORT", "" + nrfPort));
        waitHealthy(nrfPort);
        start("upf", Map.of("NRF_URL", nrfUrl, "NF_HOST", "127.0.0.1", "UPF_HTTP_PORT", "" + upfHttp,
                "UPF_CONTROL_PORT", "" + upfCtl, "UPF_N3_PORT", "" + upfN3, "UPF_N6_PORT", "" + upfN6,
                "UPF_WORKERS", "2"));
        start("smf", Map.of("NRF_URL", nrfUrl, "NF_HOST", "127.0.0.1", "SMF_PORT", "" + smfPort,
                "UPF_N3_PORT", "" + upfN3, "DN_HOST", "127.0.0.1", "DN_PORT", "" + dn.getLocalPort()));
        start("amf", Map.of("NRF_URL", nrfUrl, "NF_HOST", "127.0.0.1", "AMF_PORT", "" + amfPort));
        waitHealthy(upfHttp);
        waitHealthy(smfPort);
        waitHealthy(amfPort);
        // service discovery is asynchronous (first heartbeat tick): wait until everyone is visible
        for (String t : List.of("UPF", "SMF", "AMF")) {
            waitFor(() -> discover(t).size() == 1, "NRF to list " + t);
        }
    }

    @AfterAll
    static void stopCore() {
        PROCS.forEach(Process::destroy);   // SIGTERM / TerminateProcess: graceful first
        for (Process p : PROCS) {
            try {
                if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                p.destroyForcibly();
            }
        }
        if (gnb != null) gnb.close();
        if (dn != null) dn.close();
    }

    @Test
    void ueRegistersAndUserPlaneForwardsBothWays() throws Exception {
        // --- control plane: register the UE ---
        JsonNode ue = post("http://127.0.0.1:" + amfPort + "/namf/v1/ue/register",
                "{\"supi\":\"imsi-001010000000001\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":" + gnb.getLocalPort() + "}");
        assertEquals("REGISTERED", ue.path("state").asText(), ue.toString());
        JsonNode s = ue.path("session");
        String ueIp = s.path("ueIp").asText();
        long ulTeid = s.path("ulTeid").asLong();
        long dlTeid = s.path("dlTeid").asLong();
        assertTrue(ueIp.startsWith("10.45."), ueIp);
        assertEquals(upfN3, s.path("upfN3Port").asInt());

        // --- user plane, uplink: gNB -> UPF(N3) -> DN ---
        byte[] inner = innerPacket(ueIp, "hello-5g");
        sendTo(gnb, gtpu(ulTeid, inner), upfN3);
        DatagramPacket atDn = receive(dn);
        assertArrayEquals(inner, slice(atDn), "UPF must strip exactly the 8-byte GTP-U header");

        // --- user plane, downlink: DN -> UPF(N6) -> gNB ---
        sendTo(dn, inner, upfN6);
        byte[] atGnb = slice(receive(gnb));
        ByteBuffer h = ByteBuffer.wrap(atGnb);
        assertEquals(0x30, h.get() & 0xFF, "GTP version 1, PT=1");
        assertEquals(0xFF, h.get() & 0xFF, "G-PDU");
        assertEquals(inner.length, h.getShort() & 0xFFFF, "length field");
        assertEquals(dlTeid, h.getInt() & 0xFFFFFFFFL, "downlink TEID");
        byte[] payload = new byte[atGnb.length - 8];
        h.get(payload);
        assertArrayEquals(inner, payload);

        // unknown TEID must be dropped, not forwarded
        sendTo(gnb, gtpu(0xDEAD, inner), upfN3);
        dn.setSoTimeout(500);
        assertThrows(SocketTimeoutException.class, () -> dn.receive(new DatagramPacket(new byte[2048], 2048)));

        JsonNode m = get("http://127.0.0.1:" + upfHttp + "/metrics");
        assertEquals(1, m.path("activeRules").asInt());
        assertTrue(m.path("packetsDropped").asLong() >= 1);
        assertTrue(m.path("packetsOut").asLong() >= 2);

        // --- deregister: SMF must delete the UPF rule ---
        JsonNode d = post("http://127.0.0.1:" + amfPort + "/namf/v1/ue/imsi-001010000000001/deregister", "");
        assertEquals("DEREGISTERED", d.path("state").asText());
        assertEquals(0, get("http://127.0.0.1:" + upfHttp + "/metrics").path("activeRules").asInt());
    }

    // ---------------------------------------------------------------- helpers

    /** Inner payload per CONTRACTS.md: [4B UE IPv4][8B seq][8B time][data]. */
    private static byte[] innerPacket(String ueIp, String data) throws UnknownHostException {
        byte[] d = data.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(20 + d.length)
                .put(InetAddress.getByName(ueIp).getAddress()).putLong(1).putLong(System.nanoTime()).put(d)
                .array();
    }

    /** Hand-built GTPv1-U header + payload. */
    private static byte[] gtpu(long teid, byte[] payload) {
        return ByteBuffer.allocate(8 + payload.length)
                .put((byte) 0x30).put((byte) 0xFF).putShort((short) payload.length).putInt((int) teid).put(payload)
                .array();
    }

    private static void sendTo(DatagramSocket s, byte[] data, int port) throws IOException {
        s.send(new DatagramPacket(data, data.length, InetAddress.getLoopbackAddress(), port));
    }

    private static DatagramPacket receive(DatagramSocket s) throws IOException {
        DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
        s.receive(p);
        return p;
    }

    private static byte[] slice(DatagramPacket p) {
        return java.util.Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + p.getLength());
    }

    private static void start(String module, Map<String, String> env) throws IOException {
        File jar = ROOT.resolve(module).resolve("target").resolve(module + ".jar").toFile();
        assertTrue(jar.isFile(), "missing " + jar + " (run ./mvnw package first)");
        String java = ProcessHandle.current().info().command().orElse("java"); // same JVM that runs the tests
        ProcessBuilder pb = new ProcessBuilder(java, "-Xmx256m", "-jar", jar.getPath());
        pb.environment().putAll(new HashMap<>(env));
        Path log = ROOT.resolve("e2e").resolve("target").resolve(module + "-e2e.log");
        Files.createDirectories(log.getParent());
        pb.redirectErrorStream(true).redirectOutput(log.toFile());
        PROCS.add(pb.start());
    }

    private static void waitHealthy(int port) {
        waitFor(() -> {
            try {
                return "UP".equals(get("http://127.0.0.1:" + port + "/actuator/health").path("status").asText());
            } catch (Exception e) {
                return false;
            }
        }, "health on port " + port);
    }

    private static List<JsonNode> discover(String type) {
        try {
            List<JsonNode> out = new ArrayList<>();
            get("http://127.0.0.1:" + nrfPort + "/nnrf-disc/v1/nf-instances?target-nf-type=" + type)
                    .path("nfInstances").forEach(out::add);
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static void waitFor(BooleanSupplier cond, String what) {
        long deadline = System.currentTimeMillis() + 90_000; // Spring Boot startup on a slow CI runner
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) return;
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        fail("timed out waiting for " + what);
    }

    private static JsonNode get(String url) throws IOException, InterruptedException {
        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).build(),
                HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(r.body());
    }

    private static JsonNode post(String url, String body) throws IOException, InterruptedException {
        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(r.body());
    }

    private static int freeTcp() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static int freeUdp() throws IOException {
        try (DatagramSocket s = new DatagramSocket(0)) {
            return s.getLocalPort();
        }
    }
}
