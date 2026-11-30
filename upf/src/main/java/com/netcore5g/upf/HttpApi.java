package com.netcore5g.upf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small HTTP API on port 8084 using the JDK's built-in com.sun.net.httpserver (no Spring, no Tomcat):
 *   GET  /actuator/health  -> {"status":"UP"}          (same path Spring NFs use, for Docker/k8s probes)
 *   GET  /metrics          -> counters JSON (docs/CONTRACTS.md)
 *   POST /fault?type=...   -> inject / clear a fault
 *
 * HttpServer runs handlers on the Executor we give it; a small fixed pool is plenty because
 * these endpoints are scraped once a second at most.
 */
public class HttpApi implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService executor;
    private final ObjectMapper json = new ObjectMapper();
    private final RuleTable rules;
    private final UpfMetrics metrics;
    private final FaultInjector faults;

    public HttpApi(int port, RuleTable rules, UpfMetrics metrics, FaultInjector faults) throws IOException {
        this.rules = rules;
        this.metrics = metrics;
        this.faults = faults;
        this.server = HttpServer.create(new InetSocketAddress(port), 0); // 0 = default accept backlog
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "upf-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.createContext("/actuator/health", ex -> {
            if (!requireMethod(ex, "GET")) return;
            send(ex, 200, Map.of("status", "UP"));
        });
        server.createContext("/metrics", ex -> {
            if (!requireMethod(ex, "GET")) return;
            send(ex, 200, metrics.snapshot(rules));
        });
        server.createContext("/fault", this::handleFault);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handleFault(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "POST")) return;
        Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
        try {
            String type = q.getOrDefault("type", "");
            switch (type) {
                case "drop" -> faults.drop(Double.parseDouble(required(q, "rate")),
                        Long.parseLong(required(q, "durationMs")));
                case "delay" -> faults.delay(Long.parseLong(required(q, "ms")),
                        Long.parseLong(required(q, "durationMs")));
                case "clear" -> faults.clear();
                default -> throw new IllegalArgumentException("type must be drop, delay or clear");
            }
            // NumberFormatException is a subclass of IllegalArgumentException, so bad numbers land below too
        } catch (IllegalArgumentException e) {
            send(ex, 400, Map.of("ok", false, "error", String.valueOf(e.getMessage())));
            return;
        }
        String fault = faults.describe();
        Log.info("fault set: " + fault);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("fault", fault);
        send(ex, 200, body);
    }

    private static String required(Map<String, String> q, String name) {
        String v = q.get(name);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("missing parameter " + name);
        return v;
    }

    /** "a=1&b=2" -> {a=1, b=2}, URL-decoded. */
    static Map<String, String> parseQuery(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isEmpty()) return m;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }

    private boolean requireMethod(HttpExchange ex, String method) throws IOException {
        if (method.equals(ex.getRequestMethod())) return true;
        send(ex, 405, Map.of("ok", false, "error", "use " + method));
        return false;
    }

    private void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {  // closing the body completes the exchange
            os.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);      // 0 = don't wait for in-flight exchanges
        executor.shutdownNow();
    }
}
