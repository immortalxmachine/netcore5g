package com.netcore5g.upf;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Registers the UPF with the NRF so the SMF can discover it, then keeps the registration alive.
 *
 *   PUT   {NRF_URL}/nnrf-nfm/v1/nf-instances/{id}  body NfProfile  (register)
 *   PATCH {NRF_URL}/nnrf-nfm/v1/nf-instances/{id}                  (heartbeat every 5 s)
 *   404 on PATCH -> the NRF forgot us (restart / expiry) -> register again with PUT.
 *
 * The NfProfile JSON is built by hand here (a Map) because the UPF deliberately doesn't depend on
 * the Spring-side `common` module. For UPF, "port" is the TCP control port (8805), per the contract.
 *
 * RESILIENCE: the UPF must forward packets even if the NRF is down, so every failure is just a
 * warning and the next tick retries. One single-thread scheduler runs the ticks, so register and
 * heartbeat can never run concurrently, and the `registered` flag needs no locking beyond that.
 */
public class NrfRegistrar implements AutoCloseable {

    private final String nrfUrl;
    private final String instanceUrl;
    private final byte[] profileJson;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "upf-nrf-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private boolean registered;   // only touched by the scheduler thread

    public NrfRegistrar(String nrfUrl, String advertisedHost, int controlPort) {
        this.nrfUrl = nrfUrl.endsWith("/") ? nrfUrl.substring(0, nrfUrl.length() - 1) : nrfUrl;
        String id = UUID.randomUUID().toString();
        this.instanceUrl = this.nrfUrl + "/nnrf-nfm/v1/nf-instances/" + id;
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("nfInstanceId", id);
        profile.put("nfType", "UPF");
        profile.put("host", advertisedHost);
        profile.put("port", controlPort);
        try {
            this.profileJson = new ObjectMapper().writeValueAsBytes(profile);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tick immediately, then every 5 s (fixed DELAY: the next tick starts 5 s after the previous ends). */
    public void start() {
        scheduler.scheduleWithFixedDelay(this::tick, 0, 5, TimeUnit.SECONDS);
    }

    private void tick() {
        try {
            if (!registered) {
                register();
                return;
            }
            HttpResponse<Void> r = http.send(request().method("PATCH", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
            if (r.statusCode() == 404) {
                Log.warn("NRF does not know this UPF any more (404), re-registering");
                registered = false;
                register();
            } else if (r.statusCode() >= 300) {
                Log.warn("NRF heartbeat returned HTTP " + r.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // Catch everything: an exception escaping a scheduled task would cancel all future ticks.
            Log.warn("NRF unreachable at " + nrfUrl + ": " + e);
            registered = false;
        }
    }

    private void register() throws Exception {
        HttpResponse<Void> r = http.send(request()
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(profileJson)).build(),
                HttpResponse.BodyHandlers.discarding());
        if (r.statusCode() == 200 || r.statusCode() == 201) {
            registered = true;
            Log.info("registered with NRF at " + instanceUrl);
        } else {
            Log.warn("NRF registration returned HTTP " + r.statusCode());
        }
    }

    private HttpRequest.Builder request() {
        return HttpRequest.newBuilder(URI.create(instanceUrl)).timeout(Duration.ofSeconds(3));
    }

    /** Stop heartbeats and deregister (best effort, so the SMF stops picking a dead UPF). */
    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            http.send(request().DELETE().build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // shutting down anyway; the NRF will expire us after 15 s without heartbeats
        }
    }
}
