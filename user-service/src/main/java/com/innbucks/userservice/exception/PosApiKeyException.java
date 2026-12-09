package com.innbucks.userservice.exception;

import org.springframework.http.HttpStatus;

/**
 * A refusal on the POS API key surface (V51), carrying a stable {@code errorCode}
 * rendered in {@code data.errorCode}, like {@link OrganizationException}.
 */
public class PosApiKeyException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;
    /** The request field the refusal is about, rendered as {@code data.field}; null for none. */
    private final String field;

    public PosApiKeyException(HttpStatus status, String errorCode, String message) {
        this(status, errorCode, message, null);
    }

    public PosApiKeyException(HttpStatus status, String errorCode, String message, String field) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.field = field;
    }

    public HttpStatus getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public String getField() { return field; }

    /**
     * Unknown key, revoked key, or an address outside the key's allow-list: one
     * answer, so the exchange is never an oracle for which keys exist.
     */
    public static PosApiKeyException rejected() {
        return new PosApiKeyException(HttpStatus.UNAUTHORIZED, "pos_key_rejected", "API key rejected.");
    }

    public static PosApiKeyException badRequest(String errorCode, String message) {
        return new PosApiKeyException(HttpStatus.BAD_REQUEST, errorCode, message);
    }

    public static PosApiKeyException badRequest(String errorCode, String message, String field) {
        return new PosApiKeyException(HttpStatus.BAD_REQUEST, errorCode, message, field);
    }
}
