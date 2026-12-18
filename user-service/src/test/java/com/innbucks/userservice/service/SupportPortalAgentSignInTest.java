package com.innbucks.userservice.service;

import com.innbucks.userservice.dto.LoginRequestDTO;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.RoleRepository;
import com.innbucks.userservice.repository.TenantProfileRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.SupportPortalAgents;
import com.innbucks.userservice.security.TokenVersionPublisher;
import com.innbucks.userservice.testsupport.BuiltInRoleRows;
import com.innbucks.userservice.testsupport.InMemoryTokenVersionBumper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * FC-85: a bank support-portal agent's account signs in ONLY through
 * {@code POST /auth/support-portal/token}. Before the fix, forgot-password sent
 * it a code, a correct code set a password, and the password login then forced
 * 2FA enrolment with the attacker's own authenticator and minted a full support
 * session — no portal key, address or bank signature needed. Every step of that
 * path is refused here, for an account recognised by its synthetic address AND
 * for one recognised only by its {@code support_portal_agents} link.
 */
class SupportPortalAgentSignInTest {

    private static final String AGENT_EMAIL = "ag-1042@bank.support-portal.invalid";
    private static final String LINKED_EMAIL = "tariro.moyo@bank.example";

    private UserRepository users;
    private JdbcTemplate jdbc;
    private OtpService otp;
    private PasswordEncoder encoder;
    private AuditService audit;
    private RefreshTokenService refreshTokens;
    private PasswordResetService resets;
    private AuthService auth;
    private User agent;
    private User linked;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        jdbc = mock(JdbcTemplate.class);
        otp = mock(OtpService.class);
        encoder = mock(PasswordEncoder.class);
        audit = mock(AuditService.class);
        refreshTokens = mock(RefreshTokenService.class);
        SupportPortalAgents agents = new SupportPortalAgents(jdbc);
        RoleRepository roles = mock(RoleRepository.class);
        BuiltInRoleRows.stub(roles);

        resets = new PasswordResetService(otp, users, encoder, mock(RefreshTokenRepository.class), audit,
                mock(ApplicationEventPublisher.class), new InMemoryTokenVersionBumper(mock(TokenVersionPublisher.class)),
                new RoleGrantGuard(users, roles), mock(StaffEligibility.class), agents);

        auth = new AuthService(users, mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                encoder, mock(JwtUtil.class), mock(TokenRevocationService.class), refreshTokens,
                mock(RefreshTokenRepository.class), audit);
        ReflectionTestUtils.setField(auth, "maxFailedLoginAttempts", 7);
        ReflectionTestUtils.setField(auth, "lockoutDurationMinutes", 30);
        ReflectionTestUtils.setField(auth, "tokenVersionBumper", new InMemoryTokenVersionBumper(null));
        ReflectionTestUtils.setField(auth, "supportPortalAgents", agents);

