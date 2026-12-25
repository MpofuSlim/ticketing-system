package com.innbucks.seatservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.deser.jdk.NumberDeserializers;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.module.SimpleModule;

import java.math.BigDecimal;

/**
 * Puts {@link RequestNumberBounds} on every {@link BigDecimal} read from a request
 * body, so a field added later is covered the day it exists.
 *
 * <p>Jackson 3 only: it is what Spring MVC reads request bodies with (Boot adds
 * every {@code JacksonModule} bean to its mapper). The Jackson 2 mapper reads the
 * other services' answers and keeps no limit of its own. The deserializer is the
 * library's own reader and then the bound, so everything inside it reads exactly
 * as before. A refused number is a 400 naming its field
 * ({@code GlobalExceptionHandler}).
 */
@Configuration
public class RequestNumberJacksonConfig {

    @Bean
    public JacksonModule boundedBigDecimalModule() {
        return new SimpleModule("seat-request-number-bounds")
                .addDeserializer(BigDecimal.class, new BoundedBigDecimalDeserializer());
    }

    /** A number outside {@link RequestNumberBounds}; Jackson puts the field's path on it. */
    public static final class NumberOutOfRangeException extends InvalidFormatException {
        NumberOutOfRangeException(JsonParser p) {
            super(p, "Number out of range", null, BigDecimal.class);
        }
    }

    static final class BoundedBigDecimalDeserializer extends NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) {
            BigDecimal value = super.deserialize(p, ctxt);
            if (!RequestNumberBounds.withinBounds(value)) {
                throw new NumberOutOfRangeException(p);
            }
            return value;
        }
    }
}
