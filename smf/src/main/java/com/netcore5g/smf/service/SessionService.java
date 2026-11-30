package com.netcore5g.smf.service;

import com.netcore5g.smf.upf.ForwardingRule;
import com.netcore5g.smf.upf.UpfControl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Business logic of PDU session establishment / release.
 *
 * create(): 1) allocate a UE IP  2) allocate UL + DL TEIDs  3) install the rule on the UPF
 *           4) remember the session.
 * If step 3 fails we give the IP back (compensation), so a flaky UPF can't leak the pool.
 */
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final UeIpPool ipPool;
    private final TeidAllocator teids;
    private final UpfControl upf;
    private final int upfN3Port;
    private final String dnHost;
    private final int dnPort;
    private final Map<String, PduSession> sessions = new ConcurrentHashMap<>();

    public SessionService(UeIpPool ipPool, TeidAllocator teids, UpfControl upf,
                          int upfN3Port, String dnHost, int dnPort) {
        this.ipPool = ipPool;
        this.teids = teids;
        this.upf = upf;
        this.upfN3Port = upfN3Port;
        this.dnHost = dnHost;
        this.dnPort = dnPort;
    }

    public PduSession create(String supi, String gnbHost, int gnbPort) {
        String ueIp = ipPool.allocate();                 // may throw PoolExhaustedException -> 503
        long ulTeid = teids.next();
        long dlTeid = teids.next();
        String sessionId = UUID.randomUUID().toString();
        ForwardingRule rule = new ForwardingRule(sessionId, ulTeid, dlTeid, ueIp, gnbHost, gnbPort, dnHost, dnPort);
        try {
            upf.install(rule);
        } catch (RuntimeException e) {
            ipPool.release(ueIp);                        // compensate: don't leak the address
            throw e;
        }
        PduSession s = new PduSession(sessionId, supi, ueIp, ulTeid, dlTeid, upf.upfHost(), upfN3Port);
        sessions.put(sessionId, s);
        log.info("PDU session {} for {}: ueIp={} ulTeid={} dlTeid={}", sessionId, supi, ueIp, ulTeid, dlTeid);
        return s;
    }

    /** @return false if no such session */
    public boolean release(String sessionId) {
        PduSession s = sessions.remove(sessionId);       // remove first: a second DELETE is a no-op
        if (s == null) return false;
        try {
            upf.delete(s.ulTeid());
        } finally {
            ipPool.release(s.ueIp());                    // always free the IP, even if the UPF is down
        }
        log.info("Released PDU session {} ({})", sessionId, s.ueIp());
        return true;
    }

    public Optional<PduSession> get(String sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    public Collection<PduSession> all() {
        return sessions.values();
    }
}
