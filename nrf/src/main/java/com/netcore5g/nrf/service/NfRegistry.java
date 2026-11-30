package com.netcore5g.nrf.service;

import com.netcore5g.common.NfProfile;
import com.netcore5g.common.NfType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The in-memory NF registry (service layer, no HTTP here).
 *
 * Data structure: ConcurrentHashMap<nfInstanceId, Entry>.
 *  - O(1) average register / heartbeat / deregister by id.
 *  - Discovery by type is an O(n) scan, which is fine for a handful of NFs.
 *    (A real NRF with thousands of NFs would add a second index: type -> set of ids.)
 *
 * Why ConcurrentHashMap? Tomcat serves each HTTP request on its own thread, and the
 * expiry task runs on yet another thread. A plain HashMap modified concurrently can
 * lose entries or throw ConcurrentModificationException while being iterated.
 * ConcurrentHashMap gives thread-safe single-key operations (put/compute/remove)
 * and weakly-consistent iteration (never throws, may miss very recent changes),
 * without one global lock that would serialise every request.
 */
public class NfRegistry {

    private static final Logger log = LoggerFactory.getLogger(NfRegistry.class);

    /** A registered profile plus when we last heard from it. Immutable: we replace, never mutate. */
    public record Entry(NfProfile profile, long lastSeenMs) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final LongSupplier clock;   // injectable so tests can fake time
    private final long expiryMs;

    /**
     * @param clock    source of "now" in ms (System::currentTimeMillis in production)
     * @param expiryMs an NF not heard from for this long is removed
     */
    public NfRegistry(LongSupplier clock, long expiryMs) {
        this.clock = clock;
        this.expiryMs = expiryMs;
    }

    /** @return true if this was a new registration, false if it replaced an existing one */
    public boolean register(NfProfile profile) {
        Entry previous = entries.put(profile.nfInstanceId(), new Entry(profile, clock.getAsLong()));
        log.info("{} {} {} at {}:{}", previous == null ? "Registered" : "Re-registered",
                profile.nfType(), profile.nfInstanceId(), profile.host(), profile.port());
        return previous == null;
    }

    /**
     * Refresh lastSeen. computeIfPresent is atomic for that key, so a heartbeat racing
     * with the expiry task can't resurrect an entry that was just removed.
     *
     * @return false if the id is unknown (caller answers 404 and the NF re-registers)
     */
    public boolean heartbeat(String nfInstanceId) {
        return entries.computeIfPresent(nfInstanceId,
                (id, e) -> new Entry(e.profile(), clock.getAsLong())) != null;
    }

    public boolean deregister(String nfInstanceId) {
        return entries.remove(nfInstanceId) != null;
    }

    /** All live NFs of a type, sorted by id so responses are deterministic. */
    public List<NfProfile> discover(NfType type) {
        return entries.values().stream()
                .map(Entry::profile)
                .filter(p -> p.nfType() == type)
                .sorted(Comparator.comparing(NfProfile::nfInstanceId))
                .toList();
    }

    public int size() {
        return entries.size();
    }

    /**
     * Remove every NF whose last heartbeat is older than expiryMs.
     * Called periodically by HeartbeatExpiryTask.
     * entries.values().removeIf(...) on a ConcurrentHashMap is safe while other
     * threads are registering.
     *
     * @return how many NFs were expired
     */
    public int expireStale() {
        long now = clock.getAsLong();
        int[] removed = {0}; // array so the lambda can modify it
        entries.values().removeIf(e -> {
            boolean stale = now - e.lastSeenMs() > expiryMs;
            if (stale) {
                removed[0]++;
                log.warn("Expired {} {} (no heartbeat for {} ms)",
                        e.profile().nfType(), e.profile().nfInstanceId(), now - e.lastSeenMs());
            }
            return stale;
        });
        return removed[0];
    }
}
