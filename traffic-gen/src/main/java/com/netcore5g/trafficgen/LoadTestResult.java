package com.netcore5g.trafficgen;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Final numbers of one load test, written to results/loadtest.json (fields per docs/CONTRACTS.md).
 * Latency percentiles are null when no packet came back (e.g. the UPF was not running).
 */
public record LoadTestResult(String mode, int ues, int ratePps, int durationS, int payloadBytes,
                             long sent, long received, double lossPct, double throughputPps,
                             double throughputMbps, Double p50Ms, Double p95Ms, Double p99Ms,
                             Integer upfWorkers, String timestamp) {

    /**
     * Turn raw counters + RTT samples into the result.
     *
     * @param rttNanos      RTT samples; the first {@code samples} entries are used and get SORTED in place
     * @param receivedBytes inner payload bytes that came back
     */
    public static LoadTestResult compute(Args a, long sent, long received, long receivedBytes,
                                         long[] rttNanos, int samples) {
        double lossPct = sent == 0 ? 0 : 100.0 * (sent - received) / sent;
        // throughput over the configured sending window, as the contract defines it
        double pps = (double) received / a.durationS();
        double mbps = receivedBytes * 8.0 / a.durationS() / 1e6;
        Percentiles.sort(rttNanos, samples);
        return new LoadTestResult(a.mode(), a.ues(), a.ratePps(), a.durationS(), a.payloadBytes(),
                sent, received, round(Math.max(lossPct, 0), 3), round(pps, 1), round(mbps, 3),
                ms(rttNanos, samples, 50), ms(rttNanos, samples, 95), ms(rttNanos, samples, 99),
                a.upfWorkersLabel(), Instant.now().toString());
    }

    private static Double ms(long[] sorted, int n, double p) {
        long v = Percentiles.nearestRank(sorted, n, p);
        return v < 0 ? null : round(v / 1e6, 3);
    }

    static double round(double v, int decimals) {
        double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    /** JSON layout in the contract's order (LinkedHashMap keeps insertion order). */
    public Map<String, Object> toJsonMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode);
        m.put("ues", ues);
        m.put("ratePps", ratePps);
        m.put("durationS", durationS);
        m.put("payloadBytes", payloadBytes);
        m.put("sent", sent);
        m.put("received", received);
        m.put("lossPct", lossPct);
        m.put("throughputPps", throughputPps);
        m.put("throughputMbps", throughputMbps);
        Map<String, Object> lat = new LinkedHashMap<>();
        lat.put("p50", p50Ms);
        lat.put("p95", p95Ms);
        lat.put("p99", p99Ms);
        m.put("latencyMs", lat);
        m.put("upfWorkers", upfWorkers);
        m.put("timestamp", timestamp);
        return m;
    }

    /** Write pretty JSON, creating parent directories as needed. */
    public void writeTo(Path path) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(path.toFile(), toJsonMap());
    }

    /** Human-readable summary table for the console. */
    public String table() {
        String fmt = "  %-16s %s%n";
        StringBuilder sb = new StringBuilder();
        sb.append("+---------------- NetCore5G load test (simulated traffic) ----------------+\n");
        sb.append(String.format(fmt, "mode", mode));
        sb.append(String.format(fmt, "UEs", ues));
        sb.append(String.format(fmt, "offered rate", ratePps + " pps for " + durationS + " s, " + payloadBytes + " B payload"));
        sb.append(String.format(fmt, "sent", sent));
        sb.append(String.format(fmt, "received", received));
        sb.append(String.format(fmt, "loss", lossPct + " %"));
        sb.append(String.format(fmt, "throughput", throughputPps + " pps, " + throughputMbps + " Mbit/s"));
        sb.append(String.format(fmt, "RTT p50/p95/p99", p50Ms + " / " + p95Ms + " / " + p99Ms + " ms"));
        sb.append(String.format(fmt, "upfWorkers", upfWorkers));
        sb.append("+-------------------------------------------------------------------------+\n");
        return sb.toString();
    }
}
