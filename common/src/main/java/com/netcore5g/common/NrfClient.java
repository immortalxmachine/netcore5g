package com.netcore5g.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Client side of the NRF used by AMF and SMF.
 *
 * Responsibilities:
 *  1. register(): PUT our NfProfile to the NRF.
 *  2. heartbeats: a single background thread PATCHes the NRF every 5 s so the NRF
 *     knows we're alive. If the NRF answers 404 (it expired us, or it restarted
 *     and lost its in-memory table) we simply register again.
 *  3. discover(type): ask the NRF for peers of a given type (e.g. AMF asks for SMF).
 *
 * It deliberately never throws on startup if the NRF is down: the heartbeat loop
 * keeps retrying, so NFs can start in any order (important in Docker/K8s).
 */
public class NrfClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(NrfClient.class);
    public static final long HEARTBEAT_SECONDS = 5;

    private final RestClient http;
    private final NfProfile self;
    // One thread is enough: a heartbeat is a tiny request every few seconds.
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "nrf-heartbeat");
                t.setDaemon(true); // don't keep the JVM alive just for heartbeats
                return t;
            });
    private volatile boolean registered = false;

    public NrfClient(String nrfUrl, NfType type, String host, int port) {
        this.http = RestClient.builder().baseUrl(nrfUrl).build();
        this.self = new NfProfile(UUID.randomUUID().toString(), type, host, port);
    }

    public NfProfile self() {
        return self;
    }

    /** Register now (best effort) and start the heartbeat loop. */
    public void start() {
        scheduler.scheduleAtFixedRate(this::tick, 0, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    /** One heartbeat cycle: register if we aren't, otherwise PATCH. */
    void tick() {
        try {
            if (!registered) {
                register();
            } else {
                http.patch().uri("/nnrf-nfm/v1/nf-instances/{id}", self.nfInstanceId())
                        .retrieve().toBodilessEntity();
            }
        } catch (HttpClientErrorException.NotFound e) {
            log.warn("NRF does not know us any more (404), re-registering");
            registered = false;
            safeRegister();
        } catch (Exception e) {
            // NRF down or unreachable: try again next tick.
            registered = false;
            log.warn("NRF unreachable: {}", e.getMessage());
        }
    }

    private void safeRegister() {
        try {
            register();
        } catch (Exception e) {
            log.warn("Re-registration failed: {}", e.getMessage());
        }
    }

    public void register() {
        HttpStatusCode code = http.put().uri("/nnrf-nfm/v1/nf-instances/{id}", self.nfInstanceId())
                .body(self).retrieve().toBodilessEntity().getStatusCode();
        registered = true;
        log.info("Registered with NRF as {} {} ({})", self.nfType(), self.nfInstanceId(), code.value());
    }

    /**
     * Discover all registered NFs of a type. Returns an empty list if the NRF is
     * unreachable so callers can turn that into a clean 503.
     */
    public List<NfProfile> discover(NfType type) {
        try {
            DiscoveryResult r = http.get()
                    .uri(u -> u.path("/nnrf-disc/v1/nf-instances").queryParam("target-nf-type", type).build())
                    .retrieve().body(DiscoveryResult.class);
            return r == null || r.nfInstances() == null ? List.of() : r.nfInstances();
        } catch (Exception e) {
            log.warn("NRF discovery for {} failed: {}", type, e.getMessage());
            return List.of();
        }
    }

    /**
     * Pick one instance at random: the simplest client-side load balancing
     * (if three SMFs are registered, load spreads roughly evenly).
     */
    public Optional<NfProfile> discoverOne(NfType type) {
        List<NfProfile> all = discover(type);
        if (all.isEmpty()) return Optional.empty();
        return Optional.of(all.get(ThreadLocalRandom.current().nextInt(all.size())));
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            http.delete().uri("/nnrf-nfm/v1/nf-instances/{id}", self.nfInstanceId())
                    .retrieve().toBodilessEntity();
        } catch (Exception ignored) {
            // shutting down anyway; the NRF will expire us after 3 missed heartbeats
        }
    }

    /** Body of the discovery response: {"nfInstances":[...]} */
    public record DiscoveryResult(List<NfProfile> nfInstances) {
    }
}
