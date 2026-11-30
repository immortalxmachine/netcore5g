package com.netcore5g.smf.upf;

/**
 * The forwarding rule the SMF installs on the UPF (a much simplified PFCP
 * PDR + FAR pair). Field names must match docs/CONTRACTS.md exactly, because
 * the UPF parses this JSON on the other end of the TCP socket.
 *
 * Uplink:   packets arriving with ulTeid -> strip GTP-U -> send to dnHost:dnPort
 * Downlink: packets for ueIp from the DN  -> add GTP-U(dlTeid) -> send to gnbHost:gnbPort
 */
public record ForwardingRule(String sessionId, long ulTeid, long dlTeid, String ueIp,
                             String gnbHost, int gnbPort, String dnHost, int dnPort) {
}
