package com.innbucks.userservice.integration;

import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.testsupport.StaffItSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-88: a wrong password-reset code stays counted, and three of them void the
 * code, through the real {@code POST /auth/reset-password} against real
 * Postgres. Before the fix the count was written inside {@code resetPassword}'s
 * transaction and rolled back with the "Invalid or expired code" refusal, so the
 * right code still worked after any number of wrong ones.
 */
class PasswordResetWrongGuessesPostgresIT extends StaffItSupport {

    private static final String RIGHT = "482913";
    private static final String NEW_PASSWORD = "Reset-Works-7q-Pass";

    @Autowired OtpRepository otps;
    @Autowired OtpHasher hasher;

    private void plantCode(String key) {
        tx().executeWithoutResult(s -> {
            otps.deleteByPhoneNumber(key);
            otps.save(Otp.builder().phoneNumber(key).code(hasher.hash(RIGHT))
                    .createdAt(Instant.now())
                    .expiresAt(Instant.now().plus(5, ChronoUnit.MINUTES))
                    .build());
        });
    }

    private ResultActions reset(String email, String code) throws Exception {
        return mockMvc.perform(post("/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "email", email, "otp", code,
                        "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD))));
    }

    @Test
    @DisplayName("a wrong reset code is counted although the reset is refused")
    void oneWrongCode_isCounted() throws Exception {
        User user = customer();
        plantCode(user.getEmail());

        reset(user.getEmail(), "000000").andExpect(status().isBadRequest());

        assertThat(otps.findByPhoneNumber(user.getEmail()).orElseThrow().getFailedAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("three wrong reset codes void the code: the right one no longer sets the password")
    void threeWrongCodes_voidTheCode() throws Exception {
        User user = customer();
        String before = user.getPassword();
        plantCode(user.getEmail());

        reset(user.getEmail(), "000000").andExpect(status().isBadRequest());
        reset(user.getEmail(), "111111").andExpect(status().isBadRequest());
        reset(user.getEmail(), "222222").andExpect(status().isBadRequest());

        assertThat(otps.findByPhoneNumber(user.getEmail())).isEmpty();
        reset(user.getEmail(), RIGHT).andExpect(status().isBadRequest());
        assertThat(users.findById(user.getId()).orElseThrow().getPassword()).isEqualTo(before);
    }

    @Test
    @DisplayName("the right code, first time, still sets the password")
    void rightCode_stillResets() throws Exception {
        User user = customer();
        plantCode(user.getEmail());

        reset(user.getEmail(), RIGHT).andExpect(status().isOk());

        assertThat(passwordEncoder.matches(NEW_PASSWORD,
                users.findById(user.getId()).orElseThrow().getPassword())).isTrue();
        assertThat(otps.findByPhoneNumber(user.getEmail())).isEmpty();
    }
}
