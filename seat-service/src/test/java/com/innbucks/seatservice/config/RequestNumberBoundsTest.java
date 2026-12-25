package com.innbucks.seatservice.config;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Every real price reads exactly as before; a longer number is refused as it is read. */
class RequestNumberBoundsTest {

    record Body(BigDecimal price) {
    }

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .addModule(new RequestNumberJacksonConfig().boundedBigDecimalModule()).build();

    @Test
    void realPrices_areInside_andReadUnchanged() {
        for (String s : List.of("0", "0.00", "25.00", "12.345", "99999999.99", "999999999999.9999", "1E+3", "-5.00",
                "100.000000000000000000")) {
            assertThat(RequestNumberBounds.withinBounds(new BigDecimal(s))).as(s).isTrue();
            assertThat(MAPPER.readValue("{\"price\":" + s + "}", Body.class).price()).isEqualTo(new BigDecimal(s));
        }
        assertThat(MAPPER.readValue("{\"price\":null}", Body.class).price()).isNull();
        assertThat(MAPPER.readValue("{\"price\":\"25.00\"}", Body.class).price()).isEqualTo(new BigDecimal("25.00"));
    }

    @Test
    void aNumberOutsideTheBound_isRefusedAtOnce() {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            for (String s : List.of("1e500000000", "1e-500000000", "0e500000000", "1e2147483647", "1000000000000",
                    "-1000000000000.00", "0.0000000000000000001")) {
                assertThat(RequestNumberBounds.withinBounds(new BigDecimal(s))).as(s).isFalse();
                for (String json : List.of(s, "\"" + s + "\"")) {
                    assertThatThrownBy(() -> MAPPER.readValue("{\"price\":" + json + "}", Body.class)).as(json)
                            .isInstanceOf(RequestNumberJacksonConfig.NumberOutOfRangeException.class);
                }
            }
        });
    }
}