        // What SupportPortalService creates: support roles, active, approved, an unusable password.
        agent = account(77L, AGENT_EMAIL);
        // The same account kind, recognised by its link alone (an address an operator changed by hand).
        linked = account(78L, LINKED_EMAIL);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(78L))).thenReturn(true);

        // Everything an attacker could hold: a code that verifies, a password that matches.
        when(otp.verifyPasswordResetOtp(anyString(), anyString())).thenReturn(true);
        when(encoder.matches(anyString(), anyString())).thenReturn(true);
        when(encoder.encode(anyString())).thenReturn("{argon2}attacker");
    }

    private User account(long id, String email) {
        User u = User.builder().id(id).userUuid(UUID.randomUUID()).email(email).password("{argon2}unusable")
                .firstName("Tariro").lastName("Moyo")
                .roles(new LinkedHashSet<>(List.of("CALL_CENTER_AGENT", "FRAUD_DESK")))
                .active(true).approved(true).mfaEnabled(false).build();
        when(users.findByEmail(email)).thenReturn(Optional.of(u));
        return u;
    }

    private static LoginRequestDTO login(String identifier) {
        LoginRequestDTO r = new LoginRequestDTO();
        r.setIdentifier(identifier);
        r.setPassword("Attacker-Chosen-1");
        return r;
    }

    // ---- forgot-password ---------------------------------------------------------

    @Test
    @DisplayName("forgot-password for an agent account is the silent no-op: no code issued or sent")
    void forgotPassword_sendsNothing() {
        resets.requestReset(null, AGENT_EMAIL);
        resets.requestReset(null, LINKED_EMAIL);
        // Nothing issued or sent; each request spends its address's quota, as for an unknown address.
        verify(otp).countPasswordResetRequest(AGENT_EMAIL, false);
        verify(otp).countPasswordResetRequest(LINKED_EMAIL, false);
        org.mockito.Mockito.verifyNoMoreInteractions(otp);
    }

    @Test
    @DisplayName("support's own reset (console send-password-reset) issues nothing for an agent either")
    void supportReset_issuesNothing() {
        assertThat(resets.requestResetForSupport(AGENT_EMAIL, ok -> { })).isFalse();
        assertThat(resets.requestResetForSupport(LINKED_EMAIL, ok -> { })).isFalse();
        verifyNoInteractions(otp);
    }

    // ---- reset-password ----------------------------------------------------------

    @Test
    @DisplayName("reset-password is 'Invalid or expired code' before the code is looked at, and sets nothing")
    void resetPassword_refusedBeforeTheCode() {
        for (String email : List.of(AGENT_EMAIL, LINKED_EMAIL)) {
            assertThatThrownBy(() -> resets.resetPassword(null, email, "482913", "Attacker-Chosen-1",
                    "Attacker-Chosen-1", AuditContext.none()))
                    .isInstanceOf(AuthService.PasswordChangeException.class)
                    .hasMessage("Invalid or expired code");
        }
        verify(otp, never()).verifyPasswordResetOtp(anyString(), anyString());
        verify(users, never()).save(any(User.class));
        assertThat(agent.getPassword()).isEqualTo("{argon2}unusable");
        assertThat(linked.getPassword()).isEqualTo("{argon2}unusable");
    }

    // ---- password login ----------------------------------------------------------

    @Test
    @DisplayName("the password login answers an agent exactly like an unknown identifier: no password check, "
            + "no strike, no lockout, no MFA token")
    void login_refusedLikeAnUnknownIdentifier() {
        for (String email : List.of(AGENT_EMAIL, LINKED_EMAIL)) {
            assertThatThrownBy(() -> auth.login(login(email), "device-1", AuditContext.none()))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class)
                    .hasMessage("Invalid credentials");
        }
        verify(encoder, never()).matches(anyString(), anyString());
        verify(users, never()).save(any(User.class));
        verify(refreshTokens, never()).issueNewFamily(any(), any());
        assertThat(agent.getFailedLoginAttempts()).isZero();
        assertThat(agent.getLockedUntil()).isNull();
        verify(audit).recordFailure(eq(AuditEventType.AUTH_LOGIN_FAILURE), isNull(),
                eq(AuditService.ACTOR_TYPE_ANONYMOUS), eq("77"), eq(AuditService.TARGET_TYPE_USER),
                eq("support_portal_agent"), isNull(), any());
    }

    @Test
    @DisplayName("with no helper wired (a plain unit test), the reserved address alone still refuses the login")
    void login_reservedAddress_withoutTheHelper() {
        ReflectionTestUtils.setField(auth, "supportPortalAgents", null);
        assertThatThrownBy(() -> auth.login(login(AGENT_EMAIL), "device-1", AuditContext.none()))
                .isInstanceOf(AuthService.InvalidCredentialsException.class);
        verify(encoder, never()).matches(anyString(), anyString());
    }

    // ---- the mint ----------------------------------------------------------------

    @Test
    @DisplayName("every mint refuses an agent before a refresh family is written (MFA step, enrolment, exchange, gate)")
    void mint_refusedBeforeAnyRefreshFamily() {
        for (User u : List.of(agent, linked)) {
            assertThatThrownBy(() -> auth.issueToken(u, "device-1"))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class);
            assertThatThrownBy(() -> auth.issuePhoneProofToken(u, "device-1"))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class);
            assertThatThrownBy(() -> auth.issueGateScannerToken(u, "device-1"))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class);
        }
        verify(refreshTokens, never()).issueNewFamily(any(), any());
        verify(refreshTokens, never()).issueNewFamily(any(), any(), anyBoolean());
        verify(refreshTokens, never()).issueGateFamily(any(), any());
    }

    @Test
    @DisplayName("the mint chokepoint (buildResponse, which refresh and organization switch reach) refuses an agent")
    void mintChokepoint_refusesAnAgent() {
        for (User u : List.of(agent, linked)) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(auth, "buildResponse", u, "rt",
                    false, null, false))
                    .isInstanceOf(AuthService.InvalidCredentialsException.class);
        }
    }

    @Test
    @DisplayName("an ordinary staff account is not mistaken for an agent: its forgot-password still sends a code")
    void ordinaryAccount_unchanged() {
        account(90L, "farai@innbucks.co.zw");
        resets.requestReset(null, "farai@innbucks.co.zw");
        verify(otp).sendPasswordResetOtpToEmail("farai@innbucks.co.zw");
    }
}
