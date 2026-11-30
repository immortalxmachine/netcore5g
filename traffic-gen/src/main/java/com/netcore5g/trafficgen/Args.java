package com.netcore5g.trafficgen;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Command-line options, parsed from "--name value" pairs. Hand-written (no picocli etc.) to keep
 * the jar dependency-free apart from Jackson. Immutable record = safe to share between threads.
 */
public record Args(
        String mode,              // "direct" (install rules ourselves) or "amf" (register UEs via the AMF)
        int ues,                  // number of simulated UEs (sessions)
        int ratePps,              // TOTAL uplink packets per second, spread round-robin over the UEs
        int durationS,            // seconds of sending
        int payloadBytes,         // inner packet size (>= 20: ip+seq+timestamp)
        String upfHost,           // where the UPF runs
        int upfControlPort,       // direct mode: TCP control port (8805)
        int upfN3Port,            // direct mode: GTP-U port (2152); amf mode reads it from the session
        int upfN6Port,            // DN echo target (2153)
        String amfUrl,            // amf mode: AMF base URL
        String gnbHost,           // host the UPF should send downlink to (our gNB socket's address)
        int gnbPort,              // local gNB UDP port; 0 = OS picks (k8s needs a fixed one to expose)
        String dnHost,            // direct mode: dnHost written into the rules (where our DN socket is)
        int dnPort,               // local DN UDP port (in amf mode must match the SMF's DN_PORT)
        String out,               // results JSON path
        long drainMs,             // how long to keep receiving after the last send
        Integer upfWorkersLabel   // optional, copied into the results as upfWorkers (null if absent)
) {

    static final String USAGE = String.join("\n",
            "Usage: java -jar traffic-gen.jar [options]",
            "  --mode direct|amf          default direct",
            "  --ues N                    default 10",
            "  --rate PPS                 total uplink packets/s, default 1000",
            "  --duration S               default 10",
            "  --payload BYTES            inner packet size >= 20, default 200",
            "  --upf-host HOST            default 127.0.0.1",
            "  --upf-control-port PORT    default 8805 (direct mode)",
            "  --upf-n3-port PORT         default 2152 (direct mode)",
            "  --upf-n6-port PORT         default 2153",
            "  --amf-url URL              default http://localhost:8082 (amf mode)",
            "  --gnb-host HOST            address the UPF sends downlink to, default 127.0.0.1",
            "  --gnb-port PORT            local gNB UDP port, default 0 (ephemeral)",
            "  --dn-host HOST             DN address put into rules (direct mode), default 127.0.0.1",
            "  --dn-port PORT             local DN UDP port, default 9000",
            "  --out PATH                 default results/loadtest.json",
            "  --drain-ms MS              receive time after sending stops, default 1000",
            "  --upf-workers-label N      recorded as upfWorkers in the results (optional)");

    private static final Set<String> KNOWN = Set.of("mode", "ues", "rate", "duration", "payload", "upf-host",
            "upf-control-port", "upf-n3-port", "upf-n6-port", "amf-url", "gnb-host", "gnb-port", "dn-host",
            "dn-port", "out", "drain-ms", "upf-workers-label");

    /** Parse and validate. Throws IllegalArgumentException with a readable message on bad input. */
    public static Args parse(String[] argv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < argv.length; i++) {
            String a = argv[i];
            if (!a.startsWith("--")) throw new IllegalArgumentException("unexpected argument '" + a + "'");
            String name = a.substring(2);
            String value;
            int eq = name.indexOf('=');
            if (eq >= 0) {                    // also accept --name=value
                value = name.substring(eq + 1);
                name = name.substring(0, eq);
            } else {
                if (i + 1 >= argv.length) throw new IllegalArgumentException("missing value for --" + name);
                value = argv[++i];
            }
            if (!KNOWN.contains(name)) throw new IllegalArgumentException("unknown option --" + name);
            m.put(name, value);
        }

        String mode = m.getOrDefault("mode", "direct");
        if (!mode.equals("direct") && !mode.equals("amf")) throw new IllegalArgumentException("--mode must be direct or amf");
        Args a = new Args(
                mode,
                intArg(m, "ues", 10, 1, 10_000),
                intArg(m, "rate", 1000, 1, 10_000_000),
                intArg(m, "duration", 10, 1, 3600),
                intArg(m, "payload", 200, Payload.MIN_SIZE, 60_000),
                m.getOrDefault("upf-host", "127.0.0.1"),
                intArg(m, "upf-control-port", 8805, 1, 65535),
                intArg(m, "upf-n3-port", 2152, 1, 65535),
                intArg(m, "upf-n6-port", 2153, 1, 65535),
                m.getOrDefault("amf-url", "http://localhost:8082"),
                m.getOrDefault("gnb-host", "127.0.0.1"),
                intArg(m, "gnb-port", 0, 0, 65535),
                m.getOrDefault("dn-host", "127.0.0.1"),
                intArg(m, "dn-port", 9000, 0, 65535),
                m.getOrDefault("out", "results/loadtest.json"),
                intArg(m, "drain-ms", 1000, 0, 60_000),
                m.containsKey("upf-workers-label") ? intArg(m, "upf-workers-label", 0, 1, 4096) : null);
        return a;
    }

    private static int intArg(Map<String, String> m, String name, int def, int min, int max) {
        String v = m.get(name);
        if (v == null) return def;
        int n;
        try {
            n = Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + name + " must be an integer, got '" + v + "'");
        }
        if (n < min || n > max) throw new IllegalArgumentException("--" + name + " must be between " + min + " and " + max);
        return n;
    }
}
