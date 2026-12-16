package innbucks.paymentservice.security;

import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * loyalty-service's phone sign-out, read side (bot-abuse review, 2026-12-16).
 *
 * <p>The phone-scoped loyalty tokens ({@code loyalty-otp} from user-service,
 * {@code loyalty-session} from loyalty-service) live 12 hours and carry no
 * {@code userUuid}, so the fleet's {@link TokenVersionStore} never reaches them.
 * loyalty ends them when it signs a phone out everywhere (logout, the support
 * sign-out): its {@code PhoneSessionRevocations} writes, for the phone, the
 * second after which such a token must have been issued, and refuses an older
 * one (InnRewards, "Security hardening batch (2026-12-09)", item 2). Without
 * this read, a token loyalty had signed out still spent the phone's points
 * through {@code POST /payments/shop-checkout} until it expired.
 *
 * <p>The same contract, byte for byte (keep it in lock-step with loyalty's
 * {@code PhoneSessionRevocations}):
 * <ul>
 *   <li><b>key</b> {@value #PREFIX} + lower-case hex SHA-256 of the phone,
 *       trimmed, as UTF-8 (never the phone itself);</li>
 *   <li><b>value</b> the cutoff in epoch seconds: the sign-out's second plus
 *       one, so a token issued in the same second is refused too;</li>
 *   <li><b>revoked</b> when the token's {@code iat} is before the cutoff, or it
 *       has no {@code iat} while a cutoff exists (it cannot be dated);</li>
 *   <li><b>fails OPEN</b>: no key, an unreadable value or a Redis error is "no
 *       cutoff" and the token's own 12-hour TTL is the bound, as for
 *       {@link TokenVersionStore}. Counted on
 *       {@code payment.loyalty_session_revocation{outcome=unavailable}}.</li>
 * </ul>
 * <b>Never writes the key</b>: only loyalty signs a phone out, with its TTL in
 * the same call (the cell's Redis runs {@code noeviction}).
 *
 * <p>Asked lazily, through {@link PhoneProof#provenPhone}, and only for a
 * token proven by the loyalty marker: every other request pays nothing.
 */
@Component
@Slf4j
public class LoyaltySessionRevocations {

    /** loyalty-service's {@code PhoneSessionRevocations.PREFIX}. */
    static final String PREFIX = "loyalty:session:revoked-before:";

    private final StringRedisTemplate redis;
    private final PaymentMetrics metrics;

    public LoyaltySessionRevocations(StringRedisTemplate redis, PaymentMetrics metrics) {
        this.redis = redis;
        this.metrics = metrics;
    }

    /**
     * True when loyalty signed {@code phone} out after a token of it issued at
     * {@code issuedAt} (null: the token has no {@code iat}). False when there is
     * no cutoff, and when Redis cannot answer. Never throws.
     */
    public boolean isRevoked(String phone, Instant issuedAt) {
        if (phone == null || phone.isBlank()) {
            return false;
        }
        String raw;
        try {
            raw = redis.opsForValue().get(key(phone));
        } catch (RuntimeException e) {
            metrics.incLoyaltySessionRevocation("unavailable");
            log.warn("Loyalty sign-out lookup failed for phone {}; allowing the token through (its TTL is the "
                    + "bound): {}", MsisdnMasking.mask(phone), e.toString());
            return false;
        }
        if (raw == null || raw.isBlank()) {
            return false;
        }
        long cutoff;
        try {
            cutoff = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            metrics.incLoyaltySessionRevocation("unavailable");
            log.warn("Loyalty sign-out cutoff for phone {} is not a number; allowing the token through",
                    MsisdnMasking.mask(phone));
            return false;
        }
        boolean revoked = issuedAt == null || issuedAt.getEpochSecond() < cutoff;
        if (revoked) {
            metrics.incLoyaltySessionRevocation("revoked");
        }
        return revoked;
    }

    /** loyalty-service's {@code PhoneSessionRevocations.key}, byte for byte. */
    static String key(String phone) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(phone.trim().getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
