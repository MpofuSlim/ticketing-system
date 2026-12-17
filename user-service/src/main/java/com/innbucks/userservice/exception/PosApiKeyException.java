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
    /** Seconds until the caller may try again, sent as {@code Retry-After}; null for none. */
    private final Long retryAfterSeconds;

    public PosApiKeyException(HttpStatus status, String errorCode, String message) {
        this(status, errorCode, message, null);
    }

    public PosApiKeyException(HttpStatus status, String errorCode, String message, String field) {
        this(status, errorCode, message, field, null);
    }

    private PosApiKeyException(HttpStatus status, String errorCode, String message, String field,
                               Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.field = field;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public String getField() { return field; }
    public Long getRetryAfterSeconds() { return retryAfterSeconds; }

    /**
     * The key used up its exchange budget ({@code pos-keys.exchange-budget.*}, enforce
     * mode only): {@code 429 pos_key_rate_limited}, with {@code Retry-After}.
     */
    public static PosApiKeyException rateLimited(long retryAfterSeconds) {
        return new PosApiKeyException(HttpStatus.TOO_MANY_REQUESTS, "pos_key_rate_limited",
                "This API key has asked for too many tokens. Reuse the token you have until it expires, "
                        + "and try again later.", null, Math.max(1, retryAfterSeconds));
    }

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
