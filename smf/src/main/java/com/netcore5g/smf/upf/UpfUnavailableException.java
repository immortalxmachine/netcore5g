package com.netcore5g.smf.upf;

/** UPF unreachable or it refused the command (mapped to 503). */
public class UpfUnavailableException extends RuntimeException {
    public UpfUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
