package com.innbucks.userservice.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link LoginLockoutStore} in one JVM's memory, for an {@link AuthService}
 * built with {@code new} in a plain unit test. Never a bean: the cell runs
 * {@link JdbcLoginLockoutStore}, whose counts every replica shares.
 */
public class InMemoryLoginLockoutStore implements LoginLockoutStore {

    private record Key(long userId, String address) {
    }

    private final Map<Key, State> rows = new ConcurrentHashMap<>();

    /** Seeds a row as a test needs it. */
    public void put(long userId, String addressKey, State state) {
        rows.put(new Key(userId, LoginLockoutStore.normalise(addressKey)), state);
    }

    @Override
    public Optional<State> find(long userId, String addressKey) {
        return Optional.ofNullable(rows.get(new Key(userId, LoginLockoutStore.normalise(addressKey))));
    }

    @Override
    public Strike strike(long userId, String addressKey, Instant now, int max, Duration lockFor) {
        State next = rows.compute(new Key(userId, LoginLockoutStore.normalise(addressKey)), (k, cur) -> {
            int attempts = (cur == null || cur.lockElapsedAt(now)) ? 1 : cur.failedAttempts() + 1;
            return new State(attempts, attempts >= max ? now.plus(lockFor) : null);
        });
        return new Strike(next.failedAttempts(), next.lockedUntil(), next.failedAttempts() == max);
    }

    @Override
    public void clear(long userId, String addressKey) {
        rows.remove(new Key(userId, LoginLockoutStore.normalise(addressKey)));
    }

    @Override
    public void clearAll(long userId) {
        rows.keySet().removeIf(k -> k.userId() == userId);
    }

    @Override
    public Summary summary(long userId, Instant now) {
        Instant locked = null;
        int attempts = 0;
        for (Map.Entry<Key, State> e : rows.entrySet()) {
            if (e.getKey().userId() != userId || MFA_STEP.equals(e.getKey().address())
                    || CHANGE_PASSWORD_STEP.equals(e.getKey().address())) continue;
            State s = e.getValue();
            if (s.lockedAt(now) && (locked == null || s.lockedUntil().isAfter(locked))) locked = s.lockedUntil();
            if (!s.lockElapsedAt(now)) attempts = Math.max(attempts, s.failedAttempts());
        }
        return new Summary(locked, attempts);
    }

    @Override
    public boolean hasLiveStrikes(long userId, Instant now) {
        return rows.entrySet().stream()
                .anyMatch(e -> e.getKey().userId() == userId && !e.getValue().lockElapsedAt(now));
    }

    @Override
    public int purgeIdleBefore(Instant before, Instant now) {
        return 0;
    }
}
