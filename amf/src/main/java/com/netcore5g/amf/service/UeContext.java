package com.netcore5g.amf.service;

import com.netcore5g.amf.smf.PduSession;

/**
 * Everything the AMF remembers about one UE.
 * Mutable, so every method is synchronized: the object's own monitor is the
 * per-UE lock (see RegistrationService for why per-UE and not global).
 */
public class UeContext {

    private final String supi;  // SUbscription Permanent Identifier, e.g. imsi-001010000000001
    private UeState state = UeState.DEREGISTERED;
    private PduSession session;

    public UeContext(String supi) {
        this.supi = supi;
    }

    /** Move to a new state, refusing illegal transitions. */
    public synchronized void moveTo(UeState target) {
        if (!state.canMoveTo(target)) {
            throw new IllegalStateException("UE " + supi + ": illegal transition " + state + " -> " + target);
        }
        state = target;
    }

    public synchronized UeState state() {
        return state;
    }

    public synchronized PduSession session() {
        return session;
    }

    public synchronized void session(PduSession s) {
        this.session = s;
    }

    public String supi() {
        return supi;
    }

    /** Immutable snapshot for the JSON response (so we never serialise while another thread mutates). */
    public synchronized UeView view() {
        return new UeView(supi, state, session);
    }

    public record UeView(String supi, UeState state, PduSession session) {
    }
}
