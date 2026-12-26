package com.innbucks.userservice.integration;

import com.innbucks.userservice.dto.LoginRequestDTO;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.security.AuthChannel;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.JdbcLoginLockoutStore;
import com.innbucks.userservice.service.LoginLockoutStore;
import com.innbucks.userservice.service.OtpService;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TIC-186 (owner decision, 2026-12-16), against real Postgres:
 * <ul>
 *   <li>seven wrong passwords lock the account for the address they came from,
 *       and the owner still signs in from another;</li>
 *   <li>wrong passwords and wrong codes sent at once are each counted (the old
 *       read-modify-write let a burst read the same count and write it back).</li>
 * </ul>
 * Through {@link AuthService} rather than HTTP: the login limiter's per-account
 * bucket (five a minute per address) would answer 429 before the seventh strike.
 */
class LoginLockoutPerAddressPostgresIT extends SessionRevocationItSupport {

    private static final int THREADS = 16;

    @Autowired AuthService authService;
    @Autowired JdbcLoginLockoutStore lockouts;
    @Autowired OtpService otpService;
    @Autowired OtpRepository otps;
    @Autowired OtpHasher hasher;

    private static LoginRequestDTO request(String email, String password) {
        LoginRequestDTO r = new LoginRequestDTO();
        r.setIdentifier(email);
        r.setPassword(password);
        return r;
    }

    private void login(User user, String password, AuditContext from) {
        authService.login(request(user.getEmail(), password), DEVICE, null, AuthChannel.WEB, from);
    }

    private static AuditContext from(String address) {
        return new AuditContext(address, "it", "ip:" + address);
    }

    @Test
    @DisplayName("seven wrong passwords lock one address; the owner signs in from another")
    void aLock_isPerAddress() {
        User user = customer();
        AuditContext attacker = from("203.0.113." + (1 + (int) (Math.random() * 250)));
        AuditContext owner = from("198.51.100." + (1 + (int) (Math.random() * 250)));

        for (int i = 0; i < 7; i++) {
            assertThatThrownBy(() -> login(user, "wrong-Pass-1", attacker))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class);
        }
        assertThatThrownBy(() -> login(user, PASSWORD, attacker))
                .isInstanceOf(AuthService.AccountLockedException.class);

        login(user, PASSWORD, owner);

        LoginLockoutStore.State attackerState = lockouts.find(user.getId(), attacker.addressKey()).orElseThrow();
        assertThat(attackerState.lockedAt(Instant.now())).isTrue();
        assertThat(lockouts.find(user.getId(), owner.addressKey())).isEmpty();
        assertThat(users.findById(user.getId()).orElseThrow().getLockedUntil()).isNull();
        assertThat(lockouts.summary(user.getId(), Instant.now()).lockedUntil()).isNotNull();

        lockouts.clearAll(user.getId());
        assertThat(lockouts.find(user.getId(), attacker.addressKey())).isEmpty();
    }

    @Test
    @DisplayName("wrong passwords sent at once are each counted, and only one of them locks")
    void concurrentStrikes_areEachCounted() throws Exception {
        User user = customer();
        String address = "ip:192.0.2." + (1 + (int) (Math.random() * 250));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<LoginLockoutStore.Strike>> results = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return tx().execute(s -> lockouts.strike(user.getId(), address, Instant.now(), 7,
                            Duration.ofMinutes(30)));
                }));
            }
            start.countDown();
            int locked = 0;
            for (Future<LoginLockoutStore.Strike> f : results) {
                if (f.get(30, TimeUnit.SECONDS).justLocked()) locked++;
            }
            assertThat(locked).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(lockouts.find(user.getId(), address).orElseThrow().failedAttempts()).isEqualTo(THREADS);
    }

    @Test
    @DisplayName("an ended lock restarts the count at one")
    void anEndedLock_restartsTheCount() {
        User user = customer();
        String address = "ip:192.0.2.77";
        Instant past = Instant.now().minus(1, ChronoUnit.HOURS);
        for (int i = 0; i < 7; i++) {
            Instant at = past;
            tx().executeWithoutResult(s -> lockouts.strike(user.getId(), address, at, 7, Duration.ofMinutes(30)));
        }
        assertThat(lockouts.hasLiveStrikes(user.getId(), past.plusSeconds(60))).isTrue();
        assertThat(lockouts.hasLiveStrikes(user.getId(), Instant.now())).isFalse();
        LoginLockoutStore.Strike next = tx().execute(s ->
                lockouts.strike(user.getId(), address, Instant.now(), 7, Duration.ofMinutes(30)));
        assertThat(next.attempts()).isEqualTo(1);
        assertThat(next.lockedUntil()).isNull();
        assertThat(lockouts.purgeIdleBefore(Instant.now().plusSeconds(60), Instant.now())).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("wrong reset codes sent at once each count: the code dies after three")
    void concurrentWrongCodes_areEachCounted() throws Exception {
        User user = customer();
        String key = user.getEmail();
        tx().executeWithoutResult(s -> {
            otps.deleteByPhoneNumber(key);
            otps.save(Otp.builder().phoneNumber(key).code(hasher.hash("482913"))
                    .createdAt(Instant.now()).expiresAt(Instant.now().plus(5, ChronoUnit.MINUTES)).build());
        });
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                String guess = "00000" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return otpService.verifyPasswordResetOtp(key, guess);
                }));
            }
            start.countDown();
            for (Future<Boolean> f : results) {
                assertThat(f.get(30, TimeUnit.SECONDS)).isFalse();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(otps.findByPhoneNumber(key)).isEmpty();
        assertThat(otpService.verifyPasswordResetOtp(key, "482913")).isFalse();
    }
}
