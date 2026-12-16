package com.innbucks.userservice.integration;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.service.RefreshTokenService;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A revocation can no longer be outrun by a refresh in flight (2026-12-16, the
 * bot-abuse review). Real Postgres, the real {@link RefreshTokenService} and the
 * real repository statements; each interleaving is FORCED, not hoped for: a
 * holder connection keeps a row locked so one party stops at a known statement,
 * and {@code pg_stat_activity} says when the other is waiting.
 *
 * <p>The first and third cases fail on the code before the account lock: the
 * revocation's UPDATE started before the rotation committed, so its snapshot
 * never held the successor, and the successor stayed live after the sign-out.
 */
class RefreshRevocationRacePostgresIT extends SessionRevocationItSupport {

    @Autowired private RefreshTokenService refreshTokens;
    @Autowired private RefreshTokenRepository refreshTokenRows;
    @Autowired private DataSource dataSource;

    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    @AfterEach
    void stopPool() {
        pool.shutdownNow();
    }

    @Test
    void aSignOutWaitsForTheRotationInFlight_andRevokesItsSuccessor() throws Exception {
        User user = customer();
        String raw = refreshTokens.issueNewFamily(user, DEVICE);

        try (Connection holder = holdRefreshRow(raw)) {
            // The rotation takes the account row FOR SHARE, mints its successor, and
            // then stops at marking the presented row (the holder has it).
            Future<RefreshTokenService.Rotation> rotation = pool.submit(() -> refreshTokens.rotate(raw, DEVICE));
            awaitLockWaiters(1);

            // The sign-out starts while the rotation is in flight, and waits too
            // (for the account row; before the fix, for the presented row).
            Future<Integer> signOut = pool.submit(() -> tx().execute(s ->
                    refreshTokenRows.revokeAllForUser(user.getId(), Instant.now())));
            awaitLockWaiters(2);

            holder.rollback();
            assertThat(rotation.get(20, TimeUnit.SECONDS).refreshToken()).isNotBlank();
            signOut.get(20, TimeUnit.SECONDS);
        }
        assertThat(liveRefreshTokens(user.getId()))
                .as("the successor minted while the sign-out waited is revoked by it")
                .isZero();
    }

    @Test
    void aRotationThatStartsDuringARevocation_waits_andThenFindsItsTokenRevoked() throws Exception {
        User user = customer();
        String raw = refreshTokens.issueNewFamily(user, DEVICE);

        try (Connection revoker = dataSource.getConnection()) {
            revoker.setAutoCommit(false);
            try (PreparedStatement lock = revoker.prepareStatement(
                    "SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE")) {
                lock.setLong(1, user.getId());
                lock.executeQuery().close();
            }
            // The rotation starts while the revocation holds the account row. With
            // the fix it waits; before it, it ran straight through and minted.
            Future<RefreshTokenService.Rotation> rotation = pool.submit(() -> refreshTokens.rotate(raw, DEVICE));
            awaitLockWaitersOrDone(1, rotation);

            try (PreparedStatement revoke = revoker.prepareStatement(
                    "UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL")) {
                revoke.setLong(1, user.getId());
                revoke.executeUpdate();
            }
            revoker.commit();

            assertThatThrownBy(() -> rotation.get(20, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(RefreshTokenService.ReuseDetectedException.class);
        }
        assertThat(liveRefreshTokens(user.getId())).isZero();
    }

    @Test
    void aReplayWaitsForTheRotationInFlight_andRevokesItsSuccessor() throws Exception {
        User user = customer();
        String stolen = refreshTokens.issueNewFamily(user, DEVICE);
        String live = refreshTokens.rotate(stolen, DEVICE).refreshToken();

        try (Connection holder = holdRefreshRow(live)) {
            // The holder of the live token rotates it; it stops at marking its row.
            Future<RefreshTokenService.Rotation> rotation = pool.submit(() -> refreshTokens.rotate(live, DEVICE));
            awaitLockWaiters(1);

            // The spent copy is replayed while that rotation is in flight; it waits
            // too (for the account row; before the fix, for the live row).
            Future<RefreshTokenService.Rotation> replay = pool.submit(() -> refreshTokens.rotate(stolen, DEVICE));
            awaitLockWaiters(2);

            holder.rollback();
            assertThat(rotation.get(20, TimeUnit.SECONDS).refreshToken()).isNotBlank();
            assertThatThrownBy(() -> replay.get(20, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(RefreshTokenService.ReuseDetectedException.class);
        }
        assertThat(liveRefreshTokens(user.getId()))
                .as("the replay's revocation reaches the successor minted while it waited")
                .isZero();
    }

    @Test
    void overlappingRotationsOfOneToken_stillBothSucceed_asBefore() throws Exception {
        User user = customer();
        String raw = refreshTokens.issueNewFamily(user, DEVICE);

        try (Connection holder = holdRefreshRow(raw)) {
            Future<RefreshTokenService.Rotation> first = pool.submit(() -> refreshTokens.rotate(raw, DEVICE));
            Future<RefreshTokenService.Rotation> second = pool.submit(() -> refreshTokens.rotate(raw, DEVICE));
            // Both hold the shared lock at once and stop at the same row.
            awaitLockWaiters(2);

            holder.rollback();
            assertThat(first.get(20, TimeUnit.SECONDS).refreshToken()).isNotBlank();
            assertThat(second.get(20, TimeUnit.SECONDS).refreshToken()).isNotBlank();
        }
        // Nothing a client sees changed for a double submit: both answers work.
        assertThat(liveRefreshTokens(user.getId())).isEqualTo(2);
    }

    /** A connection holding the presented row FOR UPDATE until it is rolled back. */
    private Connection holdRefreshRow(String rawToken) throws Exception {
        Connection holder = dataSource.getConnection();
        holder.setAutoCommit(false);
        try (PreparedStatement lock = holder.prepareStatement(
                "SELECT 1 FROM refresh_tokens WHERE token_hash = ? FOR UPDATE")) {
            lock.setString(1, sha256(rawToken));
            try (ResultSet rs = lock.executeQuery()) {
                assertThat(rs.next()).as("the presented row exists").isTrue();
            }
        }
        return holder;
    }

    /** Waits until {@code count} backends of this database are blocked on a lock. */
    private void awaitLockWaiters(int count) throws Exception {
        awaitLockWaitersOrDone(count, null);
    }

    /**
     * Waits until {@code count} backends are blocked on a lock, or until
     * {@code orDone} has finished (it never blocked). Fails after 20 seconds.
     */
    private void awaitLockWaitersOrDone(int count, Future<?> orDone) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (Connection probe = dataSource.getConnection();
             PreparedStatement q = probe.prepareStatement("SELECT count(*) FROM pg_stat_activity "
                     + "WHERE wait_event_type = 'Lock' AND datname = current_database()")) {
            while (System.nanoTime() < deadline) {
                if (orDone != null && orDone.isDone()) {
                    return;
                }
                try (ResultSet rs = q.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) >= count) {
                        return;
                    }
                }
                Thread.sleep(20);
            }
        }
        throw new AssertionError(count + " backend(s) never waited on a lock");
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
