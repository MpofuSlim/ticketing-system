package com.innbucks.userservice.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * FC-90: what a session proved by a phone alone may not reach in user-service.
 *
 * <p>The Super app's session ({@code /auth/exchange}) and a gate sign-in prove
 * that someone holds a phone, and nothing more: no password, no second factor.
 * Their tokens are narrowed at the mint (CUSTOMER only, no organization claims),
 * but they still carry the account's {@code userUuid}, and the business surfaces
 * below identify the caller by that alone and read authority from the live
 * {@code organization_members} row. So a stolen Super app session could add an
 * attacker's own Foundry account as ADMIN or OWNER of the owner's business.
 *
 * <p>A token minted for such a session carries {@code phoneProof: true}
 * ({@link JwtUtil#PHONE_PROOF_CLAIM}); {@link JwtFilter} answers 403
 * {@code phone_session_not_allowed} on these paths before anything else runs.
 * Business administration happens in the Foundry portal, behind a password and
 * 2FA. The Super app called none of these (staging logs, 2026-12-08).
 */
public final class PhoneProofSession {

    static final String ORGANIZATIONS = "/organizations";
    static final String SERVICE_REQUESTS = "/users/me/service-requests";

    private PhoneProofSession() {
    }

    /** The business surfaces, matched on the DECODED servlet path, the way MVC routes it. */
    public static boolean isBusinessPath(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path == null || path.isEmpty()) {
            path = request.getRequestURI();
        }
        if (path == null) {
            return false;
        }
        String p = path.replaceAll("/{2,}", "/");
        return under(p, ORGANIZATIONS) || under(p, SERVICE_REQUESTS);
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
