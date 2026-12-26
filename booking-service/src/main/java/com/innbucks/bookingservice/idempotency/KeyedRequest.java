package com.innbucks.bookingservice.idempotency;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Optional;

/**
 * What {@link IdempotencyFilter} and the controllers behind it tell each other
 * about a request with an {@code Idempotency-Key}: the filter knows the key and
 * the booking it made, the controller makes the booking and writes the answer.
 * A null request (a controller called directly) carries no key.
 */
public final class KeyedRequest {

    private static final String MADE = KeyedRequest.class.getName() + ".made";
    private static final String MADE_EARLIER = KeyedRequest.class.getName() + ".madeEarlier";

    private KeyedRequest() {
    }

    /**
     * The confirmation number of the booking an earlier request with this key
     * made. When there is one, answer with that booking and make nothing.
     */
    public static Optional<String> madeEarlier(HttpServletRequest request) {
        return attribute(request, MADE_EARLIER);
    }

    /** This request made the booking: a retry with its key is to get it back. */
    public static void made(HttpServletRequest request, String confirmationNumber) {
        if (request != null) {
            request.setAttribute(MADE, confirmationNumber);
        }
    }

    static Optional<String> madeNow(HttpServletRequest request) {
        return attribute(request, MADE);
    }

    static void setMadeEarlier(HttpServletRequest request, String confirmationNumber) {
        request.setAttribute(MADE_EARLIER, confirmationNumber);
    }

    private static Optional<String> attribute(HttpServletRequest request, String name) {
        return request == null ? Optional.empty() : Optional.ofNullable((String) request.getAttribute(name));
    }
}
