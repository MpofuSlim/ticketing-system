package innbucks.paymentservice.security;

import io.jsonwebtoken.Claims;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;

/**
 * Whether a session PROVED the phone it names (bot-abuse review, 2026-12-16).
 *
 * <p>{@link JwtFilter} makes the request principal the token's
 * {@code phoneNumber} claim, and user-service puts a phone on almost every
 * token, most of them only ever typed: a SHOP_ADMIN or MERCHANT_ADMIN types it
 * when creating shop staff, {@code /auth/register} takes it as typed, an admin
 * can set an account's roles to {@code [CUSTOMER]}, and a customer account can
 * sign in with a password set through an email reset. Such a phone is not the
 * caller's own, so it must never decide whose points or money a request
 * spends. An endpoint that does so reads {@link #provenPhone(Authentication)},
 * never {@code getName()}, and refuses null with 403 {@value #ERROR_CODE}.
 *
 * <p>A phone is proven in exactly two token shapes ({@link Via}), each minted
 * only after the phone itself was proved:
 * <ul>
 *   <li><b>roles exactly {@code {CUSTOMER}} and {@code phoneProof: true}</b>:
 *       the Super app's {@code /auth/exchange} session, kept across refreshes
 *       (user-service FC-90, {@code JwtUtil.PHONE_PROOF_CLAIM}). A gate sign-in
 *       carries {@code phoneProof} too, but its only role is
 *       {@code GATE_SCANNER}: it scans, nothing else. Signed out through the
 *       fleet's token version, which {@link JwtFilter} already checks;</li>
 *   <li><b>roles empty and the {@code services} marker {@code loyalty-otp} or
 *       {@code loyalty-session}</b>: the phone-scoped tokens user-service mints
 *       after an SMS code ({@code LoyaltySessionTokenIssuer}) and loyalty-service
 *       mints after the customer's own InnBucks proof. The same rule loyalty's
 *       {@code JwtFilter} grants {@code ROLE_CUSTOMER} on. They carry no
 *       {@code userUuid}: loyalty signs them out with a per-phone cutoff, which
 *       {@link #provenPhone} reads ({@link LoyaltySessionRevocations}).</li>
 * </ul>
 * Everything else is unproven: a token mixing CUSTOMER with any other role, a
 * role this class does not know (set equality, never a deny-list, so a role
 * invented later fails closed) and a claim of an unexpected type. Only the
 * {@code roles} claim is read, so nothing that describes the token rather than
 * a role (its services, tier, verified flag) can count as one; null and blank
 * entries are ignored, as user-service's mint drops them.
 *
 * <p>{@link JwtFilter} records this as the authentication's details
 * ({@link #of}), from the claims it already verified, with no I/O. The loyalty
 * sign-out is read only when an endpoint asks {@link #provenPhone}, so only the
 * endpoints that need the proof pay that Redis read. Anything without these
 * details is unproven.
 */
public final class PhoneProof {

    /** The {@code data.errorCode} of a refusal. */
    public static final String ERROR_CODE = "PHONE_NOT_PROVEN";

    /** user-service's {@code JwtUtil.PHONE_PROOF_CLAIM}. */
    static final String PHONE_PROOF_CLAIM = "phoneProof";

    /** user-service's {@code LoyaltySessionTokenIssuer.LOYALTY_OTP_SCOPE}. */
    static final String LOYALTY_OTP_SCOPE = "loyalty-otp";

    /** loyalty-service's {@code LoyaltySessionIssuer.LOYALTY_SESSION_SCOPE}. */
    static final String LOYALTY_SESSION_SCOPE = "loyalty-session";

    private static final Set<String> CUSTOMER_ONLY = Set.of("CUSTOMER");

