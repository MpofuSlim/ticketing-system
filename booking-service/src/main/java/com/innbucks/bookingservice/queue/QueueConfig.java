package com.innbucks.bookingservice.queue;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** The on-sale queue's settings. */
@Configuration
@EnableConfigurationProperties(QueueProperties.class)
class QueueConfig {
}
