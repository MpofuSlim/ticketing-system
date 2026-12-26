package com.innbucks.bookingservice.queue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The queue's size and lifetimes as a cell sets them: this module's REAL application.yaml, and its env vars. */
class QueuePropertiesTest {

    private final ApplicationContextRunner service = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(QueueConfig.class);

    @Test
    void whatIsShipped_isWhatTheCodeSays() {
        QueueProperties inCode = new Binder(new MapConfigurationPropertySource())
                .bindOrCreate("app.booking.queue", QueueProperties.class);
        service.run(context -> assertThat(context.getBean(QueueProperties.class)).isEqualTo(inCode));
    }

    @Test
    void aCell_setsEachByItsEnvironment() {
        service.withPropertyValues("BOOKING_QUEUE_PASS_TTL=PT12M", "BOOKING_QUEUE_TURN_TTL=PT20M",
                        "BOOKING_QUEUE_KEEP_AFTER_CLOSE=PT2H", "BOOKING_QUEUE_KEY_TTL=P3D",
                        "BOOKING_QUEUE_MAX_WAITING=5000", "BOOKING_QUEUE_MAX_PLACES=6000")
                .run(context -> assertThat(context.getBean(QueueProperties.class)).isEqualTo(new QueueProperties(
                        Duration.ofMinutes(12), Duration.ofMinutes(20), Duration.ofHours(2), Duration.ofDays(3),
                        5000, 6000)));
    }

    @Test
    void whatCannotWork_refusesToStart() {
        for (String setting : new String[] {"PASS_TTL=PT0S", "TURN_TTL=PT4M", "KEEP_AFTER_CLOSE=-PT1M",
                "KEY_TTL=PT1H", "MAX_WAITING=0", "MAX_PLACES=99999"}) {
            service.withPropertyValues("BOOKING_QUEUE_" + setting)
                    .run(context -> assertThat(context).as(setting).hasFailed()
                            .getFailure().rootCause().hasMessageStartingWith("app.booking.queue."));
        }
    }
}
