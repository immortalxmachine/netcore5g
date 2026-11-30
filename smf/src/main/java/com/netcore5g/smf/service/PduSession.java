package com.netcore5g.smf.service;

/**
 * A PDU (Protocol Data Unit) session = the UE's "data connection": an IP address
 * plus the GTP-U tunnel ids used to carry its packets between gNB and UPF.
 * Also the JSON body returned to the AMF (see docs/CONTRACTS.md).
 */
public record PduSession(String sessionId, String supi, String ueIp, long ulTeid, long dlTeid,
                         String upfHost, int upfN3Port) {
}
