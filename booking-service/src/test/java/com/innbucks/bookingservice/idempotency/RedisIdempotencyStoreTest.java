package com.innbucks.bookingservice.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RedisIdempotencyStoreTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> wireOps(StringRedisTemplate redis) {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        return ops;
    }

    @Test
    void putMade_keepsTheBooking_withTheTtl_andGetReadsItBack() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        RedisIdempotencyStore store = new RedisIdempotencyStore(redis, mapper);

        store.putMade("idem:abc", "INN-20261226-4F2A9C", 600);

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(ops).set(eq("idem:abc"), json.capture(), eq(Duration.ofSeconds(600)));
        assertEquals("{\"state\":\"MADE\",\"booking\":\"INN-20261226-4F2A9C\"}", json.getValue());

        when(ops.get("idem:abc")).thenReturn(json.getValue());
        assertEquals(Optional.of(new IdempotencyEntry.Made("INN-20261226-4F2A9C")), store.get("idem:abc"));
    }

    /** What the image before this one wrote; a day after the deploy the last of them has ended. */
    @Test
    void get_stillReadsAnAnswerKeptWhole() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);

        StoredResponse original = new StoredResponse(200, "text/plain",
                "ok".getBytes(StandardCharsets.UTF_8));
        when(ops.get("idem:abc")).thenReturn("{\"state\":\"COMPLETED\",\"response\":{\"status\":200,"
                + "\"contentType\":\"text/plain\",\"body\":\"b2s=\"}}");

        Optional<IdempotencyEntry> result = new RedisIdempotencyStore(redis, mapper).get("idem:abc");

        assertTrue(result.isPresent());
        assertInstanceOf(IdempotencyEntry.Completed.class, result.get());
        StoredResponse got = ((IdempotencyEntry.Completed) result.get()).response();
        assertEquals(200, got.status());
        assertArrayEquals(original.body(), got.body());
    }

    @Test
    void get_returnsReserved_whenEnvelopeStateIsReserved() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        when(ops.get("idem:abc")).thenReturn(
                mapper.writeValueAsString(RedisIdempotencyStore.Envelope.reserved()));

        Optional<IdempotencyEntry> result = new RedisIdempotencyStore(redis, mapper).get("idem:abc");

        assertTrue(result.isPresent());
        assertInstanceOf(IdempotencyEntry.Reserved.class, result.get());
    }

    @Test
    void get_returnsEmptyForMissingKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        when(ops.get("idem:missing")).thenReturn(null);

        assertTrue(new RedisIdempotencyStore(redis, mapper).get("idem:missing").isEmpty());
    }

    @Test
    void get_returnsEmptyOnDeserialisationFailure_legacyOrCorruptValue() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        when(ops.get("idem:legacy")).thenReturn("{not-valid-json");

        // Must not throw — old-format / corrupt entries are treated as misses
        // so a single bad value doesn't poison every request that touches it.
        assertTrue(new RedisIdempotencyStore(redis, mapper).get("idem:legacy").isEmpty());
    }

    @Test
    void tryReserve_callsSetIfAbsent_withReservedEnvelope() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        when(ops.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(true);

        boolean acquired = new RedisIdempotencyStore(redis, mapper).tryReserve("idem:abc", 30);

        assertTrue(acquired);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(ops).setIfAbsent(eq("idem:abc"), json.capture(), ttl.capture());
        assertEquals(30, ttl.getValue().getSeconds());
        assertTrue(json.getValue().contains("\"state\":\"RESERVED\""));
    }

    @Test
    void tryReserve_returnsFalse_whenRedisReportsNotAcquired() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = wireOps(redis);
        when(ops.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(false);

        assertFalse(new RedisIdempotencyStore(redis, mapper).tryReserve("idem:abc", 30));
    }

    @Test
    void release_callsDelete() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);

        new RedisIdempotencyStore(redis, mapper).release("idem:abc");

        verify(redis).delete("idem:abc");
    }

    @Test
    @SuppressWarnings("unchecked")
    void claimBudget_isRefused_whenTheScriptAnswersNothing() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(),
                any(Object[].class))).thenReturn(null);

        assertFalse(new RedisIdempotencyStore(redis, mapper)
                .claimBudget(IdempotencyStore.Budget.DAY, 10, 4096, 900));
    }
}
