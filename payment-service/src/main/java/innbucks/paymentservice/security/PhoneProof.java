package innbucks.paymentservice.security;

import io.jsonwebtoken.Claims;
import org.springframework.security.core.Authentication;

/**
 * Whether the session's phone was PROVED by a phone (TIC-186, TIC-174's rule).
 *
 * <p>user-service puts {@code users.phone_number} on every token, Foundry
 * password sign-ins included, and business registration stores a phone nobody
 * proved. Only the Super app's {@code /auth/exchange} and the gate sign-in
 * prove one, and they mark it {@code phoneProof: true} (kept on refresh). A
 * payment path that spends what the phone holds (loyalty points) reads this,
 * never the bare {@code phoneNumber} claim.
 *
 * <p>{@link JwtFilter} sets {@link #PROVEN} as the authentication's details
 * for a phone-proof session; anything else is not proven.
 */
public enum PhoneProof {
    PROVEN;

    public static final String CLAIM = "phoneProof";

    static boolean in(Claims claims) {
        return claims != null && Boolean.TRUE.equals(claims.get(CLAIM));
    }

    public static boolean of(Authentication authentication) {
        return authentication != null && authentication.getDetails() == PROVEN;
    }
}
