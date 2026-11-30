package com.netcore5g.smf;

import com.netcore5g.smf.service.*;
import com.netcore5g.smf.upf.ForwardingRule;
import com.netcore5g.smf.upf.UpfControl;
import com.netcore5g.smf.upf.UpfUnavailableException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SessionServiceTest {

    /** Hand-written fake: records rules, can be told to fail. */
    static class FakeUpf implements UpfControl {
        final List<ForwardingRule> installed = new ArrayList<>();
        final List<Long> deleted = new ArrayList<>();
        boolean down = false;

        public void install(ForwardingRule r) {
            if (down) throw new UpfUnavailableException("down", null);
            installed.add(r);
        }

        public void delete(long ulTeid) {
            deleted.add(ulTeid);
        }

        public String upfHost() {
            return "upf";
        }
    }

    private final FakeUpf upf = new FakeUpf();
    private final UeIpPool pool = new UeIpPool("10.45.0.0/24");
    private final SessionService svc = new SessionService(pool, new TeidAllocator(), upf, 2152, "dn", 9000);

    @Test
    void createInstallsRuleWithDistinctTeids() {
        PduSession s = svc.create("imsi-1", "gnb", 40000);
        assertEquals("10.45.0.1", s.ueIp());
        assertNotEquals(s.ulTeid(), s.dlTeid());
        assertEquals("upf", s.upfHost());
        ForwardingRule r = upf.installed.get(0);
        assertEquals(s.ulTeid(), r.ulTeid());
        assertEquals("gnb", r.gnbHost());
        assertEquals("dn", r.dnHost());
    }

    @Test
    void upfFailureReleasesTheIp() {
        upf.down = true;
        assertThrows(UpfUnavailableException.class, () -> svc.create("imsi-1", "gnb", 40000));
        assertEquals(0, pool.inUse()); // compensation worked: no leaked address
    }

    @Test
    void releaseDeletesRuleAndFreesIp() {
        PduSession s = svc.create("imsi-1", "gnb", 40000);
        assertTrue(svc.release(s.sessionId()));
        assertEquals(List.of(s.ulTeid()), upf.deleted);
        assertEquals(0, pool.inUse());
        assertFalse(svc.release(s.sessionId())); // second release is a no-op
    }
}
