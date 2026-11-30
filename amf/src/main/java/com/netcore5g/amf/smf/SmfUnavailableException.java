package com.netcore5g.amf.smf;

/** No SMF found, or it returned an error (mapped to 503). */
public class SmfUnavailableException extends RuntimeException {
    public SmfUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
