package com.netcore5g.smf.upf;

/**
 * What the SMF needs from a UPF. An interface so the session service can be unit
 * tested with a fake, and so the transport (our TCP protocol today, real PFCP over
 * UDP tomorrow) can change without touching business logic.
 */
public interface UpfControl {

    /** @throws UpfUnavailableException if the UPF can't be reached or rejects the rule */
    void install(ForwardingRule rule);

    void delete(long ulTeid);

    /** Host the gNB should send GTP-U traffic to (returned to the UE/gNB in the session). */
    String upfHost();
}
