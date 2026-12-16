package innbucks.paymentservice.security;

import innbucks.paymentservice.config.PaymentMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The read side of loyalty's phone sign-out ({@link LoyaltySessionRevocations}):
 * the key loyalty writes, byte for byte, the cutoff compared with the token's
 * {@code iat} exactly as loyalty's {@code PhoneSessionRevocations.isRevoked}
 * compares it, failing open when Redis cannot answer, and never writing. The
 * {@link StringRedisTemplate} is mocked, like {@code TokenVersionStoreTest}.
 */
class LoyaltySessionRevocationsTest {

    private static final String PHONE = "+263772000003";
    /** {@code printf '%s' '+263772000003' | sha256sum}: loyalty's key for this phone. */
    private static final String KEY =
            "loyalty:session:revoked-before:a5fe9f96cd73db7cda435c9e94a6c780a5bc563e0615243be0a00992b43670b1";

    /** A sign-out at 12:00:00.400 writes 12:00:01 (its second plus one), as loyalty's revokeNow does. */
    private static final Instant SIGNED_OUT_AT = Instant.ofEpochSecond(1_800_000_000L, 400_000_000);
    private static final long CUTOFF = SIGNED_OUT_AT.getEpochSecond() + 1;

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private MeterRegistry registry;
    private LoyaltySessionRevocations revocations;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        registry = new SimpleMeterRegistry();
        revocations = new LoyaltySessionRevocations(redis, new PaymentMetrics(registry));
    }

    private void signedOut() {
        when(values.get(KEY)).thenReturn(Long.toString(CUTOFF));
    }

    private double counted(String outcome) {
        Counter c = registry.find("payment.loyalty_session_revocation").tag("outcome", outcome).counter();
        assertThat(c).as("payment.loyalty_session_revocation{outcome=%s} is registered", outcome).isNotNull();
        return c.count();
    }

    @Test
    void theKey_isLoyaltysByteForByte_aHashOfTheTrimmedPhone_neverThePhone() {
        assertThat(LoyaltySessionRevocations.key(PHONE)).isEqualTo(KEY);
        assertThat(LoyaltySessionRevocations.key(" " + PHONE + "\n")).isEqualTo(KEY);
        assertThat(KEY).doesNotContain("263772000003");
    }

    @Test
    void aTokenIssuedBeforeTheSignOut_isRevoked() {
        signedOut();

        assertThat(revocations.isRevoked(PHONE, SIGNED_OUT_AT.minusSeconds(60))).isTrue();
        assertThat(counted("revoked")).isEqualTo(1);
        verify(values).get(KEY);
    }

    @Test
    void aTokenIssuedInTheSameSecondAsTheSignOut_isRevoked_neverTheOtherWayRound() {
        signedOut();

        // iat has one-second resolution: 12:00:00 may predate a sign-out at 12:00:00.400.
        assertThat(revocations.isRevoked(PHONE, Instant.ofEpochSecond(SIGNED_OUT_AT.getEpochSecond()))).isTrue();
        // The next second is after it.
        assertThat(revocations.isRevoked(PHONE, Instant.ofEpochSecond(CUTOFF))).isFalse();
        assertThat(revocations.isRevoked(PHONE, SIGNED_OUT_AT.plusSeconds(60))).isFalse();
        assertThat(counted("revoked")).isEqualTo(1);
    }

    @Test
    void aTokenWithNoIat_cannotBeDated_andIsRevokedUnderACutoff_butNotWithoutOne() {
        assertThat(revocations.isRevoked(PHONE, null)).as("no cutoff for the phone").isFalse();

        signedOut();
        assertThat(revocations.isRevoked(PHONE, null)).isTrue();
    }

    @Test
    void aPhoneLoyaltyNeverSignedOut_isNotRevoked_andNothingIsCounted() {
        when(values.get(anyString())).thenReturn(null);

        assertThat(revocations.isRevoked(PHONE, SIGNED_OUT_AT.minusSeconds(60))).isFalse();
        assertThat(counted("revoked")).isZero();
        assertThat(counted("unavailable")).isZero();
    }

    @Test
    void redisDown_failsOpen_andIsCounted() {
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(revocations.isRevoked(PHONE, SIGNED_OUT_AT.minusSeconds(60)))
                .as("allowed: the token's 12-hour TTL is the bound").isFalse();
        assertThat(counted("unavailable")).isEqualTo(1);
        assertThat(counted("revoked")).isZero();
    }

    @Test
    void anUnreadableCutoff_failsOpen_andIsCounted() {
        when(values.get(KEY)).thenReturn("not-a-number");

        assertThat(revocations.isRevoked(PHONE, SIGNED_OUT_AT.minusSeconds(60))).isFalse();
        assertThat(counted("unavailable")).isEqualTo(1);
    }

    @Test
    void aBlankPhone_isNeverLookedUp() {
        assertThat(revocations.isRevoked(null, SIGNED_OUT_AT)).isFalse();
        assertThat(revocations.isRevoked("  ", SIGNED_OUT_AT)).isFalse();
        verify(redis, never()).opsForValue();
    }

    @Test
    void itNeverWritesTheKey() {
        signedOut();

        revocations.isRevoked(PHONE, SIGNED_OUT_AT.minusSeconds(60));
        revocations.isRevoked(PHONE, SIGNED_OUT_AT.plusSeconds(60));

        verify(values, org.mockito.Mockito.times(2)).get(KEY);
        verifyNoMoreInteractions(values);
        verify(redis, org.mockito.Mockito.times(2)).opsForValue();
        verifyNoMoreInteractions(redis);
    }

    @Test
    void bothOutcomes_areRegisteredAtZero() {
        assertThat(counted("revoked")).isZero();
        assertThat(counted("unavailable")).isZero();
        assertThat(PaymentMetrics.LOYALTY_SESSION_REVOCATION_OUTCOMES).containsExactly("revoked", "unavailable");
    }
}
