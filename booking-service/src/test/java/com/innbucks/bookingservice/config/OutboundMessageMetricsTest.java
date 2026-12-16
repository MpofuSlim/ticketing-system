package com.innbucks.bookingservice.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TIC-185: every message this service sends is counted by channel and outcome,
 * and the message clients take the counter. One copy per service.
 */
class OutboundMessageMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OutboundMessageMetrics metrics = new OutboundMessageMetrics(registry);

    @Test
    void everySeriesIsRegisteredAtZero() {
        for (String channel : new String[] {"sms", "whatsapp", "email"}) {
            assertThat(count(channel, "sent")).isZero();
            assertThat(count(channel, "failed")).isZero();
        }
    }

    @Test
    void aSendThatReturns_isCountedSent() {
        OutboundMessageMetrics.around(metrics, OutboundMessageMetrics.SMS, () -> { });

        assertThat(count("sms", "sent")).isEqualTo(1);
        assertThat(count("sms", "failed")).isZero();
    }

    @Test
    void aSendThatThrows_isCountedFailed_andTheExceptionIsRethrownUnchanged() {
        IllegalStateException refused = new IllegalStateException("gateway said no");

        assertThatThrownBy(() -> OutboundMessageMetrics.around(metrics, OutboundMessageMetrics.WHATSAPP,
                () -> { throw refused; })).isSameAs(refused);

        assertThat(count("whatsapp", "failed")).isEqualTo(1);
        assertThat(count("whatsapp", "sent")).isZero();
    }

    @Test
    void withNoMetricsBean_theSendStillRuns() {
        boolean[] ran = {false};

        OutboundMessageMetrics.around(null, OutboundMessageMetrics.EMAIL, () -> ran[0] = true);

        assertThat(ran[0]).isTrue();
    }

    @Test
    void theMessageClientsTakeTheCounter() throws Exception {
        assertSetterIsInjected(com.innbucks.bookingservice.client.WhatsAppNotificationClient.class);
        assertSetterIsInjected(com.innbucks.bookingservice.client.EmailNotificationClient.class);
    }

    private static void assertSetterIsInjected(Class<?> client) throws Exception {
        var setter = client.getMethod("setMessageMetrics", OutboundMessageMetrics.class);
        Autowired autowired = setter.getAnnotation(Autowired.class);
        assertThat(autowired).as(client.getSimpleName()).isNotNull();
        assertThat(autowired.required()).isFalse();
    }

    private double count(String channel, String outcome) {
        return registry.get("notification.messages").tag("channel", channel).tag("outcome", outcome)
                .counter().count();
    }
}
