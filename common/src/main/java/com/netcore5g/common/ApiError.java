package com.netcore5g.common;

/**
 * Uniform JSON error body returned by every NF's global exception handler.
 * Loosely modelled on the 3GPP "ProblemDetails" type (status + title + detail).
 */
public record ApiError(int status, String title, String detail) {
}
