package com.netcore5g.upf;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Hammers the shared structures from many threads at once. A CountDownLatch acts as a
 * starting gun so all threads really run at the same time (maximum contention).
 */
class ConcurrencyTest {

    private static final int THREADS = 16;
    private static final int PER_THREAD = 10_000;

    /** Run `work(threadIndex)` on THREADS threads that all start together; rethrow any failure. */
    private static void race(ThreadBody work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            int idx = t;
            futures.add(pool.submit(() -> {
                go.await();
                work.run(idx);
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
    }

    interface ThreadBody {
        void run(int threadIndex) throws Exception;
    }

    @Test
    void metricsCountersLoseNoUpdates() throws Exception {
        UpfMetrics m = new UpfMetrics();
        race(t -> {
            for (int i = 0; i < PER_THREAD; i++) {
                m.received(100);
                m.sent(10);
                m.dropped();
            }
        });
        long expected = (long) THREADS * PER_THREAD;
        assertEquals(expected, m.packetsIn());
        assertEquals(expected, m.packetsOut());
        assertEquals(expected, m.packetsDropped());
        assertEquals(expected * 100, m.bytesIn.sum());
        assertEquals(expected * 10, m.bytesOut.sum());
    }

    @Test
    void sessionCountersLoseNoUpdates() throws Exception {
        UpfMetrics.SessionCounters c = new UpfMetrics.SessionCounters();
        race(t -> {
            for (int i = 0; i < PER_THREAD; i++) c.ulPackets.increment();
        });
        assertEquals((long) THREADS * PER_THREAD, c.ulPackets.sum());
    }

    @Test
    void concurrentRuleAddsAndLookups() throws Exception {
        RuleTable table = new RuleTable();
        int perThread = 500;
        race(t -> {
            for (int i = 0; i < perThread; i++) {
                long teid = 1 + (long) t * perThread + i;          // unique per thread
                // unique IP too: 500 per thread -> two /24 blocks per thread
                String ip = "10." + (i < 250 ? 45 : 46) + "." + t + "." + (i % 250 + 1);
                table.add(new ForwardingRule("s", teid, teid + 100_000, ip, "127.0.0.1", 40000, "127.0.0.1", 9000));
                assertNotNull(table.byUlTeid(teid));                // reads while others write
                assertNotNull(table.byUeIp(ip));
            }
        });
        assertEquals(THREADS * perThread, table.size());
        // every entry is reachable through both indexes
        for (RuleTable.Entry e : table.entries()) {
            assertSame(e, table.byUeIp(e.ueIpInt()));
        }
    }
}
