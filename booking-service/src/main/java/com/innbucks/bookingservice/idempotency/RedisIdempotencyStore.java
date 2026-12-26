package com.innbucks.bookingservice.idempotency;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import java.time.Instant;
import java.util.List;

@Component
@Primary
@ConditionalOnProperty(name = "app.idempotency.store", havingValue = "redis")
@Slf4j
public class RedisIdempotencyStore implements IdempotencyStore {

    private static final String STATE_RESERVED = "RESERVED";
    private static final String STATE_MADE = "MADE";
    private static final String STATE_COMPLETED = "COMPLETED";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public RedisIdempotencyStore(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public Optional<IdempotencyEntry> get(String key) {
        String json = redis.opsForValue().get(key);
        if (json == null) {
            return Optional.empty();
        }
        try {
            Envelope envelope = mapper.readValue(json, Envelope.class);
            if (STATE_RESERVED.equals(envelope.state())) {
                return Optional.of(new IdempotencyEntry.Reserved());
            }
            if (STATE_MADE.equals(envelope.state()) && envelope.booking() != null) {
                return Optional.of(new IdempotencyEntry.Made(envelope.booking()));
            }
            if (STATE_COMPLETED.equals(envelope.state()) && envelope.response() != null) {
                return Optional.of(new IdempotencyEntry.Completed(envelope.response()));
            }
            log.warn("Unknown idempotency envelope state, treating as miss key={} state={}",
                    key, envelope.state());
            return Optional.empty();
        } catch (JsonProcessingException e) {
            // Old-format entries from a prior deploy land here. Treat as a
            // miss instead of poisoning every request that touches the key —
            // the TTL will drain them out.
            log.warn("Failed to deserialise idempotency entry, treating as miss key={}", key, e);
            return Optional.empty();
        }
    }

    @Override
    public boolean tryReserve(String key, long ttlSeconds) {
        try {
            String json = mapper.writeValueAsString(Envelope.reserved());
            Boolean acquired = redis.opsForValue()
                    .setIfAbsent(key, json, Duration.ofSeconds(ttlSeconds));
            return Boolean.TRUE.equals(acquired);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialise idempotency reservation for key " + key, e);
        }
    }

    @Override
    public void putMade(String key, String confirmationNumber, long ttlSeconds) {
        try {
            String json = mapper.writeValueAsString(Envelope.made(confirmationNumber));
            redis.opsForValue().set(key, json, Duration.ofSeconds(ttlSeconds));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialise idempotency entry for key " + key, e);
        }
    }

    @Override
    public void release(String key) {
        redis.delete(key);
    }

    /**
     * Adds the bytes and gives the counter its TTL in ONE step (the
     * noeviction rule: a key never exists without a TTL); takes them back
     * when the window is over budget. 1 = fits, 0 = does not.
     */
    static final String CLAIM_BUDGET_LUA = """
            local n = redis.call('INCRBY', KEYS[1], ARGV[1])
            if redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            if n > tonumber(ARGV[3]) then
              redis.call('DECRBY', KEYS[1], ARGV[1])
              return 0
            end
            return 1
            """;

    static final RedisScript<Long> CLAIM_BUDGET = new DefaultRedisScript<>(CLAIM_BUDGET_LUA, Long.class);

    @Override
    public boolean claimBudget(Budget budget, long bytes, long maxBytes, long windowSeconds) {
        long window = Instant.now().getEpochSecond() / windowSeconds;
        Long fits = redis.execute(CLAIM_BUDGET, List.of(budget.prefix + window),
                Long.toString(bytes), Long.toString(windowSeconds * 2 * 1000), Long.toString(maxBytes));
        return fits != null && fits == 1L;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Envelope(String state, String booking, StoredResponse response) {
        static Envelope reserved() {
            return new Envelope(STATE_RESERVED, null, null);
        }

        static Envelope made(String confirmationNumber) {
            return new Envelope(STATE_MADE, confirmationNumber, null);
        }
    }
}
