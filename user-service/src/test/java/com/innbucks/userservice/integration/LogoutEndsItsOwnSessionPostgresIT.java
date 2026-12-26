package com.innbucks.userservice.integration;

import com.innbucks.userservice.dto.AuthResponseDTO;
import com.innbucks.userservice.dto.LoginRequestDTO;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.security.AuthChannel;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.RefreshTokenService;
import com.innbucks.userservice.service.TokenVersionBumper;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /auth/logout} ends the account's sessions only while the token's
 * OWN session is still going (real Postgres, real tokens, the real endpoint). A
 * token can outlive its session, and then it must not end one started since.
 *
 * <p>Sign-ins go through {@link AuthService}: over HTTP the sign-in limit counts
 * every one of them against this machine's one address.
 */
class LogoutEndsItsOwnSessionPostgresIT extends SessionRevocationItSupport {

    @Autowired private AuthService authService;
    @Autowired private RefreshTokenService refreshTokens;
    @Autowired private TokenVersionBumper bumper;
    @Autowired private JdbcTemplate jdbc;

    private AuthResponseDTO signIn(User user) {
        LoginRequestDTO request = new LoginRequestDTO();
        request.setIdentifier(user.getEmail());
        request.setPassword(PASSWORD);
        return authService.login(request, DEVICE, null, AuthChannel.WEB, AuditContext.none());
    }

    /** Always the same answer, whatever the token ended. */
    private void signOut(String token) throws Exception {
        mockMvc.perform(post("/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Logout successful"));
    }

    private void assertEverySessionEnded(User user, long versionBefore) {
        assertThat(liveRefreshTokens(user.getId())).isZero();
        assertThat(liveTokenVersion(user.getId())).isGreaterThan(versionBefore);
    }

    private void assertNothingEnded(User user, long versionBefore) {
        assertThat(liveRefreshTokens(user.getId())).isEqualTo(1);
        assertThat(liveTokenVersion(user.getId())).isEqualTo(versionBefore);
    }

    @Test
    @DisplayName("the current access token ends every session; sent again after a new sign-in, it ends nothing")
    void theCurrentToken_once() throws Exception {
        User user = customer();
        AuthResponseDTO first = signIn(user);
        long version = liveTokenVersion(user.getId());

        signOut(first.getToken());
        assertEverySessionEnded(user, version);

        signIn(user);
        version = liveTokenVersion(user.getId());
        signOut(first.getToken());
        signOut(first.getRefreshToken());
        assertNothingEnded(user, version);
    }

    @Test
    @DisplayName("a refresh token from before a newer sign-in ends nothing")
    void aRefreshTokenOfAnEndedChain() throws Exception {
        User user = customer();
        String old = signIn(user).getRefreshToken();
        signIn(user);
        long version = liveTokenVersion(user.getId());

        signOut(old);

        assertNothingEnded(user, version);
    }

    @Test
    @DisplayName("a refresh token already renewed still signs its session out, whoever renewed it")
    void aRenewedRefreshToken_ofALiveChain() throws Exception {
        User user = customer();
        String first = signIn(user).getRefreshToken();
        refreshTokens.rotate(refreshTokens.rotate(first, DEVICE).refreshToken(), DEVICE);
        long version = liveTokenVersion(user.getId());

        signOut(first);

        assertEverySessionEnded(user, version);
    }

    @Test
    @DisplayName("an access token a role change ended still signs its session out")
    void anAccessToken_afterARoleChange() throws Exception {
        User user = customer();
        String token = signIn(user).getToken();
        // What a role change does: the version moves on, the refresh tokens stay.
        tx().executeWithoutResult(s -> bumper.bump(users.findById(user.getId()).orElseThrow()));
        long version = liveTokenVersion(user.getId());
        assertThat(liveRefreshTokens(user.getId())).isEqualTo(1);

        signOut(token);

        assertEverySessionEnded(user, version);
    }

    @Test
    @DisplayName("an access token from before a newer sign-in ends nothing")
    void anAccessToken_fromBeforeANewerSignIn() throws Exception {
        User user = customer();
        String old = signIn(user).getToken();
        signIn(user);
        // The second sign-in came a minute later (a token's time has no part
        // smaller than a second, so two in one second cannot be told apart).
        jdbc.update("UPDATE refresh_tokens SET created_at = created_at + interval '1 minute' "
                + "WHERE user_id = ? AND revoked_at IS NULL", user.getId());
        long version = liveTokenVersion(user.getId());

        signOut(old);

        assertNothingEnded(user, version);
    }
}
