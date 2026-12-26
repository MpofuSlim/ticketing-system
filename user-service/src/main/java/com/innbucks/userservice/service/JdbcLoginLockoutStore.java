package com.innbucks.userservice.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * {@link LoginLockoutStore} on the {@code login_lockouts} table (V59).
 *
 * <p>Runs on the caller's transaction (JdbcTemplate joins the JPA
 * transaction's connection), so the password step's {@code noRollbackFor}
 * keeps a strike committed when the login answers 400.
 *
 * <p><b>No {@code @SchedulerLock} on the purge</b> (the CLAUDE.md replica
 * rule): user-service has no ShedLock, and the purge is one idempotent
 * {@code DELETE} of rows idle for a day whose lock has ended. Two replicas
 * running it at once serialise on the row locks and the second finds nothing.
 */
@Component
@Slf4j
public class JdbcLoginLockoutStore implements LoginLockoutStore {

    /** How long a row may sit untouched (and unlocked) before the purge takes it. */
    static final Duration IDLE = Duration.ofDays(1);

    private static final String STRIKE_SQL = """
            INSERT INTO login_lockouts (user_id, address_key, failed_attempts, locked_until, updated_at)
            VALUES (?, ?, 1, CASE WHEN 1 >= ? THEN CAST(? AS TIMESTAMPTZ) END, CAST(? AS TIMESTAMPTZ))
            ON CONFLICT (user_id, address_key) DO UPDATE SET
              failed_attempts = CASE
                  WHEN login_lockouts.locked_until IS NOT NULL AND login_lockouts.locked_until <= EXCLUDED.updated_at
                      THEN 1
                  ELSE login_lockouts.failed_attempts + 1 END,
              locked_until = CASE
                  WHEN (CASE
                          WHEN login_lockouts.locked_until IS NOT NULL
                               AND login_lockouts.locked_until <= EXCLUDED.updated_at THEN 1
                          ELSE login_lockouts.failed_attempts + 1 END) >= ?
                      THEN CAST(? AS TIMESTAMPTZ)
                  ELSE NULL END,
              updated_at = EXCLUDED.updated_at
            RETURNING failed_attempts, locked_until
            """;

    private final JdbcTemplate jdbc;

    public JdbcLoginLockoutStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<State> find(long userId, String addressKey) {
        List<State> rows = jdbc.query(
                "SELECT failed_attempts, locked_until FROM login_lockouts WHERE user_id = ? AND address_key = ?",
                (rs, i) -> new State(rs.getInt(1), instant(rs.getTimestamp(2))),
                userId, LoginLockoutStore.normalise(addressKey));
        return rows.stream().findFirst();
    }

    @Override
    public Strike strike(long userId, String addressKey, Instant now, int max, Duration lockFor) {
        Timestamp lockUntil = Timestamp.from(now.plus(lockFor));
        State s = jdbc.queryForObject(STRIKE_SQL,
                (rs, i) -> new State(rs.getInt(1), instant(rs.getTimestamp(2))),
                userId, LoginLockoutStore.normalise(addressKey), max, lockUntil, Timestamp.from(now),
                max, lockUntil);
        return new Strike(s.failedAttempts(), s.lockedUntil(), s.failedAttempts() == max);
    }

    @Override
    public void clear(long userId, String addressKey) {
        jdbc.update("DELETE FROM login_lockouts WHERE user_id = ? AND address_key = ?",
                userId, LoginLockoutStore.normalise(addressKey));
    }

    @Override
    public void clearAll(long userId) {
        jdbc.update("DELETE FROM login_lockouts WHERE user_id = ?", userId);
    }

    @Override
    public Summary summary(long userId, Instant now) {
        return jdbc.queryForObject("""
                        SELECT MAX(CASE WHEN locked_until > CAST(? AS TIMESTAMPTZ) THEN locked_until END),
                               COALESCE(MAX(CASE WHEN locked_until IS NULL OR locked_until > CAST(? AS TIMESTAMPTZ) THEN failed_attempts END), 0)
                        FROM login_lockouts WHERE user_id = ? AND address_key NOT IN (?, ?)
                        """,
                (rs, i) -> new Summary(instant(rs.getTimestamp(1)), rs.getInt(2)),
                Timestamp.from(now), Timestamp.from(now), userId, MFA_STEP, CHANGE_PASSWORD_STEP);
    }

    @Override
    public boolean hasLiveStrikes(long userId, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM login_lockouts
                                       WHERE user_id = ? AND (locked_until IS NULL OR locked_until > ?))
                        """,
                Boolean.class, userId, Timestamp.from(now)));
    }

    @Override
    public int purgeIdleBefore(Instant before, Instant now) {
        return jdbc.update(
                "DELETE FROM login_lockouts WHERE updated_at < ? AND (locked_until IS NULL OR locked_until <= ?)",
                Timestamp.from(before), Timestamp.from(now));
    }

    @Scheduled(cron = "${auth.login-lockout.purge-cron:0 17 3 * * *}", zone = "UTC")
    public void purge() {
        Instant now = Instant.now();
        int deleted = purgeIdleBefore(now.minus(IDLE), now);
        if (deleted > 0) {
            log.info("Login lockout purge deleted {} idle rows", deleted);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
