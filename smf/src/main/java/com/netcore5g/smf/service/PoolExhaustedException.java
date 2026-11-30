package com.netcore5g.smf.service;

/** No free UE IP left (mapped to 503 Service Unavailable). */
public class PoolExhaustedException extends RuntimeException {
    public PoolExhaustedException(String message) {
        super(message);
    }
}
