package com.netcore5g.trafficgen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoadTestResultTest {

    private static Args args() {
        return Args.parse(new String[]{"--ues", "4", "--rate", "100", "--duration", "2", "--payload", "200",
                "--upf-workers-label", "8"});
    }

    @Test
    void computesNumbers() {
        long[] rtt = new long[1000];
        for (int i = 0; i < 100; i++) rtt[i] = (i + 1) * 1_000_000L;   // 1..100 ms
        LoadTestResult r = LoadTestResult.compute(args(), 200, 100, 100 * 200, rtt, 100);
        assertEquals(50.0, r.lossPct());
        assertEquals(50.0, r.throughputPps());                // 100 received / 2 s
        assertEquals(0.08, r.throughputMbps());               // 20000 B * 8 / 2 s / 1e6
        assertEquals(50.0, r.p50Ms());
        assertEquals(95.0, r.p95Ms());
        assertEquals(99.0, r.p99Ms());
        assertEquals(8, r.upfWorkers());
    }

    @Test
    void noPacketsBackGivesNullLatency() {
        LoadTestResult r = LoadTestResult.compute(args(), 200, 0, 0, new long[10], 0);
        assertEquals(100.0, r.lossPct());
        assertNull(r.p50Ms());
    }

    @Test
    void jsonHasContractFields(@TempDir Path dir) throws Exception {
        LoadTestResult r = LoadTestResult.compute(args(), 10, 10, 2000, new long[]{1_000_000, 2_000_000, 0, 0, 0, 0, 0, 0, 0, 0}, 2);
        Path out = dir.resolve("nested/dir/loadtest.json");      // parent dirs get created
        r.writeTo(out);
        JsonNode j = new ObjectMapper().readTree(Files.readString(out));
        for (String f : List.of("ues", "ratePps", "durationS", "sent", "received", "lossPct", "throughputPps",
                "throughputMbps", "latencyMs", "upfWorkers", "payloadBytes", "mode", "timestamp")) {
            assertTrue(j.has(f), "missing " + f);
        }
        for (String p : List.of("p50", "p95", "p99")) assertTrue(j.get("latencyMs").has(p));
        assertEquals(4, j.get("ues").asInt());
        assertEquals(0.0, j.get("lossPct").asDouble());
        assertEquals("direct", j.get("mode").asText());
    }

    @Test
    void upfWorkersNullWhenNotGiven(@TempDir Path dir) throws Exception {
        Args a = Args.parse(new String[0]);
        LoadTestResult r = LoadTestResult.compute(a, 0, 0, 0, new long[1], 0);
        r.writeTo(dir.resolve("r.json"));
        JsonNode j = new ObjectMapper().readTree(dir.resolve("r.json").toFile());
        assertTrue(j.has("upfWorkers"));
        assertTrue(j.get("upfWorkers").isNull());
        assertEquals(0.0, j.get("lossPct").asDouble());    // nothing sent -> no division by zero
    }
}
