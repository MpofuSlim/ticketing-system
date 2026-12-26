package com.innbucks.userservice.controller;

import com.innbucks.userservice.cells.CellAffinityChecker;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.LoyaltySessionTokenIssuer;
import com.innbucks.userservice.security.MfaPolicy;
import com.innbucks.userservice.security.MfaTokenService;
import com.innbucks.userservice.service.AuditEventType;
import com.innbucks.userservice.service.AuditService;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.BusinessRegistrationService;
import com.innbucks.userservice.service.CustomerService;
import com.innbucks.userservice.service.FederatedLoginService;
import com.innbucks.userservice.service.LoginRateLimiter;
import com.innbucks.userservice.service.MfaService;
import com.innbucks.userservice.service.OtpService;
import com.innbucks.userservice.service.PasswordResetService;
import com.innbucks.userservice.service.TokenRevocationService;
import com.innbucks.userservice.service.UnauditedRefusals;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code POST /auth/logout}: the FIRST sign-out of a token writes its
 * {@code AUTH_LOGOUT} row and ends its session; the same token signed out again
 * (a loop, a bot) answers the same 200 and is only counted, so it can neither
 * fill the audit chain (2026-12-17) nor end a session started since. Which
 * sessions a first sign-out ends is {@code LogoutEndsItsOwnSessionPostgresIT}.
 */
class AuthControllerLogoutAuditTest {

    private final AuthService auth = mock(AuthService.class);
    private final TokenRevocationService revocation = mock(TokenRevocationService.class);
    private final AuditService audit = mock(AuditService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private AuthController controller;

    @BeforeEach
    void setUp() {
        controller = new AuthController(
                auth, mock(CustomerService.class), revocation,
                mock(OtpService.class), mock(CellAffinityChecker.class), mock(JwtUtil.class),
                mock(LoyaltySessionTokenIssuer.class), mock(LoginRateLimiter.class), audit,
                mock(PasswordResetService.class), mock(MfaService.class), mock(MfaTokenService.class),
                mock(MfaPolicy.class), mock(UserRepository.class), mock(FederatedLoginService.class),
                mock(BusinessRegistrationService.class));
        UnauditedRefusals refusals = new UnauditedRefusals();
        refusals.setMeterRegistry(meters);
        controller.setUnauditedRefusals(refusals);
    }

    private static MockHttpServletRequest withBearer() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/logout");
        request.addHeader("Authorization", "Bearer a.b.c");
        return request;
    }

    @Test
    void theFirstSignOut_endsTheSession_andIsAudited() {
        when(revocation.revoke("a.b.c")).thenReturn(true);

        assertThat(controller.logout(withBearer()).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(auth).revokeSessionOnLogout("a.b.c");
        verify(audit, times(1)).recordSuccess(eq(AuditEventType.AUTH_LOGOUT), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aRepeatedSignOutOfOneToken_answersTheSame_butEndsNothing_andWritesNoRow() {
        when(revocation.revoke("a.b.c")).thenReturn(false);

        for (int i = 0; i < 50; i++) {
            assertThat(controller.logout(withBearer()).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        verify(auth, never()).revokeSessionOnLogout(any());
        verify(audit, never()).recordSuccess(any(), any(), any(), any(), any(), any(), any());
        assertThat(meters.get(UnauditedRefusals.METRIC).tag("endpoint", "logout").counter().count())
                .isEqualTo(50);
    }
}
