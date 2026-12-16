package com.innbucks.bookingservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts every SMS, WhatsApp message and email this service sends, by channel
 * and outcome, as {@code notification.messages{channel,outcome}} (TIC-185).
 * A flood of messages to strangers (booking holds lapsing, prompts, codes) costs
 * money and was invisible: nothing counted what went out. Alerts
 * {@code OutboundSmsFlood} / {@code OutboundMessageFlood} read it.
 *
 * <p>Every series is registered at 0 at startup, so {@code increase()} sees the
 * first message. One copy per service (services share no code); change the
 * booking, user and payment copies together.
 */
@Component
public class OutboundMessageMetrics {

    public static final String SMS = "sms";
    public static final String WHATSAPP = "whatsapp";
    public static final String EMAIL = "email";

    private final Map<String, Counter> sent = new HashMap<>();
    private final Map<String, Counter> failed = new HashMap<>();

    public OutboundMessageMetrics(MeterRegistry registry) {
        for (String channel : new String[] {SMS, WHATSAPP, EMAIL}) {
            sent.put(channel, counter(registry, channel, "sent"));
            failed.put(channel, counter(registry, channel, "failed"));
        }
    }

    private static Counter counter(MeterRegistry registry, String channel, String outcome) {
        return Counter.builder("notification.messages")
                .description("Messages this service sent, by channel and outcome")
                .tag("channel", channel)
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * Runs one send and counts it: {@code sent} when it returns, {@code failed}
     * when it throws (the exception is rethrown unchanged). With no metrics bean
     * (a client built by hand in a unit test) it only runs the send.
     */
    public static void around(OutboundMessageMetrics metrics, String channel, Runnable send) {
        if (metrics == null) {
            send.run();
            return;
        }
        try {
            send.run();
        } catch (RuntimeException e) {
            metrics.failed.get(channel).increment();
            throw e;
        }
        metrics.sent.get(channel).increment();
    }
}
