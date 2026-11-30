package com.netcore5g.trafficgen;

/**
 * One simulated UE's tunnel: what the gNB needs to send uplink and recognise downlink.
 *
 * @param id        supi (amf mode) or a generated label (direct mode)
 * @param sessionId PDU session id (amf mode) / generated (direct mode)
 * @param ueIp      the UE's IPv4 address as an int (first 4 bytes of every inner packet)
 * @param upfHost   where to send GTP-U uplink
 * @param upfN3Port UPF GTP-U port
 */
public record UeSession(String id, String sessionId, long ulTeid, long dlTeid, int ueIp,
                        String upfHost, int upfN3Port) {
}
