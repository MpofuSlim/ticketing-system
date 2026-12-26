package com.innbucks.userservice.integration;

import com.innbucks.userservice.dto.ChangePasswordRequestDTO;
import com.innbucks.userservice.dto.LoginRequestDTO;
import com.innbucks.userservice.entity.AuditEvent;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.AuditEventRepository;
import com.innbucks.userservice.security.AuthChannel;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.AuditEventType;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.AuthService.PasswordChangeException;
import com.innbucks.userservice.service.LoginLockoutStore;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /auth/change-password} allows as many wrong current passwords as
 * sign-in does, then stops for the lockout window, against real Postgres:
 * each try is counted for good although the request is refused, a burst is
 * counted before anything is compared, and the lock stops the password change
 * alone. The first two go through {@link AuthService}: over HTTP the per-address
 * limit answers 429 before the seventh try.
 */
class ChangePasswordLimitsPostgresIT extends SessionRevocationItSupport {

    private static final String NEW_PASSWORD = "Fresh-Start-91-Pass";
    private static final int ALLOWED = 7;

    @Autowired private AuthService authService;
    @Autowired private LoginLockoutStore lockouts;
    @Autowired private AuditEventRepository auditEvents;

    private static AuditContext somewhere() {
        String address = address();
        return new AuditContext(address, "it", "ip:" + address);
    }

    private static String address() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "41." + r.nextInt(100, 200) + "." + r.nextInt(256) + "." + r.nextInt(1, 255);
    }

    private String signedIn(User user, String password) {
        LoginRequestDTO request = new LoginRequestDTO();
        request.setIdentifier(user.getEmail());
        request.setPassword(password);
        return authService.login(request, DEVICE, null, AuthChannel.WEB, somewhere()).getToken();
    }

    private void change(String token, String current) {
        ChangePasswordRequestDTO request = new ChangePasswordRequestDTO();
        request.setCurrentPassword(current);
        request.setNewPassword(NEW_PASSWORD);
        authService.changePassword(token, request, somewhere());
    }

    private ResultActions changeOverHttp(String token, String address) throws Exception {
        return mockMvc.perform(post("/auth/change-password")
                .header("Authorization", "Bearer " + token).header("X-Real-IP", address)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "currentPassword", "Not-The-Password-1", "newPassword", NEW_PASSWORD))));
    }

    private long wrongTriesOnRecord(User user) {
        return auditEvents.findAll().stream()
                .filter(e -> AuditEventType.AUTH_PASSWORD_CHANGE_FAILURE.name().equals(e.getEventType()))
                .map(AuditEvent::getActorId)
                .filter(String.valueOf(user.getId())::equals)
                .count();
    }

    private String storedPassword(User user) {
        return users.findById(user.getId()).orElseThrow().getPassword();
    }

    @Test
    @DisplayName("seven wrong current passwords stop the change, even with the right one; sign-in still works")
    void theLock_stopsTheChangeAlone() {
        User user = customer();
        String token = signedIn(user, PASSWORD);

        for (int i = 1; i < ALLOWED; i++) {
            assertThatThrownBy(() -> change(token, "Not-The-Password-1"))
                    .isInstanceOf(PasswordChangeException.class);
        }
        assertThatThrownBy(() -> change(token, "Not-The-Password-1"))
                .isInstanceOfSatisfying(AuthService.AccountLockedException.class,
                        e -> assertThat(e.getLockedUntil()).isAfter(Instant.now().plusSeconds(25 * 60)));
        assertThatThrownBy(() -> change(token, PASSWORD))
                .isInstanceOf(AuthService.AccountLockedException.class);
        assertThat(wrongTriesOnRecord(user)).isEqualTo(ALLOWED);
        assertThat(passwordEncoder.matches(PASSWORD, storedPassword(user))).isTrue();

        // The owner signs in as normal, the sign-in screens show no lock, and
        // support can still see there is something to lift.
        assertThat(signedIn(user, PASSWORD)).isNotBlank();
        assertThat(lockouts.summary(user.getId(), Instant.now())).isEqualTo(LoginLockoutStore.Summary.NONE);
        assertThat(lockouts.hasLiveStrikes(user.getId(), Instant.now())).isTrue();
        lockouts.clearAll(user.getId());
        assertThat(lockouts.hasLiveStrikes(user.getId(), Instant.now())).isFalse();
    }

    @Test
    @DisplayName("wrong current passwords sent at once: no more of them are compared than one after another")
    void aBurst_isCountedBeforeAnythingIsCompared() throws Exception {
        User user = customer();
        String token = signedIn(user, PASSWORD);
        int threads = 12;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        int refusedAsWrong = 0;
        int refusedAsLocked = 0;
        try {
            List<Future<Class<?>>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        change(token, "Not-The-Password-1");
                        return null;
                    } catch (PasswordChangeException | AuthService.AccountLockedException e) {
                        return e.getClass();
                    }
                }));
            }
            start.countDown();
            for (Future<Class<?>> f : results) {
                Class<?> answer = f.get(60, TimeUnit.SECONDS);
                if (PasswordChangeException.class.equals(answer)) refusedAsWrong++;
                if (AuthService.AccountLockedException.class.equals(answer)) refusedAsLocked++;
            }
        } finally {
            pool.shutdownNow();
        }
        // One row per password compared: the seventh is the one that locks.
        assertThat(wrongTriesOnRecord(user)).isEqualTo(ALLOWED);
        assertThat(refusedAsWrong).isEqualTo(ALLOWED - 1);
        assertThat(refusedAsLocked).isEqualTo(threads - ALLOWED + 1);
    }

    @Test
    @DisplayName("the right current password changes it, clears the count and ends the session it came from")
    void theRightOne_changesThePassword() {
        User user = customer();
        String token = signedIn(user, PASSWORD);
        assertThatThrownBy(() -> change(token, "Not-The-Password-1")).isInstanceOf(PasswordChangeException.class);

        change(token, PASSWORD);

        assertThat(passwordEncoder.matches(NEW_PASSWORD, storedPassword(user))).isTrue();
        assertThat(lockouts.hasLiveStrikes(user.getId(), Instant.now())).isFalse();
        assertThat(liveRefreshTokens(user.getId())).isZero();
        assertThatThrownBy(() -> change(token, NEW_PASSWORD))
                .isInstanceOf(PasswordChangeException.class).hasMessage("Token revoked");
        assertThat(signedIn(user, NEW_PASSWORD)).isNotBlank();
    }

    @Test
    @DisplayName("over HTTP: five tries a minute from one address, then 429; from others, 423 once it locks")
    void overHttp_429ThenTheLock() throws Exception {
        User user = customer();
        String token = signedIn(user, PASSWORD);
        String oneAddress = address();
        for (int i = 0; i < 5; i++) {
            changeOverHttp(token, oneAddress).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Current password does not match"));
        }
        changeOverHttp(token, oneAddress).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.data.retryAfterSeconds").isNumber());

        changeOverHttp(token, address()).andExpect(status().isBadRequest());
        changeOverHttp(token, address()).andExpect(status().isLocked())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("423 LOCKED"))
                .andExpect(jsonPath("$.message").value(AuthService.PASSWORD_CHANGE_LOCKED_MESSAGE))
                .andExpect(jsonPath("$.data.retryAfterSeconds").isNumber())
                .andExpect(jsonPath("$.data.lockedUntil").isNotEmpty());
        assertThat(passwordEncoder.matches(PASSWORD, storedPassword(user))).isTrue();
    }
}
