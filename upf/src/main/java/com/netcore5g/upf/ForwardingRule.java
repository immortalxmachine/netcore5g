package com.netcore5g.upf;

/**
 * A forwarding rule installed by the SMF over the TCP control channel
 * (a much simplified PFCP PDR + FAR pair). Field names match docs/CONTRACTS.md and the
 * SMF's own ForwardingRule record exactly, because Jackson maps JSON keys to record
 * components by name.
 *
 * Uplink:   GTP-U packet with TEID == ulTeid -> strip header -> send inner packet to dnHost:dnPort
 * Downlink: packet from the DN whose first 4 bytes == ueIp -> add GTP-U(dlTeid) -> send to gnbHost:gnbPort
 */
public record ForwardingRule(String sessionId, long ulTeid, long dlTeid, String ueIp,
                             String gnbHost, int gnbPort, String dnHost, int dnPort) {
}
