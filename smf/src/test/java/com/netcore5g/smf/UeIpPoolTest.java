package com.netcore5g.smf;

import com.netcore5g.smf.service.PoolExhaustedException;
import com.netcore5g.smf.service.UeIpPool;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class UeIpPoolTest {

    @Test
    void allocatesSequentiallySkippingNetworkAddress() {
        UeIpPool pool = new UeIpPool("10.45.0.0/16");
        assertEquals("10.45.0.1", pool.allocate());
        assertEquals("10.45.0.2", pool.allocate());
        assertEquals(65534, pool.capacity());
    }

    @Test
    void normalisesHostBitsInCidr() {
        assertEquals("10.45.0.1", new UeIpPool("10.45.7.9/16").allocate());
    }

    @Test
    void exhaustionThrowsAndReleaseMakesRoom() {
        UeIpPool pool = new UeIpPool("192.168.1.0/30"); // only .1 and .2 are usable
        String a = pool.allocate();
        String b = pool.allocate();
        assertEquals(Set.of("192.168.1.1", "192.168.1.2"), Set.of(a, b));
        assertThrows(PoolExhaustedException.class, pool::allocate); // .3 is broadcast, never given out
        pool.release(a);
        assertEquals(a, pool.allocate()); // wraps around and reuses the freed address
        assertEquals(2, pool.inUse());
    }

    @Test
    void releasingUnknownAddressIsIgnored() {
        UeIpPool pool = new UeIpPool("10.0.0.0/24");
        pool.release("8.8.8.8");
        pool.release("10.0.0.0");
        assertEquals(0, pool.inUse());
    }

    @Test
    void rejectsBadCidr() {
        assertThrows(IllegalArgumentException.class, () -> new UeIpPool("10.0.0.0/31"));
        assertThrows(IllegalArgumentException.class, () -> new UeIpPool("10.0.0/24"));
    }

    @Test
    void concurrentAllocationsAreUnique() throws Exception {
        UeIpPool pool = new UeIpPool("10.45.0.0/16");
        Set<String> seen = ConcurrentHashMap.newKeySet();
        ExecutorService ex = Executors.newFixedThreadPool(16);
        for (int i = 0; i < 5000; i++) ex.submit(() -> seen.add(pool.allocate()));
        ex.shutdown();
        assertTrue(ex.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(5000, seen.size());   // no duplicate IPs handed out
        assertEquals(5000, pool.inUse());
    }
}
