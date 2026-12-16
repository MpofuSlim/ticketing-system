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
import java.util.Map;

/**
 * The cell-wide ceiling on verification codes sent to a phone: at most
 * {@code otp.cell-ceiling.per-hour} in each clock hour, for every key together
 * (2026-12-16 bot-abuse review, batch 2). The per-number quota and the daily cap
 * bound one number; a bot that rotates through many numbers (SMS pumping) meets
 * neither, and every code it asks for is an SMS we pay for.
 *
 * <p>Counted in Redis, one key per hour ({@code otp:cell:<epoch hour>}), with its
 * TTL set in the same script as the count (CLAUDE.md, "Redis — noeviction").
 * The script counts only a send it lets through, so refused requests never use
 * the hour up. {@link OtpService} asks only once the number's own quota has
 * counted the send, and puts that count back when this refuses, so a refusal
 * costs the number nothing.
 *
 * <p>{@code mode}: {@code enforce} refuses past the ceiling (the same 429 the
 * quota answers, with the wait until the hour ends); {@code watch} sends anyway
 * and counts {@code over_ceiling}. A ceiling of 0 or less is off. Redis not
 * answering lets the send through and counts {@code unavailable}: a Redis outage
 * must not stop every sign-in code. Metric
 * {@value #METRIC}{@code {outcome}}, every outcome registered at zero.
 */
@Service
@Slf4j
public class OtpCellCeiling {

    public static final String METRIC = "user.otp.cell_ceiling";
    static final String KEY_PREFIX = "otp:cell:";
    /** A key lives two hours: its own hour, and one more for a clock running a little behind. */
    static final Duration KEY_TTL = Duration.ofHours(2);

    /**
     * Counts one send unless the ceiling ({@code ARGV[2]}, 0 = none) is already
     * reached; returns the new count, or -1 when refused (nothing counted).
     */
    static final String CLAIM_LUA = """
            local limit = tonumber(ARGV[2])
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            if limit > 0 and current >= limit then
              return -1
            end
            local count = redis.call('INCR', KEYS[1])
            if redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """;

    static final RedisScript<Long> CLAIM = new DefaultRedisScript<>(CLAIM_LUA, Long.class);

    public enum Outcome { ALLOWED, REFUSED, OVER_CEILING, UNAVAILABLE, OFF }

    /** What one claim decided; {@code waitMinutes} only on a refusal. */
    public record Decision(Outcome outcome, long waitMinutes) {
        public boolean refused() {
            return outcome == Outcome.REFUSED;
        }
    }

    private final int perHour;
    private final boolean enforce;
    private final StringRedisTemplate redis;
    private final Map<Outcome, Counter> counters = new EnumMap<>(Outcome.class);

    public OtpCellCeiling(@Value("${otp.cell-ceiling.per-hour:1000}") int perHour,
                          @Value("${otp.cell-ceiling.mode:enforce}") String mode,
                          StringRedisTemplate redis) {
        String m = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!m.equals("enforce") && !m.equals("watch")) {
            throw new IllegalStateException("otp.cell-ceiling.mode must be enforce or watch, not '" + mode + "'");
        }
        this.perHour = perHour;
        this.enforce = m.equals("enforce");
        this.redis = redis;
        if (perHour <= 0) {
            log.warn("OTP cell ceiling is OFF (otp.cell-ceiling.per-hour={}): nothing bounds codes sent across numbers",
                    perHour);
        } else {
            log.info("OTP cell ceiling: {} codes an hour, mode={}", perHour, this.enforce ? "enforce" : "watch");
        }
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        if (registry == null) return;
        for (Outcome o : Outcome.values()) {
            counters.put(o, Counter.builder(METRIC)
                    .description("Codes to a phone checked against the cell-wide hourly ceiling, by outcome")
                    .tag("outcome", o.name().toLowerCase(java.util.Locale.ROOT))
                    .register(registry));
        }
    }

    /** Counts one code about to be sent, or refuses it. Never throws. */
    public Decision claim(Instant now) {
        if (perHour <= 0) return count(new Decision(Outcome.OFF, 0));
        long hour = now.getEpochSecond() / 3600;
        Long result;
        try {
            result = redis.execute(CLAIM, List.of(KEY_PREFIX + hour),
                    String.valueOf(KEY_TTL.toMillis()), String.valueOf(enforce ? perHour : 0));
        } catch (RuntimeException e) {
            log.warn("OTP cell ceiling unavailable, sending anyway: {}", e.getClass().getSimpleName());
            return count(new Decision(Outcome.UNAVAILABLE, 0));
        }
        if (result == null) return count(new Decision(Outcome.UNAVAILABLE, 0));
        if (result < 0) {
            Instant hourEnds = Instant.ofEpochSecond((hour + 1) * 3600);
            long wait = Math.max(1, (Duration.between(now, hourEnds).toSeconds() + 59) / 60);
            log.warn("OTP cell ceiling reached: {} codes this hour, refusing for {} minute(s)", perHour, wait);
            return count(new Decision(Outcome.REFUSED, wait));
        }
        if (!enforce && result > perHour) return count(new Decision(Outcome.OVER_CEILING, 0));
        return count(new Decision(Outcome.ALLOWED, 0));
    }

    private Decision count(Decision d) {
        Counter c = counters.get(d.outcome());
        if (c != null) c.increment();
        return d;
    }
}
