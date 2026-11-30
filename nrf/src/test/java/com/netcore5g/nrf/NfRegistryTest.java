package com.netcore5g.nrf;

import com.netcore5g.common.NfProfile;
import com.netcore5g.common.NfType;
import com.netcore5g.nrf.service.NfRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Pure unit tests: no Spring, and a fake clock so we don't sleep 15 s. */
class NfRegistryTest {

    private final AtomicLong now = new AtomicLong(0);
    private NfRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new NfRegistry(now::get, 15_000); // 3 missed heartbeats x 5 s
    }

    private static NfProfile smf(String id) {
        return new NfProfile(id, NfType.SMF, "smf", 8083);
    }

    @Test
    void registerThenDiscoverByType() {
        assertTrue(registry.register(smf("s1")));
        registry.register(new NfProfile("a1", NfType.AMF, "amf", 8082));
        assertEquals(List.of(smf("s1")), registry.discover(NfType.SMF));
        assertTrue(registry.discover(NfType.UPF).isEmpty());
    }

    @Test
    void reRegisterReplacesInsteadOfDuplicating() {
        assertTrue(registry.register(smf("s1")));
        assertFalse(registry.register(smf("s1")));
        assertEquals(1, registry.size());
    }

    @Test
    void nfThatMissesThreeHeartbeatsExpires() {
        registry.register(smf("s1"));
        now.set(15_000);                      // exactly at the limit: still alive
        assertEquals(0, registry.expireStale());
        now.set(15_001);                      // just past 3 x 5 s
        assertEquals(1, registry.expireStale());
        assertTrue(registry.discover(NfType.SMF).isEmpty());
    }

    @Test
    void heartbeatKeepsNfAlive() {
        registry.register(smf("s1"));
        for (int t = 5_000; t <= 60_000; t += 5_000) { // heartbeat every 5 s for a minute
            now.set(t);
            assertTrue(registry.heartbeat("s1"));
            registry.expireStale();
        }
        assertEquals(1, registry.size());
    }

    @Test
    void heartbeatForUnknownNfReturnsFalse() {
        assertFalse(registry.heartbeat("nope"));
    }

    @Test
    void deregisterRemoves() {
        registry.register(smf("s1"));
        assertTrue(registry.deregister("s1"));
        assertFalse(registry.deregister("s1"));
    }

    @Test
    void concurrentRegistrationsAreNotLost() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 1000; i++) {
            String id = "smf-" + i;
            pool.submit(() -> registry.register(smf(id)));
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(1000, registry.discover(NfType.SMF).size());
    }
}
