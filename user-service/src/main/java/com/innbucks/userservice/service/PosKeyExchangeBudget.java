package com.innbucks.userservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * A per-KEY budget on POS key exchanges ({@code POST /auth/pos/token}):
 * at most {@code pos-keys.exchange-budget.per-hour} (200) a clock hour and
 * {@code .per-day} (2000) a UTC day for one key (bot-abuse review, batch 3,
 * 2026-12-17). A till needs one token every ~15 minutes (4 an hour, 96 a day),
 * so a key that mints thousands is a stolen key being used, and nothing else
 * bounded it: the gateway's limiter is per ADDRESS, and a stolen key is used
 * from wherever the thief likes.
 *
 * <p>Why those numbers: 200 an hour is 50 tills (or one merchant-wide key for
 * 50 shops) each taking a token every 15 minutes, or one backend asking more
 * than three times a minute; 2000 a day is about 20 tills' worth of 96 a day,
 * and bounds what a stolen key mints in a day to a few thousand tokens. They
 * are a first setting, not a measurement: the mode is {@code watch} by default
 * (owner decision 2026-12-16: partners see no change), so a week of
 * {@code would_refuse} on production says whether a real partner ever crosses
 * them before a host is switched to {@code enforce}.
 *
 * <p>Counted in Redis, keyed by the KEY ID (never the raw key, never its hash):
 * {@code pos:xchg:h:<key id>:<epoch hour>} and {@code pos:xchg:d:<key id>:<epoch day>},
 * each with its TTL set in the same script as the count (CLAUDE.md, "Redis —
 * noeviction"). Only an exchange whose key, state and address already passed is
 * asked about, so an unknown key never writes a Redis key. A refusal counts
 * nothing.
 *
 * <p>{@code mode}: {@code watch} (default) lets every exchange through and counts
 * {@code would_refuse} past either limit; {@code enforce} refuses it
 * ({@code 429 pos_key_rate_limited} with {@code Retry-After} = the seconds until
 * the window that is full ends). A limit of 0 or less switches that window off;
 * both off = {@code off}. Redis not answering lets the exchange through and
 * counts {@code unavailable}: a Redis outage must not stop every till.
 * Metric {@value #METRIC}{@code {outcome}}, every outcome registered at zero.
 */
@Service
@Slf4j
public class PosKeyExchangeBudget {

    public static final String METRIC = "user.pos_key.exchange_budget";
    static final String HOUR_PREFIX = "pos:xchg:h:";
    static final String DAY_PREFIX = "pos:xchg:d:";
    /** Its own hour, and one more for a clock a little behind. */
    static final Duration HOUR_KEY_TTL = Duration.ofHours(2);
    /** Its own day, and one more. */
    static final Duration DAY_KEY_TTL = Duration.ofDays(2);

    /**
     * KEYS[1] the hour's key, KEYS[2] the day's. ARGV[1]/ARGV[2] their TTLs in ms,
     * ARGV[3]/ARGV[4] the hour's and the day's limit (0 = never refuse that
     * window). Returns {code, hourCount, dayCount}: code -1 = refused on the hour,
     * -2 = refused on the day (nothing counted), 0 = counted (the counts are the
     * new ones). A key with no TTL gets one, healing a stray.
     */
    static final String CLAIM_LUA = """
            local hourLimit = tonumber(ARGV[3])
            local dayLimit = tonumber(ARGV[4])
            local h = tonumber(redis.call('GET', KEYS[1]) or '0')
            local d = tonumber(redis.call('GET', KEYS[2]) or '0')
            if hourLimit > 0 and h >= hourLimit then
              return {-1, h, d}
            end
            if dayLimit > 0 and d >= dayLimit then
              return {-2, h, d}
            end
            h = redis.call('INCR', KEYS[1])
            if redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            d = redis.call('INCR', KEYS[2])
            if redis.call('PTTL', KEYS[2]) < 0 then
              redis.call('PEXPIRE', KEYS[2], ARGV[2])
            end
            return {0, h, d}
            """;

    @SuppressWarnings({"rawtypes", "unchecked"})
    static final RedisScript<List> CLAIM = new DefaultRedisScript<>(CLAIM_LUA, List.class);

    public enum Outcome { ALLOWED, REFUSED, WOULD_REFUSE, UNAVAILABLE, OFF }

    /** What one claim decided; {@code retryAfterSeconds} only on a refusal. */
    public record Decision(Outcome outcome, long retryAfterSeconds) {
        public boolean refused() {
            return outcome == Outcome.REFUSED;
        }
    }

    private final int perHour;
    private final int perDay;
    private final boolean enforce;
    private final StringRedisTemplate redis;
    private final Map<Outcome, Counter> counters = new EnumMap<>(Outcome.class);

    public PosKeyExchangeBudget(@Value("${pos-keys.exchange-budget.per-hour:200}") int perHour,
                                @Value("${pos-keys.exchange-budget.per-day:2000}") int perDay,
                                @Value("${pos-keys.exchange-budget.mode:watch}") String mode,
                                StringRedisTemplate redis) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        if (!m.equals("enforce") && !m.equals("watch")) {
            throw new IllegalStateException("pos-keys.exchange-budget.mode must be watch or enforce, not '" + mode + "'");
        }
        this.perHour = perHour;
        this.perDay = perDay;
        this.enforce = m.equals("enforce");
        this.redis = redis;
        if (perHour <= 0 && perDay <= 0) {
            log.warn("POS key exchange budget is OFF: nothing bounds how many tokens one key mints");
        } else {
            log.info("POS key exchange budget: {} an hour, {} a day per key, mode={}",
                    perHour > 0 ? perHour : "no limit", perDay > 0 ? perDay : "no limit",
                    enforce ? "enforce" : "watch");
        }
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        if (registry == null) return;
        for (Outcome o : Outcome.values()) {
            counters.put(o, Counter.builder(METRIC)
                    .description("POS key exchanges checked against the key's hourly and daily budget, by outcome")
                    .tag("outcome", o.name().toLowerCase(Locale.ROOT))
                    .register(registry));
        }
    }

    /** Counts one exchange of this key, or refuses it (enforce only). Never throws. */
    public Decision claim(UUID keyId, Instant now) {
        if (perHour <= 0 && perDay <= 0) return count(new Decision(Outcome.OFF, 0));
        long hour = now.getEpochSecond() / 3600;
        long day = now.getEpochSecond() / 86400;
        List<?> result;
        try {
            result = redis.execute(CLAIM,
                    List.of(HOUR_PREFIX + keyId + ":" + hour, DAY_PREFIX + keyId + ":" + day),
                    String.valueOf(HOUR_KEY_TTL.toMillis()), String.valueOf(DAY_KEY_TTL.toMillis()),
                    String.valueOf(enforce ? Math.max(perHour, 0) : 0),
                    String.valueOf(enforce ? Math.max(perDay, 0) : 0));
        } catch (RuntimeException e) {
            log.warn("POS key exchange budget unavailable, letting the exchange through: {}",
                    e.getClass().getSimpleName());
            return count(new Decision(Outcome.UNAVAILABLE, 0));
        }
        if (result == null || result.size() < 3) return count(new Decision(Outcome.UNAVAILABLE, 0));
        long code = asLong(result.get(0));
        long hourCount = asLong(result.get(1));
        long dayCount = asLong(result.get(2));
        if (code == -1 || code == -2) {
            Instant ends = code == -1 ? Instant.ofEpochSecond((hour + 1) * 3600)
                    : Instant.ofEpochSecond((day + 1) * 86400);
            long wait = Math.max(1, Duration.between(now, ends).toSeconds());
            log.warn("POS key exchange budget reached for key id={} window={} count={}, refusing for {}s",
                    keyId, code == -1 ? "hour" : "day", code == -1 ? hourCount : dayCount, wait);
            return count(new Decision(Outcome.REFUSED, wait));
        }
        if ((perHour > 0 && hourCount > perHour) || (perDay > 0 && dayCount > perDay)) {
            // Watch: through, and said once per window crossing rather than on every call.
            if (hourCount == (long) perHour + 1 || dayCount == (long) perDay + 1) {
                log.warn("POS key exchange budget crossed (watch, not refused) key id={} hour={} day={}",
                        keyId, hourCount, dayCount);
            }
            return count(new Decision(Outcome.WOULD_REFUSE, 0));
        }
        return count(new Decision(Outcome.ALLOWED, 0));
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o));
    }

    private Decision count(Decision d) {
        Counter c = counters.get(d.outcome());
        if (c != null) c.increment();
        return d;
    }
}
