package com.netcore5g.amf.smf;

/** What the AMF needs from an SMF. An interface so tests can plug in a fake. */
public interface SmfClient {

    /** @throws SmfUnavailableException if no SMF can be found or it fails */
    PduSession createSession(String supi, String gnbHost, int gnbPort);

    void releaseSession(String sessionId);
}
