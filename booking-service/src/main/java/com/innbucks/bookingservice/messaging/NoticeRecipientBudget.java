package com.innbucks.bookingservice.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * How many cancel notices one email address, or one phone number, may receive
 * in a day (TIC-187, owner's go 2026-12-16: 3 per recipient per day).
 *
 * <p>Booking takes the buyer's email and phone as typed, and starting a payment
 * (an InnBucks code is free) makes the 33-minute lapse send the cancel notice.
 * So anyone could aim our cancel emails and texts at a stranger, one per
 * booking, at our SMS cost. This bounds what one recipient gets, whoever books.
 *
 * <ul>
 *   <li><b>Only notices about holds nobody paid for</b> are counted: the caller
 *       decides which. Paid tickets, refunds and an organizer's cancellation are
 *       never capped.</li>
 *   <li><b>The key is a hash</b>, {@code notice:cancel:<32 hex>} of the kind and
 *       the normalised value, so no email or phone sits in a Redis key name.</li>
 *   <li><b>One script</b> increments and sets the TTL when the key has none, so a
 *       counter can never outlive its day (the {@code noeviction} rule).</li>
 *   <li><b>Fails open</b>: no Redis, or Redis unable to answer, sends the notice,
 *       as before this cap. A notice is information, never a credential.</li>
 * </ul>
 */
@Component
@Slf4j
public class NoticeRecipientBudget {

    static final String KEY_PREFIX = "notice:cancel:";

    private static final DefaultRedisScript<Long> SPEND = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return n
            """, Long.class);

    /** Which side of the booking a notice goes to. */
    public enum Channel { EMAIL, PHONE }

    private final StringRedisTemplate redis;
    private final int maxPerWindow;
    private final Duration window;
    private final Counter cappedEmail;
    private final Counter cappedPhone;
    private final Counter unavailable;

    public NoticeRecipientBudget(StringRedisTemplate redis, MeterRegistry registry,
                                 @Value("${app.notices.cancel-per-recipient.max:3}") int maxPerWindow,
                                 @Value("${app.notices.cancel-per-recipient.window:24h}") Duration window) {
        if (maxPerWindow < 1) {
            throw new IllegalStateException("app.notices.cancel-per-recipient.max must be at least 1");
        }
        if (window == null || window.compareTo(Duration.ofMinutes(1)) < 0) {
            throw new IllegalStateException("app.notices.cancel-per-recipient.window must be at least 1 minute");
        }
        this.redis = redis;
        this.maxPerWindow = maxPerWindow;
        this.window = window;
        this.cappedEmail = Counter.builder("booking.cancel_notice.capped")
                .description("Cancel notices not sent because their recipient had its day's allowance")
                .tag("channel", "email").register(registry);
        this.cappedPhone = Counter.builder("booking.cancel_notice.capped")
                .description("Cancel notices not sent because their recipient had its day's allowance")
                .tag("channel", "phone").register(registry);
        this.unavailable = Counter.builder("booking.cancel_notice.budget_unavailable")
                .description("Cancel notices sent without a budget check because Redis could not answer")
                .register(registry);
    }

    /**
     * True when the notice may go to this recipient, spending one of its
     * allowance. A blank recipient is allowed (nothing is sent to it anyway).
     */
    public boolean trySpend(Channel channel, String recipient) {
        String normalised = normalise(channel, recipient);
        if (normalised == null) {
            return true;
        }
        Long count;
        try {
            count = redis.execute(SPEND, List.of(key(channel, normalised)),
                    String.valueOf(window.toMillis()));
        } catch (RuntimeException ex) {
            unavailable.increment();
            log.warn("Cancel-notice budget unavailable, sending anyway: {}", ex.getClass().getSimpleName());
            return true;
        }
        if (count == null || count <= maxPerWindow) {
            if (count == null) {
                unavailable.increment();
            }
            return true;
        }
        (channel == Channel.EMAIL ? cappedEmail : cappedPhone).increment();
        return false;
    }

    static String normalise(Channel channel, String recipient) {
        if (recipient == null || recipient.isBlank()) {
            return null;
        }
        return channel == Channel.EMAIL
                ? recipient.trim().toLowerCase(Locale.ROOT)
                : recipient.replaceAll("[^0-9]", "");
    }

    static String key(Channel channel, String normalised) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((channel.name() + ":" + normalised).getBytes(StandardCharsets.UTF_8));
            return KEY_PREFIX + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
