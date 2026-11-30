package com.netcore5g.upf;

import java.io.IOException;
import java.util.Map;

/**
 * UPF entry point: reads configuration from environment variables (defaults from docs/CONTRACTS.md),
 * wires the components together and starts them.
 *
 * <pre>
 *   UPF_HTTP_PORT    8084   /metrics, /actuator/health, /fault
 *   UPF_CONTROL_PORT 8805   TCP control channel from the SMF
 *   UPF_N3_PORT      2152   GTP-U from the gNB
 *   UPF_N6_PORT      2153   plain packets from the DN
 *   UPF_WORKERS      #cores packet worker threads
 *   NRF_URL          unset  if set, register with the NRF
 *   NF_HOST          localhost  host name advertised to the NRF
 * </pre>
 *
 * Also usable from tests: {@link #start(Config)} with port 0 everywhere gives ephemeral ports.
 */
public class UpfMain implements AutoCloseable {

    /**
     * Size of the bounded queue in front of the workers. Big enough to absorb short bursts
     * (a paced sender on Windows sends in ~1-15 ms bursts), small enough that a packet never waits
     * long: at 100k packets/s a full queue of 8192 is ~80 ms of backlog; beyond that we drop.
     */
    static final int QUEUE_CAPACITY = 8192;

    public record Config(int httpPort, int controlPort, int n3Port, int n6Port, int workers,
                         String nrfUrl, String nfHost) {

        static Config fromEnv(Map<String, String> env) {
            return new Config(
                    intEnv(env, "UPF_HTTP_PORT", 8084),
                    intEnv(env, "UPF_CONTROL_PORT", 8805),
                    intEnv(env, "UPF_N3_PORT", 2152),
                    intEnv(env, "UPF_N6_PORT", 2153),
                    intEnv(env, "UPF_WORKERS", Runtime.getRuntime().availableProcessors()),
                    blankToNull(env.get("NRF_URL")),
                    env.getOrDefault("NF_HOST", "localhost"));
        }

        private static int intEnv(Map<String, String> env, String name, int def) {
            String v = env.get(name);
            if (v == null || v.isBlank()) return def;
            try {
                return Integer.parseInt(v.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + " must be an integer, got '" + v + "'");
            }
        }

        private static String blankToNull(String s) {
            return s == null || s.isBlank() ? null : s.trim();
        }
    }

    // All components share ONE RuleTable/UpfMetrics/FaultInjector: control writes rules, data plane
    // reads them, HTTP reports metrics. Thread safety lives inside each of those classes.
    final RuleTable rules = new RuleTable();
    final UpfMetrics metrics = new UpfMetrics();
    final FaultInjector faults = new FaultInjector();
    final DataPlane dataPlane;
    final ControlServer control;
    final HttpApi http;
    final NrfRegistrar nrf;

    private UpfMain(Config c) throws IOException {
        if (c.workers() < 1) throw new IllegalArgumentException("UPF_WORKERS must be >= 1");
        dataPlane = new DataPlane(c.n3Port(), c.n6Port(), c.workers(), QUEUE_CAPACITY, rules, metrics, faults);
        control = new ControlServer(c.controlPort(), rules);
        http = new HttpApi(c.httpPort(), rules, metrics, faults);
        nrf = c.nrfUrl() == null ? null : new NrfRegistrar(c.nrfUrl(), c.nfHost(), control.port());
    }

    /** Build and start everything. Throws if a port is already in use. */
    public static UpfMain start(Config c) throws IOException {
        UpfMain upf = new UpfMain(c);
        upf.dataPlane.start();
        upf.control.start();
        upf.http.start();
        if (upf.nrf != null) upf.nrf.start();
        return upf;
    }

    // Actual bound ports (useful when started with port 0 in tests)
    public int httpPort() {
        return http.port();
    }

    public int controlPort() {
        return control.port();
    }

    public int n3Port() {
        return dataPlane.n3Port();
    }

    public int n6Port() {
        return dataPlane.n6Port();
    }

    public UpfMetrics metrics() {
        return metrics;
    }

    @Override
    public void close() {
        if (nrf != null) nrf.close();
        http.close();
        control.close();
        dataPlane.close();
    }

    public static void main(String[] args) throws Exception {
        Config c = Config.fromEnv(System.getenv());
        UpfMain upf = start(c);
        Log.info(String.format("UPF started: http=%d control(tcp)=%d n3(udp)=%d n6(udp)=%d workers=%d nrf=%s nfHost=%s",
                upf.http.port(), upf.control.port(), upf.dataPlane.n3Port(), upf.dataPlane.n6Port(),
                c.workers(), c.nrfUrl() == null ? "disabled" : c.nrfUrl(), c.nfHost()));
        // Runs on Ctrl+C / SIGTERM (docker stop, kubectl delete): close sockets, deregister from NRF.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("UPF shutting down");
            upf.close();
        }, "upf-shutdown"));
        // The receiver threads are non-daemon, so the JVM keeps running after main() returns.
    }
}
