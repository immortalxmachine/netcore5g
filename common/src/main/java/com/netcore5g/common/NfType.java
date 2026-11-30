package com.netcore5g.common;

/**
 * The network-function types this simulator knows about.
 * In real 3GPP TS 29.510 the list is much longer (AUSF, UDM, PCF, ...);
 * we only model the four needed for a UE to register and send data.
 */
public enum NfType {
    NRF, // Network Repository Function: the "phone book" of the core
    AMF, // Access and Mobility Function: UE registration / mobility
    SMF, // Session Management Function: PDU sessions, IP allocation
    UPF  // User Plane Function: forwards the actual user packets
}
