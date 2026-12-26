package com.innbucks.bookingservice.queue;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The on-sale queue's state in Redis (TIC-52). Every key carries a TTL set in
 * the same command or script as the write (the cell's Redis runs
 * {@code noeviction}): a key with no TTL would never leave.
 *
 * <p>Per event {@code E}:
 * <ul>
 *   <li>{@code bq:{E}:line}: a sorted set of entries (by the SHA-256 of their
 *       queue token). Anyone who joins before the open gets a random score in
 *       [0, 1), so the open shuffles them; after the open, {@code 1 + seq}, so
 *       it is first come, first served. A place never moves back: only a join
 *       that nobody got an answer to is ever taken out ({@link #leave}).</li>
 *   <li>{@code bq:{E}:admitted}: how many places have been let through (a
 *       decimal), moved by {@link #advance} at the event's rate and never past
 *       the line's size. A place whose rank is below it may take a pass.</li>
 *   <li>{@code bq:{E}:phone:{phone}}: the phone's entry (one place per phone).</li>
 *   <li>{@code bq:{E}:entry:{hash}}: the entry's phone and, once admitted, its
 *       pass and the pass's end.</li>
 *   <li>{@code bq:{E}:conf}: the rate and opening the status read uses, so a
 *       status read never asks event-service.</li>
 * </ul>
 * And {@code bq:pass:{hash}} names a pass's event and phone; {@code bq:events}
 * lists the events with a live queue, for the admission job.
 */
@Component
public class QueueStore {

    static final String EVENTS_KEY = "bq:events";

    private static final DefaultRedisScript<List> JOIN = new DefaultRedisScript<>("""
            local existing = redis.call('GET', KEYS[1])
            if existing and existing ~= ARGV[1] then return {'EXISTS', existing} end
            if existing == ARGV[1] then return {'SAME', existing} end
            local score
            if ARGV[4] == 'pre' then
              score = ARGV[5]
            else
              local seq = redis.call('INCR', KEYS[3])
              redis.call('PEXPIRE', KEYS[3], ARGV[3])
              score = 1 + seq
            end
            redis.call('ZADD', KEYS[2], score, ARGV[1])
            redis.call('PEXPIRE', KEYS[2], ARGV[3])
            redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
            redis.call('HSET', KEYS[4], 'phone', ARGV[2], 'joinedAt', ARGV[6])
            redis.call('PEXPIRE', KEYS[4], ARGV[3])
            redis.call('SADD', KEYS[5], ARGV[9])
            redis.call('PEXPIRE', KEYS[5], ARGV[3])
            redis.call('HSET', KEYS[6], 'rate', ARGV[7], 'opensAt', ARGV[8])
            redis.call('PEXPIRE', KEYS[6], ARGV[3])
            return {'JOINED', ARGV[1]}
            """, List.class);

    private static final DefaultRedisScript<List> ISSUE_PASS = new DefaultRedisScript<>("""
            local pass = redis.call('HGET', KEYS[1], 'pass')
            if pass then return {pass, redis.call('HGET', KEYS[1], 'passExpiresAt'), '0'} end
            redis.call('HSET', KEYS[1], 'pass', ARGV[1], 'passExpiresAt', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[5])
            redis.call('SET', KEYS[2], ARGV[3], 'PX', ARGV[4])
            return {ARGV[1], ARGV[2], '1'}
            """, List.class);

    private static final DefaultRedisScript<String> ADVANCE = new DefaultRedisScript<>("""
            local admitted = tonumber(redis.call('GET', KEYS[1]) or '0')
            local now = tonumber(ARGV[2])
            local last = tonumber(redis.call('GET', KEYS[2]) or ARGV[2])
            local opens = tonumber(ARGV[5])
            if opens and last < opens then last = opens end
            local dt = now - last
            if dt < 0 then dt = 0 end
            if dt > 60000 then dt = 60000 end
            local size = redis.call('ZCARD', KEYS[3])
            admitted = admitted + tonumber(ARGV[1]) * dt / 60000
            if admitted > size then admitted = size end
            redis.call('SET', KEYS[1], tostring(admitted), 'PX', ARGV[3])
            redis.call('SET', KEYS[2], ARGV[2], 'PX', ARGV[3])
            redis.call('HSET', KEYS[4], 'rate', ARGV[4], 'opensAt', ARGV[5])
            redis.call('PEXPIRE', KEYS[4], ARGV[3])
            return tostring(admitted)
            """, String.class);

    private static final DefaultRedisScript<Long> FORGET_PHONE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return 0
            """, Long.class);

    private static final DefaultRedisScript<Long> LEAVE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then redis.call('DEL', KEYS[1]) end
            redis.call('DEL', KEYS[3])
            return redis.call('ZREM', KEYS[2], ARGV[1])
            """, Long.class);

    private final StringRedisTemplate redis;

    public QueueStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** What a join found: a new place, the caller's own place, or another token's place for the phone. */
    public enum JoinOutcome { JOINED, SAME, EXISTS }

    public record Join(JoinOutcome outcome, String entryHash) {
    }

    /** An entry: its phone, and its pass and the pass's end (epoch ms) once admitted. */
    public record Entry(String phone, String pass, Long passExpiresAt) {
    }

    /** A pass: the event and phone it was given for, and its end (epoch ms). */
    public record Pass(UUID eventId, String phone, long expiresAt) {
    }

    /** The rate and opening (epoch ms, or null = open now) the status read uses. */
    public record Config(int ratePerMinute, Long opensAt) {
    }

    /**
     * Joins the line. {@code preOpenScore} is the random place of a joiner
     * before the open, or null after it (first come, first served).
     */
    public Join join(UUID eventId, String phone, String entryHash, Double preOpenScore, long nowMillis,
                     Config config, Duration ttl) {
        List<?> result = redis.execute(JOIN,
                List.of(phoneKey(eventId, phone), lineKey(eventId), seqKey(eventId), entryKey(eventId, entryHash),
                        EVENTS_KEY, confKey(eventId)),
                entryHash, phone, Long.toString(ttl.toMillis()), preOpenScore == null ? "post" : "pre",
                preOpenScore == null ? "0" : Double.toString(preOpenScore), Long.toString(nowMillis),
                Integer.toString(config.ratePerMinute()),
                config.opensAt() == null ? "" : Long.toString(config.opensAt()), eventId.toString());
        if (result.size() < 2) {
            throw new IllegalStateException("The queue's join script answered nothing");
        }
        return new Join(JoinOutcome.valueOf(String.valueOf(result.get(0))), String.valueOf(result.get(1)));
    }

    public Optional<Entry> entry(UUID eventId, String entryHash) {
        Map<Object, Object> fields = redis.opsForHash().entries(entryKey(eventId, entryHash));
        if (fields == null || fields.isEmpty() || fields.get("phone") == null) {
            return Optional.empty();
        }
        Object expires = fields.get("passExpiresAt");
        return Optional.of(new Entry(String.valueOf(fields.get("phone")),
                fields.get("pass") == null ? null : String.valueOf(fields.get("pass")),
                expires == null ? null : Long.parseLong(String.valueOf(expires))));
    }

    /** The phone's place in the event's line (the hash of its token), if it has one. */
    public Optional<String> entryOf(UUID eventId, String phone) {
        return Optional.ofNullable(redis.opsForValue().get(phoneKey(eventId, phone)));
    }

    /** Frees the phone for a new place, only if it still points at {@code entryHash}. */
    public void forgetPhone(UUID eventId, String phone, String entryHash) {
        redis.execute(FORGET_PHONE, List.of(phoneKey(eventId, phone)), entryHash);
    }

    /**
     * Takes a place out of the line again: for a join that was not answered in
     * time, whose token the buyer never got. Frees the phone only if it still
     * points at {@code entryHash}. Everyone behind the place moves up by one.
     */
    public void leave(UUID eventId, String phone, String entryHash) {
        redis.execute(LEAVE, List.of(phoneKey(eventId, phone), lineKey(eventId), entryKey(eventId, entryHash)),
                entryHash);
    }

    /** The entry's rank in the line (0 = first), or empty when it is not in it. */
    public Optional<Long> rank(UUID eventId, String entryHash) {
        return Optional.ofNullable(redis.opsForZSet().rank(lineKey(eventId), entryHash));
    }

    /** How many places have been let through so far. */
    public double admitted(UUID eventId) {
        String value = redis.opsForValue().get(admittedKey(eventId));
        return value == null ? 0 : Double.parseDouble(value);
    }

    public Optional<Config> config(UUID eventId) {
        Map<Object, Object> fields = redis.opsForHash().entries(confKey(eventId));
        if (fields == null || fields.get("rate") == null) {
            return Optional.empty();
        }
        Object opens = fields.get("opensAt");
        String opensAt = opens == null ? "" : String.valueOf(opens);
        return Optional.of(new Config(Integer.parseInt(String.valueOf(fields.get("rate"))),
                opensAt.isEmpty() ? null : Long.parseLong(opensAt)));
    }

    /**
     * Gives the entry its pass, once: a second call returns the pass already
     * given. Returns the pass, its end, and whether it was given now.
     */
    public IssuedPass issuePass(UUID eventId, String entryHash, String phone, String pass, String passHash,
                                long expiresAtMillis, Duration passTtl, Duration entryTtl) {
        List<?> result = redis.execute(ISSUE_PASS, List.of(entryKey(eventId, entryHash), passKey(passHash)),
                pass, Long.toString(expiresAtMillis), eventId + "|" + phone + "|" + expiresAtMillis,
                Long.toString(passTtl.toMillis()), Long.toString(entryTtl.toMillis()));
        if (result.size() < 3) {
            throw new IllegalStateException("The queue's pass script answered nothing");
        }
        return new IssuedPass(String.valueOf(result.get(0)), Long.parseLong(String.valueOf(result.get(1))),
                "1".equals(String.valueOf(result.get(2))));
    }

    public record IssuedPass(String pass, long expiresAt, boolean newlyIssued) {
    }

    public Optional<Pass> pass(String passHash) {
        String value = redis.opsForValue().get(passKey(passHash));
        if (value == null) {
            return Optional.empty();
        }
        String[] parts = value.split("\\|", 3);
        if (parts.length != 3) {
            return Optional.empty();
        }
        return Optional.of(new Pass(UUID.fromString(parts[0]), parts[1], Long.parseLong(parts[2])));
    }

    /**
     * Moves the event's line forward by {@code ratePerMinute} for the time
     * since the last move (at most a minute, so a stalled job never lets a
     * flood through), never past the line's size. A rate of 0 only records
     * the moment. Returns how many places have been let through.
     */
    public double advance(UUID eventId, int ratePerMinute, long nowMillis, Config config, Duration ttl) {
        String value = redis.execute(ADVANCE,
                List.of(admittedKey(eventId), tickKey(eventId), lineKey(eventId), confKey(eventId)),
                Integer.toString(ratePerMinute), Long.toString(nowMillis), Long.toString(ttl.toMillis()),
                Integer.toString(config.ratePerMinute()),
                config.opensAt() == null ? "" : Long.toString(config.opensAt()));
        return Double.parseDouble(value);
    }

    /** The events with a live queue. */
    public Set<UUID> queuedEvents() {
        Set<String> members = redis.opsForSet().members(EVENTS_KEY);
        Set<UUID> ids = new HashSet<>();
        if (members != null) {
            for (String member : members) {
                try {
                    ids.add(UUID.fromString(member));
                } catch (IllegalArgumentException ignored) {
                    // Not one of ours.
                }
            }
        }
        return ids;
    }

    public void forgetEvent(UUID eventId) {
        redis.opsForSet().remove(EVENTS_KEY, eventId.toString());
    }

    static String lineKey(UUID eventId) {
        return "bq:{" + eventId + "}:line";
    }

    static String seqKey(UUID eventId) {
        return "bq:{" + eventId + "}:seq";
    }

    static String admittedKey(UUID eventId) {
        return "bq:{" + eventId + "}:admitted";
    }

    static String tickKey(UUID eventId) {
        return "bq:{" + eventId + "}:tick";
    }

    static String confKey(UUID eventId) {
        return "bq:{" + eventId + "}:conf";
    }

    static String phoneKey(UUID eventId, String phone) {
        return "bq:{" + eventId + "}:phone:" + phone;
    }

    static String entryKey(UUID eventId, String entryHash) {
        return "bq:{" + eventId + "}:entry:" + entryHash;
    }

    static String passKey(String passHash) {
        return "bq:pass:" + passHash;
    }
}
