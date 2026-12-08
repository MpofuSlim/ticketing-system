package com.innbucks.bookingservice.security;

import java.util.UUID;

/**
 * Shape of {@code Authentication.getDetails()} for JWT-authenticated requests
 * — read by controllers + interceptors to grab JWT claims without re-parsing
 * the token.
 *
 * <p>{@code userUuid} / {@code organizerUuid} are nullable: tokens minted
 * before user-service's V20 don't carry the claims. Consumers branch on
 * null to fall back to the legacy email-based code path.
 *
 * <p>{@code firstName} / {@code lastName} are nullable too: emitted only for
 * CUSTOMER and EVENT_ORGANIZER tokens (see user-service JwtUtil).
 * The scan boundary uses them to render a human display name on the rejection
 * toast; consumers fall back to {@code email} when absent.
 *
 * <p>{@code phoneNumber} is what the token says; it is the caller's OWN number
 * only when {@code phoneProof} is true. Read {@link #provenPhone} wherever the
 * number decides what the caller may see or do (TIC-174).
 */
public record JwtAuthDetails(
        String email,
        String phoneNumber,
        UUID userUuid,
        UUID organizerUuid,
        String firstName,
        String lastName,
        boolean phoneProof
) {

    /** The pre-TIC-174 shape: no phone proof, so {@link #provenPhone} is null. */
    public JwtAuthDetails(String email, String phoneNumber, UUID userUuid, UUID organizerUuid,
                          String firstName, String lastName) {
        this(email, phoneNumber, userUuid, organizerUuid, firstName, lastName, false);
    }

    /**
     * The session's phone when a phone proved it ({@code phoneProof: true},
     * the Super app and the gate sign-in), else null (TIC-174). A Foundry
     * password session carries whatever number its account registered with,
     * never proven, so it must never be read as the caller's own.
     */
    public String provenPhone() {
        return phoneProof ? phoneNumber : null;
    }
}
