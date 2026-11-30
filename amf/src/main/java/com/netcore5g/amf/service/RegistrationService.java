package com.netcore5g.amf.service;

import com.netcore5g.amf.smf.PduSession;
import com.netcore5g.amf.smf.SmfClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UE registration flow (heavily simplified 3GPP TS 23.502 §4.2.2):
 *   1. UE context DEREGISTERED -> REGISTERING
 *   2. ask the SMF for a PDU session (IP + tunnel)
 *   3. success -> REGISTERED;  failure -> back to DEREGISTERED and report the error
 * Real 5G also authenticates the UE (AUSF/UDM) and does NAS security; we skip that.
 *
 * LOCKING: we lock per UE (synchronized on its UeContext), not one global lock.
 * Registrations of *different* UEs then run fully in parallel, while two duplicate
 * requests for the *same* UE are serialised, so the second one sees REGISTERED and
 * returns the existing session instead of creating a second one.
 * Deadlock-free: a thread only ever holds one UE lock at a time.
 * Trade-off: the SMF HTTP call happens while holding that UE's lock, which is fine
 * because only that one UE waits.
 */
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final Map<String, UeContext> ues = new ConcurrentHashMap<>();
    private final SmfClient smf;

    public RegistrationService(SmfClient smf) {
        this.smf = smf;
    }

    public UeContext.UeView register(String supi, String gnbHost, int gnbPort) {
        // computeIfAbsent is atomic: two threads registering a new SUPI get the same context object
        UeContext ue = ues.computeIfAbsent(supi, UeContext::new);
        synchronized (ue) {
            if (ue.state() == UeState.REGISTERED) {
                log.info("{} already registered, returning existing session", supi);
                return ue.view();                     // idempotent re-registration
            }
            ue.moveTo(UeState.REGISTERING);
            try {
                PduSession s = smf.createSession(supi, gnbHost, gnbPort);
                ue.session(s);
                ue.moveTo(UeState.REGISTERED);
                log.info("{} REGISTERED, ueIp={}", supi, s.ueIp());
                return ue.view();
            } catch (RuntimeException e) {
                ue.moveTo(UeState.DEREGISTERED);      // roll back the state machine
                log.warn("{} registration failed: {}", supi, e.getMessage());
                throw e;
            }
        }
    }

    public UeContext.UeView deregister(String supi) {
        UeContext ue = find(supi);
        synchronized (ue) {
            if (ue.state() == UeState.DEREGISTERED) return ue.view(); // nothing to do
            PduSession s = ue.session();
            ue.moveTo(UeState.DEREGISTERED);
            ue.session(null);
            if (s != null) {
                try {
                    smf.releaseSession(s.sessionId());
                } catch (RuntimeException e) {
                    // UE is gone either way; the SMF will be cleaned up separately
                    log.warn("Could not release session {} for {}: {}", s.sessionId(), supi, e.getMessage());
                }
            }
            log.info("{} DEREGISTERED", supi);
            return ue.view();
        }
    }

    public UeContext find(String supi) {
        return Optional.ofNullable(ues.get(supi)).orElseThrow(() -> new UeNotFoundException(supi));
    }

    public long countIn(UeState state) {
        return ues.values().stream().filter(u -> u.state() == state).count();
    }
}
