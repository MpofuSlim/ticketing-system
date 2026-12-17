package com.innbucks.userservice.notification;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * At most one "account locked" alert per account per window (FC-111, owner
 * decision 2026-12-17: one per account per 30 minutes).
 *
 * <p>Since TIC-186 a wrong password locks one (account, address) pair, not the
 * account. Each new address that reaches the threshold therefore locks again,
 * and each lock used to email and text the owner: someone holding many
 * addresses (an IPv6 /48 is 65,536 of them) could send any named account,
 * the platform owner's included, an email and a paid SMS per address. The first
 * lock in a window alerts; the others in that window are counted, not sent.
 * Before TIC-186 the account-wide lock gave the same cadence.
 *
 * <p>The claim is one {@code SET NX PX} on {@code auth:lockalert:<userId>}, so
 * the key always carries its TTL (CLAUDE.md, "Redis — noeviction") and two
 * replicas never both send. If Redis cannot answer, the alert is SENT: missing
 * a real lock alert is worse than a duplicate. Metric
 * {@value #METRIC}{@code {outcome}}, every outcome registered at zero.
 */
@Component
@Slf4j
public class AccountLockAlertGate {

    public static final String METRIC = "user.account_lock_alert";
    static final String KEY_PREFIX = "auth:lockalert:";

    public enum Outcome { SENT, SUPPRESSED, UNAVAILABLE }

    private final Duration window;
    private final StringRedisTemplate redis;
    private final Map<Outcome, Counter> counters = new EnumMap<>(Outcome.class);

    public AccountLockAlertGate(@Value("${security.lockout.alert-window:PT30M}") Duration window,
                                StringRedisTemplate redis) {
        this.window = window == null || window.isNegative() || window.isZero() ? Duration.ofMinutes(30) : window;
        this.redis = redis;
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        if (registry == null) return;
        for (Outcome o : Outcome.values()) {
            counters.put(o, Counter.builder(METRIC)
                    .description("Account-locked alerts, by whether this lock sent one")
                    .tag("outcome", o.name().toLowerCase(Locale.ROOT))
                    .register(registry));
        }
    }

    /** True when this lock should alert the owner. Never throws. */
    public boolean claim(Long userId) {
        if (userId == null) {
            return count(Outcome.UNAVAILABLE, true);
        }
        Boolean first;
        try {
            first = redis.opsForValue().setIfAbsent(KEY_PREFIX + userId, "1", window);
        } catch (RuntimeException e) {
            log.warn("Lock-alert gate unavailable, alerting anyway userId={}: {}", userId, e.getClass().getSimpleName());
            return count(Outcome.UNAVAILABLE, true);
        }
        if (first == null) {
            return count(Outcome.UNAVAILABLE, true);
        }
        if (!first) {
            log.info("Account-locked alert suppressed userId={} (already alerted within {})", userId, window);
            return count(Outcome.SUPPRESSED, false);
        }
        return count(Outcome.SENT, true);
    }

    private boolean count(Outcome outcome, boolean send) {
        Counter c = counters.get(outcome);
        if (c != null) c.increment();
        return send;
    }
}
