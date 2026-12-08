package com.innbucks.userservice.exception;

import org.springframework.http.HttpStatus;

/**
 * Refusals of the support portal's token exchange (TIC-158). Rendered like
 * {@link PosApiKeyException}: {@code data.errorCode}, {@code no-store}.
 *
 * <p>Every refusal of the key, the address or the agent note is ONE opaque
 * {@code 401 support_portal_rejected}; which check failed is logged and
 * counted, never returned, so the endpoint is no oracle for which secret was
 * wrong.
 */
public class SupportPortalException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    public SupportPortalException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus getStatus() { return status; }
    public String getErrorCode() { return errorCode; }

    public static SupportPortalException rejected() {
        return new SupportPortalException(HttpStatus.UNAUTHORIZED, "support_portal_rejected",
                "Support portal sign-in rejected.");
    }

    public static SupportPortalException notFound() {
        return new SupportPortalException(HttpStatus.NOT_FOUND, "not_found", "Not found.");
    }

    public static SupportPortalException unconfigured() {
        return new SupportPortalException(HttpStatus.SERVICE_UNAVAILABLE, "support_portal_unconfigured",
                "Support portal sign-in is not set up on this server yet.");
    }

    public static SupportPortalException unavailable() {
        return new SupportPortalException(HttpStatus.SERVICE_UNAVAILABLE, "support_portal_unavailable",
                "Support portal sign-in is temporarily unavailable. Please try again.");
    }

    public static SupportPortalException dailyLimit() {
        return new SupportPortalException(HttpStatus.TOO_MANY_REQUESTS, "support_portal_daily_limit",
                "The support portal has reached today's sign-in limit. Contact InnBucks.");
    }
}
