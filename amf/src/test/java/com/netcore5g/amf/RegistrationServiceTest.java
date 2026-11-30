package com.netcore5g.amf;

import com.netcore5g.amf.service.RegistrationService;
import com.netcore5g.amf.service.UeContext.UeView;
import com.netcore5g.amf.service.UeState;
import com.netcore5g.amf.smf.PduSession;
import com.netcore5g.amf.smf.SmfClient;
import com.netcore5g.amf.smf.SmfUnavailableException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RegistrationServiceTest {

    /** Fake SMF: counts calls, optionally fails, hands out 10.45.0.N. */
    static class FakeSmf implements SmfClient {
        final AtomicInteger creates = new AtomicInteger();
        final List<String> released = new CopyOnWriteArrayList<>();
        volatile boolean down;

        public PduSession createSession(String supi, String gnbHost, int gnbPort) {
            if (down) throw new SmfUnavailableException("SMF down", null);
            int n = creates.incrementAndGet();
            return new PduSession("sess-" + n, supi, "10.45.0." + n, 4096 + n, 8192 + n, "upf", 2152);
        }

        public void releaseSession(String sessionId) {
            released.add(sessionId);
        }
    }

    private final FakeSmf smf = new FakeSmf();
    private final RegistrationService svc = new RegistrationService(smf);

    @Test
    void registerGetsSessionAndIsIdempotent() {
        UeView v = svc.register("imsi-001", "gnb", 40000);
        assertEquals(UeState.REGISTERED, v.state());
        assertEquals("10.45.0.1", v.session().ueIp());
        UeView again = svc.register("imsi-001", "gnb", 40000);
        assertEquals(v.session(), again.session());
        assertEquals(1, smf.creates.get()); // no second session created
    }

    @Test
    void smfFailureRollsBackToDeregistered() {
        smf.down = true;
        assertThrows(SmfUnavailableException.class, () -> svc.register("imsi-002", "gnb", 40000));
        assertEquals(UeState.DEREGISTERED, svc.find("imsi-002").state());
        smf.down = false;                                   // UE can retry afterwards
        assertEquals(UeState.REGISTERED, svc.register("imsi-002", "gnb", 40000).state());
    }

    @Test
    void deregisterReleasesSession() {
        UeView v = svc.register("imsi-003", "gnb", 40000);
        UeView d = svc.deregister("imsi-003");
        assertEquals(UeState.DEREGISTERED, d.state());
        assertNull(d.session());
        assertEquals(List.of(v.session().sessionId()), smf.released);
    }

    @Test
    void concurrentDuplicateRegistrationsCreateOneSession() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<UeView>> results = new java.util.ArrayList<>();
        for (int i = 0; i < 50; i++) results.add(pool.submit(() -> svc.register("imsi-004", "gnb", 40000)));
        for (Future<UeView> f : results) assertEquals(UeState.REGISTERED, f.get().state());
        pool.shutdown();
        assertEquals(1, smf.creates.get()); // per-UE lock serialised the duplicates
    }

    @Test
    void manyDifferentUesRegisterInParallel() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 200; i++) {
            String supi = "imsi-1" + i;
            pool.submit(() -> svc.register(supi, "gnb", 40000));
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(200, svc.countIn(UeState.REGISTERED));
    }
}
