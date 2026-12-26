package com.innbucks.bookingservice.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.StreamWriteFeature;

/**
 * An answer that fails half way stays unfinished JSON.
 *
 * <p>A long list is written while it is being read ({@code ReadInBlocks}), so
 * the database can fail once the answer has started. Jackson by default then
 * closes every array and object still open, which turns a guest list cut short
 * into a complete-looking one. Left open, nothing can read it, and the client
 * shows an error instead of half the guests.
 */
@Configuration
public class UnfinishedJsonConfig {

    @Bean
    JsonMapperBuilderCustomizer leaveUnfinishedJsonOpen() {
        return builder -> builder.disable(StreamWriteFeature.AUTO_CLOSE_CONTENT);
    }
}
