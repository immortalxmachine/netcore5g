package com.netcore5g.nrf.api;

import com.netcore5g.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * One place that turns exceptions into JSON error responses, so controllers stay
 * free of try/catch and every error has the same shape (ApiError).
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(NfNotFoundException.class)
    public ResponseEntity<ApiError> notFound(NfNotFoundException e) {
        return error(HttpStatus.NOT_FOUND, e.getMessage());
    }

    // bad body, unparsable JSON, or e.g. target-nf-type=FOO (not an NfType)
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> badRequest(Exception e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static ResponseEntity<ApiError> error(HttpStatus status, String detail) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), status.getReasonPhrase(), detail));
    }
}
