package com.innbucks.apigateway.config;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * FC-95: an X-Correlation-Id longer than the audit chain's column (64) made the
 * audit insert fail, so the request left no audit row. Only a short, plain id
 * is kept; anything else is replaced by a fresh UUID.
 */
class CorrelationIdShapeTest {

    @Test
    void aUuidOrATraceId_isKept() {
        String uuid = "9b2f4c1e-7a1d-4c8e-9a51-0f6d2b7c3e10";
        assertEquals(uuid, CorrelationIdWebFilter.acceptOrMint(uuid));
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", CorrelationIdWebFilter.acceptOrMint("4bf92f3577b34da6a3ce929d0e0e4736"));
        assertEquals("a".repeat(64), CorrelationIdWebFilter.acceptOrMint("a".repeat(64)));
    }

    @Test
    void anythingElse_getsAFreshUuid() {
        for (String bad : new String[] {"a".repeat(65), "x".repeat(500), "has space", "line\nbreak",
                "semi;colon", "quote\"", "ключ", "", "   "}) {
            String id = CorrelationIdWebFilter.acceptOrMint(bad);
            assertNotEquals(bad, id, "kept: " + bad.length() + " chars");
            assertDoesNotThrow(() -> UUID.fromString(id));
        }
        assertDoesNotThrow(() -> UUID.fromString(CorrelationIdWebFilter.acceptOrMint(null)));
    }
}
