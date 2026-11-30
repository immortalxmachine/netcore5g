package com.netcore5g.smf.api;

public class SessionNotFoundException extends RuntimeException {
    public SessionNotFoundException(String id) {
        super("PDU session not found: " + id);
    }
}
