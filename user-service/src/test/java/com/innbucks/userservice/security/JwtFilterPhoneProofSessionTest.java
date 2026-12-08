package com.innbucks.userservice.security;

import com.innbucks.userservice.cells.CellAffinityChecker;
import com.innbucks.userservice.service.TokenRevocationService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-90: a session proved by a phone alone (the Super app's /auth/exchange)
 * never reaches the business surfaces, whatever the account's memberships say.
 * Before it, such a session could add an attacker's account as ADMIN or OWNER
 * of the owner's business through POST /organizations/{id}/members.
 */
class JwtFilterPhoneProofSessionTest {

    private static final String PHONE = "+263771234567";

    private JwtUtil jwtUtil;
    private JwtFilter filter;
    private TokenRevocationService revocation;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", "test-test-test-test-test-test-test-test");
        ReflectionTestUtils.setField(jwtUtil, "expiration", 3_600_000L);
        revocation = mock(TokenRevocationService.class);
        when(revocation.sessionState(anyString(), anyLong())).thenReturn(TokenRevocationService.SessionState.CURRENT);
        filter = new JwtFilter(jwtUtil, null, revocation, mock(CellAffinityChecker.class));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private String token(boolean phoneProof) {
        return jwtUtil.generateToken(PHONE, List.of("CUSTOMER"), List.of(), List.of(), 1, false, PHONE,
                null, null, "Tendai", null, "Dube", 0L, null, UUID.randomUUID(), null, false, null, "ZW",
                phoneProof);
    }

    private MockHttpServletResponse call(String method, String path, String token) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setServletPath(path);
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilterInternal(req, res, mock(FilterChain.class));
        return res;
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "GET, /organizations/me",
            "GET, /organizations/3f2b9c1e-0000-4000-8000-000000000001",
            "PUT, /organizations/3f2b9c1e-0000-4000-8000-000000000001",
            "POST, /organizations/3f2b9c1e-0000-4000-8000-000000000001/members",
            "PUT, /organizations/3f2b9c1e-0000-4000-8000-000000000001/members/aa",
            "DELETE, /organizations/3f2b9c1e-0000-4000-8000-000000000001/members/aa",
            "GET, /organizations",
            "GET, //organizations/me",
            "GET, /users/me/service-requests",
            "POST, /users/me/service-requests"
    })
    @DisplayName("a phone-only session is 403 phone_session_not_allowed on the business surfaces, before any session read")
    void phoneProof_isRefusedOnBusinessPaths(String method, String path) throws Exception {
        MockHttpServletResponse res = call(method, path, token(true));

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("\"errorCode\":\"phone_session_not_allowed\"");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(revocation, never()).sessionState(anyString(), anyLong());
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({"GET, /users/me", "GET, /notifications", "GET, /auth/devices", "GET, /organizationsx"})
    @DisplayName("a phone-only session still reaches everything else it reached before")
    void phoneProof_otherPaths_areUntouched(String method, String path) throws Exception {
        MockHttpServletResponse res = call(method, path, token(true));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    @DisplayName("a password session (no marker) still reaches the business surfaces")
    void passwordSession_isUntouched() throws Exception {
        MockHttpServletResponse res = call("POST",
                "/organizations/3f2b9c1e-0000-4000-8000-000000000001/members", token(false));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    @DisplayName("the marker is set only on a phone-only session, so every other token is unchanged")
    void marker_onlyWhenPhoneProof() {
        Claims marked = jwtUtil.parseClaims(token(true));
        Claims plain = jwtUtil.parseClaims(token(false));

        assertThat(jwtUtil.extractPhoneProof(marked)).isTrue();
        assertThat(marked.get(JwtUtil.PHONE_PROOF_CLAIM)).isEqualTo(true);
        assertThat(jwtUtil.extractPhoneProof(plain)).isFalse();
        assertThat(plain.containsKey(JwtUtil.PHONE_PROOF_CLAIM)).isFalse();
    }
}
