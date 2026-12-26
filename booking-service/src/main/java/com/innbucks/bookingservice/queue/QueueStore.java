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
 * {@code noeviction}): a key with no TTL would never leave. And the queue has a
 * size ({@link Limits}): a place is only taken while there is room for it, and
 * one whose turn is over makes room ({@link #giveUpPastTurns}).
 *
 * <p>Per event {@code E}:
 * <ul>
 *   <li>{@code bq:{E}:line}: a sorted set of entries (by the SHA-256 of their
 *       queue token). Anyone who joins before the open gets a random score in
 *       [0, 1), so the open shuffles them; after the open, {@code 1 + seq}, so
 *       it is first come, first served. A place never moves back: what is ever
 *       taken out is a join that nobody got an answer to ({@link #leave}) and a
 *       place whose turn is over.</li>
 *   <li>{@code bq:{E}:admitted}: how many of the places in the line have been
 *       let through (a decimal), moved by {@link #advance} at the event's rate
 *       and never past the line's size. A place whose rank is below it may take
 *       a pass. Taking a place out from below it lowers it by one, so nobody
 *       else's place changes.</li>
 *   <li>{@code bq:{E}:phone:{phone}}: the phone's entry (one place per phone).</li>
 *   <li>{@code bq:{E}:entry:{hash}}: the entry's phone, when it joined and,
 *       once admitted, its pass and the pass's end.</li>
 *   <li>{@code bq:{E}:conf}: the rate and opening the status read uses, so a
 *       status read never asks event-service; {@code turns} and
 *       {@code turnsAt}, how many places had had their turn at a moment, from
 *       which {@link #giveUpPastTurns} works; and {@code closedAt}, since when
 *       the event is not on sale.</li>
 * </ul>
 * And {@code bq:pass:{hash}} names a pass's event and phone; {@code bq:events}
 * lists the events with a live queue, for the admission job.
 */
@Component
public class QueueStore {

    static final String EVENTS_KEY = "bq:events";

    /** A key many buyers share keeps the longest life any of them needs. */
    private static final String EXTEND = """
            local function extend(key, ms)
              if redis.call('PTTL', key) < tonumber(ms) then redis.call('PEXPIRE', key, ms) end
            end
            """;

    /** Takes away a place's own keys; the phone's only while it still names the place. {@code ARGV[1]} = the event's. */
    private static final String DROP = """
            local function drop(place, phone)
              redis.call('DEL', ARGV[1] .. ':entry:' .. place)
              if phone and redis.call('GET', ARGV[1] .. ':phone:' .. phone) == place then
                redis.call('DEL', ARGV[1] .. ':phone:' .. phone)
              end
            end
            """;

    private static final DefaultRedisScript<List> JOIN = new DefaultRedisScript<>(EXTEND + """
            local existing = redis.call('GET', KEYS[1])
            if existing and existing ~= ARGV[1] then return {'EXISTS', existing} end
            if existing == ARGV[1] then return {'SAME', existing} end
            local line = redis.call('ZCARD', KEYS[2])
            local through = math.floor(tonumber(redis.call('GET', KEYS[7]) or '0'))
            if line - through >= tonumber(ARGV[10]) then return {'FULL', ARGV[1]} end
            local places = line
            for _, event in ipairs(redis.call('SMEMBERS', KEYS[5])) do
              if event ~= ARGV[9] then places = places + redis.call('ZCARD', 'bq:{' .. event .. '}:line') end
            end
            if places >= tonumber(ARGV[11]) then return {'FULL', ARGV[1]} end
            local score
            if ARGV[4] == 'pre' then
              score = ARGV[5]
            else
              score = 1 + redis.call('INCR', KEYS[3])
              extend(KEYS[3], ARGV[3])
            end
            redis.call('ZADD', KEYS[2], score, ARGV[1])
            extend(KEYS[2], ARGV[3])
            redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
            redis.call('HSET', KEYS[4], 'phone', ARGV[2], 'joinedAt', ARGV[6])
            redis.call('PEXPIRE', KEYS[4], ARGV[3])
            redis.call('SADD', KEYS[5], ARGV[9])
            extend(KEYS[5], ARGV[3])
            redis.call('HSET', KEYS[6], 'rate', ARGV[7], 'opensAt', ARGV[8])
            extend(KEYS[6], ARGV[3])
            return {'JOINED', ARGV[1]}
            """, List.class);

    /** Read together, or a place given up in between would show the buyer further back than they are. */
    private static final DefaultRedisScript<List> PLACE = new DefaultRedisScript<>("""
            local rank = redis.call('ZRANK', KEYS[1], ARGV[1])
            if not rank then return {} end
            return {tostring(rank), redis.call('GET', KEYS[2]) or '0'}
            """, List.class);

    private static final DefaultRedisScript<List> ISSUE_PASS = new DefaultRedisScript<>("""
            if redis.call('HEXISTS', KEYS[1], 'phone') == 0 then return {'GONE'} end
            local pass = redis.call('HGET', KEYS[1], 'pass')
            if pass then return {pass, redis.call('HGET', KEYS[1], 'passExpiresAt'), '0'} end
            redis.call('HSET', KEYS[1], 'pass', ARGV[1], 'passExpiresAt', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[5])
            redis.call('SET', KEYS[2], ARGV[3], 'PX', ARGV[4])
            return {ARGV[1], ARGV[2], '1'}
            """, List.class);

    private static final DefaultRedisScript<String> ADVANCE = new DefaultRedisScript<>(EXTEND + """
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
            redis.call('HDEL', KEYS[4], 'closedAt')
            if tonumber(ARGV[1]) == 0 then redis.call('HDEL', KEYS[4], 'turns', 'turnsAt') end
            extend(KEYS[4], ARGV[3])
            extend(KEYS[3], ARGV[3])
            extend(KEYS[5], ARGV[3])
            return tostring(admitted)
            """, String.class);

    private static final DefaultRedisScript<List> GIVE_UP_PAST_TURNS = new DefaultRedisScript<>(DROP + """
            local now, skip, batch = tonumber(ARGV[2]), tonumber(ARGV[4]), tonumber(ARGV[5])
            local admitted = tonumber(redis.call('GET', KEYS[2]) or '0')
            local turns = tonumber(redis.call('HGET', KEYS[3], 'turns') or '0')
            local since = tonumber(redis.call('HGET', KEYS[3], 'turnsAt') or ARGV[2])
            if turns > 0 and now - since < tonumber(ARGV[3]) then return {'0', '0', '1'} end
            local gone, kept = 0, 0
            if turns > skip then
              for _, place in ipairs(redis.call('ZRANGE', KEYS[1], skip, math.min(turns, skip + batch) - 1)) do
                local entry = redis.call('HMGET', ARGV[1] .. ':entry:' .. place, 'phone', 'joinedAt', 'passExpiresAt')
                if (entry[3] and tonumber(entry[3]) > now) or (entry[2] and tonumber(entry[2]) > since) then
                  kept = kept + 1
                else
                  drop(place, entry[1])
                  redis.call('ZREM', KEYS[1], place)
                  gone = gone + 1
                end
              end
              admitted = math.max(0, admitted - gone)
              turns = turns - gone
              redis.call('SET', KEYS[2], tostring(admitted), 'PX', ARGV[6])
              redis.call('HSET', KEYS[3], 'turns', turns)
            end
            if gone + kept == batch and turns > skip + kept then return {tostring(gone), tostring(kept), '0'} end
            redis.call('HSET', KEYS[3], 'turns', math.floor(admitted), 'turnsAt', ARGV[2])
            return {tostring(gone), tostring(kept), '1'}
            """, List.class);

    private static final DefaultRedisScript<List> CLOSE = new DefaultRedisScript<>(EXTEND + DROP + """
            local since = redis.call('HGET', KEYS[1], 'closedAt')
            if not since then
              redis.call('HSET', KEYS[1], 'closedAt', ARGV[2])
              extend(KEYS[1], ARGV[5])
              since = ARGV[2]
            end
            if tonumber(ARGV[2]) - tonumber(since) < tonumber(ARGV[3]) then return {'0', '0', '1'} end
            local places = redis.call('ZRANGE', KEYS[2], 0, tonumber(ARGV[4]) - 1)
            for _, place in ipairs(places) do
              drop(place, redis.call('HGET', ARGV[1] .. ':entry:' .. place, 'phone'))
            end
            if #places > 0 then redis.call('ZREMRANGEBYRANK', KEYS[2], 0, #places - 1) end
            if redis.call('EXISTS', KEYS[2]) == 1 then return {tostring(#places), '0', '0'} end
            redis.call('DEL', KEYS[1], KEYS[3], KEYS[4], KEYS[5])
            redis.call('SREM', KEYS[6], ARGV[6])
            return {tostring(#places), '0', '1'}
            """, List.class);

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

    /** What a join found: a new place, the caller's own, another token's for the phone, or no room. */
    public enum JoinOutcome { JOINED, SAME, EXISTS, FULL }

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

    /** How many may wait in one event's line, and how many places every event's have together. */
    public record Limits(int waiting, int places) {
    }

    /** Where a place is in the line (0 = first), and how many places have been let through. */
    public record Place(long rank, double admitted) {
    }

    /**
     * One step of giving places up: how many went, how many it looked at and
     * left, and whether there is nothing more to do for now.
     */
    public record Step(int given, int kept, boolean done) {
    }

    /**
     * Joins the line, if there is room. {@code preOpenScore} is the random place
     * of a joiner before the open, or null after it (first come, first served).
     */
    public Join join(UUID eventId, String phone, String entryHash, Double preOpenScore, long nowMillis,
                     Config config, Limits limits, Duration ttl) {
        List<?> result = redis.execute(JOIN,
                List.of(phoneKey(eventId, phone), lineKey(eventId), seqKey(eventId), entryKey(eventId, entryHash),
                        EVENTS_KEY, confKey(eventId), admittedKey(eventId)),
                entryHash, phone, Long.toString(ttl.toMillis()), preOpenScore == null ? "post" : "pre",
                preOpenScore == null ? "0" : Double.toString(preOpenScore), Long.toString(nowMillis),
                Integer.toString(config.ratePerMinute()),
                config.opensAt() == null ? "" : Long.toString(config.opensAt()), eventId.toString(),
                Integer.toString(limits.waiting()), Integer.toString(limits.places()));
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

    /** The entry's place in the line, or empty when it is not in it. */
    public Optional<Place> place(UUID eventId, String entryHash) {
        List<?> result = redis.execute(PLACE, List.of(lineKey(eventId), admittedKey(eventId)), entryHash);
        return result.isEmpty() ? Optional.empty()
                : Optional.of(new Place(Long.parseLong(String.valueOf(result.get(0))),
                        Double.parseDouble(String.valueOf(result.get(1)))));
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
     * given. Returns the pass, its end, and whether it was given now; empty
     * when the entry is not there any more.
     */
    public Optional<IssuedPass> issuePass(UUID eventId, String entryHash, String phone, String pass, String passHash,
                                long expiresAtMillis, Duration passTtl, Duration entryTtl) {
        List<?> result = redis.execute(ISSUE_PASS, List.of(entryKey(eventId, entryHash), passKey(passHash)),
                pass, Long.toString(expiresAtMillis), eventId + "|" + phone + "|" + expiresAtMillis,
                Long.toString(passTtl.toMillis()), Long.toString(entryTtl.toMillis()));
        if (result.isEmpty()) {
            throw new IllegalStateException("The queue's pass script answered nothing");
        }
        return result.size() < 3 ? Optional.empty()
                : Optional.of(new IssuedPass(String.valueOf(result.get(0)),
                        Long.parseLong(String.valueOf(result.get(1))), "1".equals(String.valueOf(result.get(2)))));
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
     * the moment, and starts every turn that has come afresh: nobody can book
     * meanwhile. Returns how many places have been let through.
     */
    public double advance(UUID eventId, int ratePerMinute, long nowMillis, Config config, Duration ttl) {
        String value = redis.execute(ADVANCE,
                List.of(admittedKey(eventId), tickKey(eventId), lineKey(eventId), confKey(eventId), EVENTS_KEY),
                Integer.toString(ratePerMinute), Long.toString(nowMillis), Long.toString(ttl.toMillis()),
                Integer.toString(config.ratePerMinute()),
                config.opensAt() == null ? "" : Long.toString(config.opensAt()));
        return Double.parseDouble(value);
    }

    /**
     * Takes out places whose turn came more than {@code turnTtl} ago, except
     * those whose pass is still good; one step looks at {@code batch} of them,
     * past the {@code skip} that earlier steps left. When every place of a
     * round has been looked at, the next round's are those whose turn has come
     * by now, so a place goes between one and two {@code turnTtl} after its
     * turn. Everybody else keeps their place.
     */
    public Step giveUpPastTurns(UUID eventId, long nowMillis, Duration turnTtl, int skip, int batch, Duration ttl) {
        return step(redis.execute(GIVE_UP_PAST_TURNS,
                List.of(lineKey(eventId), admittedKey(eventId), confKey(eventId)),
                eventKeys(eventId), Long.toString(nowMillis), Long.toString(turnTtl.toMillis()),
                Integer.toString(skip), Integer.toString(batch), Long.toString(ttl.toMillis())));
    }

    /**
     * For an event that is not on sale: {@code keep} after the first call,
     * takes its places out, {@code batch} a step, and with the last one
     * everything else it had. Nothing before then: it may be put right.
     */
    public Step close(UUID eventId, long nowMillis, Duration keep, int batch, Duration ttl) {
        return step(redis.execute(CLOSE,
                List.of(confKey(eventId), lineKey(eventId), seqKey(eventId), admittedKey(eventId), tickKey(eventId),
                        EVENTS_KEY),
                eventKeys(eventId), Long.toString(nowMillis), Long.toString(keep.toMillis()),
                Integer.toString(batch), Long.toString(ttl.toMillis()), eventId.toString()));
    }

    private static Step step(List<?> result) {
        return new Step(Integer.parseInt(String.valueOf(result.get(0))),
                Integer.parseInt(String.valueOf(result.get(1))), "1".equals(String.valueOf(result.get(2))));
    }

    /** The events with places in Redis. */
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

    /** What every key of the event begins with. */
    static String eventKeys(UUID eventId) {
        return "bq:{" + eventId + "}";
    }

    static String lineKey(UUID eventId) {
        return eventKeys(eventId) + ":line";
    }

    static String seqKey(UUID eventId) {
        return eventKeys(eventId) + ":seq";
    }

    static String admittedKey(UUID eventId) {
        return eventKeys(eventId) + ":admitted";
    }

    static String tickKey(UUID eventId) {
        return eventKeys(eventId) + ":tick";
    }

    static String confKey(UUID eventId) {
        return eventKeys(eventId) + ":conf";
    }

    static String phoneKey(UUID eventId, String phone) {
        return eventKeys(eventId) + ":phone:" + phone;
    }

    static String entryKey(UUID eventId, String entryHash) {
        return eventKeys(eventId) + ":entry:" + entryHash;
    }

    static String passKey(String passHash) {
        return "bq:pass:" + passHash;
    }
}
