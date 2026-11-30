package com.netcore5g.nrf.api;

/** Thrown when a heartbeat arrives for an NF the registry doesn't know (mapped to 404). */
public class NfNotFoundException extends RuntimeException {
    public NfNotFoundException(String nfInstanceId) {
        super("NF instance not registered: " + nfInstanceId);
    }
}