    /** How a token proved its phone, if it did. */
    public enum Via {
        /** It did not: the token only names the phone. */
        NONE,
        /** Roles exactly {@code {CUSTOMER}} and {@code phoneProof: true}. */
        CUSTOMER_SESSION,
        /** Roles empty and the {@code loyalty-otp} / {@code loyalty-session} marker. */
        LOYALTY_SESSION
    }

    private final Via via;
    private final Instant issuedAt;
    private final LoyaltySessionRevocations revocations;

    /**
     * @param issuedAt    the token's {@code iat}, null when it has none
     * @param revocations loyalty's sign-out reader; read for a
     *                    {@link Via#LOYALTY_SESSION} only, which without one is
     *                    never proven (fail closed: nothing could check it)
     */
    public PhoneProof(Via via, Instant issuedAt, LoyaltySessionRevocations revocations) {
        this.via = via == null ? Via.NONE : via;
        this.issuedAt = issuedAt;
        this.revocations = revocations;
    }

    /** What {@link JwtFilter} records for a verified token's claims. No I/O. */
    public static PhoneProof of(Claims claims, LoyaltySessionRevocations revocations) {
        Via via = via(claims);
        Date iat = claims == null ? null : claims.getIssuedAt();
        return new PhoneProof(via, iat == null ? null : iat.toInstant(),
                via == Via.LOYALTY_SESSION ? revocations : null);
    }

    /**
     * The session's phone when the session proved it and, for a loyalty
     * session, loyalty has not signed that phone out since the token was
     * issued; else null: no authentication, details that are not a
     * {@link PhoneProof}, an unproven or signed-out session, or a blank name.
     * For a loyalty session this reads Redis once per call (failing open when
     * it cannot answer), so ask once per request.
     */
    public static String provenPhone(Authentication authentication) {
        if (authentication == null || !(authentication.getDetails() instanceof PhoneProof proof)) {
            return null;
        }
        String phone = authentication.getName();
        if (phone == null || phone.isBlank()) {
            return null;
        }
        return proof.stillProves(phone) ? phone : null;
    }

    private boolean stillProves(String phone) {
        return switch (via) {
            case NONE -> false;
            case CUSTOMER_SESSION -> true;
            case LOYALTY_SESSION -> revocations != null && !revocations.isRevoked(phone, issuedAt);
        };
    }

    public Via via() {
        return via;
    }

    /** The token's {@code iat}, null when it has none. */
    public Instant issuedAt() {
        return issuedAt;
    }

    @Override
    public String toString() {
        return "PhoneProof[via=" + via + ", issuedAt=" + issuedAt + "]";
    }

    /** The rule: which shape, if any, proved the token's phone. */
    static Via via(Claims claims) {
        if (claims == null) {
            return Via.NONE;
        }
        Set<String> roles = names(claims.get("roles"));
        if (roles == null) {
            return Via.NONE;
        }
        if (roles.equals(CUSTOMER_ONLY)) {
            return isTrue(claims.get(PHONE_PROOF_CLAIM)) ? Via.CUSTOMER_SESSION : Via.NONE;
        }
        if (roles.isEmpty()) {
            Set<String> services = names(claims.get("services"));
            return services != null
                    && (services.contains(LOYALTY_OTP_SCOPE) || services.contains(LOYALTY_SESSION_SCOPE))
                    ? Via.LOYALTY_SESSION : Via.NONE;
        }
        return Via.NONE;
    }

    /** The non-blank entries of a list claim; empty when absent; null when the claim is not a list. */
    private static Set<String> names(Object claim) {
        if (claim == null) {
            return Set.of();
        }
        if (!(claim instanceof Collection<?> entries)) {
            return null;
        }
        Set<String> names = new HashSet<>();
        for (Object entry : entries) {
            if (entry != null && !entry.toString().isBlank()) {
                names.add(entry.toString());
            }
        }
        return names;
    }

    /** A JSON {@code true}, never the string {@code "true"}. */
    private static boolean isTrue(Object claim) {
        return Boolean.TRUE.equals(claim);
    }
}
