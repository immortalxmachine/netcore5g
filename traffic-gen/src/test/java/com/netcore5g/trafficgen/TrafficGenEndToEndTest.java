package com.netcore5g.trafficgen;

import com.netcore5g.upf.UpfMain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Runs a short direct-mode load test against an in-process UPF on ephemeral ports. */
class TrafficGenEndToEndTest {

    @Test
    void directModeAgainstRealUpf(@TempDir Path dir) throws Exception {
        try (UpfMain upf = UpfMain.start(new UpfMain.Config(0, 0, 0, 0, 2, null, "localhost"))) {
            Path out = dir.resolve("loadtest.json");
            Args a = Args.parse(new String[]{"--mode", "direct", "--ues", "5", "--rate", "500", "--duration", "1",
                    "--upf-control-port", String.valueOf(upf.controlPort()),
                    "--upf-n3-port", String.valueOf(upf.n3Port()),
                    "--upf-n6-port", String.valueOf(upf.n6Port()),
                    "--dn-port", "0", "--drain-ms", "500", "--out", out.toString()});
            LoadTestResult r = new TrafficGen().run(a);

            assertEquals(500, r.sent());
            assertTrue(r.received() >= 490, "received " + r.received());   // localhost: ~no loss
            assertNotNull(r.p50Ms());
            assertTrue(Files.exists(out));
            // UPF saw every uplink packet plus at least the echoes that made it back to the gNB
            assertTrue(upf.metrics().packetsIn() >= r.sent() + r.received());
        }
    }
}
