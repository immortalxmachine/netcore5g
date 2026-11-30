package com.netcore5g.amf.smf;

/** The SMF's PDU session response, as the AMF sees it (same JSON as docs/CONTRACTS.md). */
public record PduSession(String sessionId, String supi, String ueIp, long ulTeid, long dlTeid,
                         String upfHost, int upfN3Port) {
}
