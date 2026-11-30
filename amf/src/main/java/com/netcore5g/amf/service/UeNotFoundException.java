package com.netcore5g.amf.service;

public class UeNotFoundException extends RuntimeException {
    public UeNotFoundException(String supi) {
        super("Unknown UE: " + supi);
    }
}
