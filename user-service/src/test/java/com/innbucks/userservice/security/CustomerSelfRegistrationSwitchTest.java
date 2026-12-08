package com.innbucks.userservice.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** FC-89: the retired customer sign-up paths answer 404 unless switched back on, and nothing else does. */
class CustomerSelfRegistrationSwitchTest {

    private static OncePerRequestFilter filter(boolean enabled) {
        return new CustomerSelfRegistrationSwitch().customerSelfRegistrationSwitchRegistration(enabled).getFilter();
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth/customer/register", "/auth/customer/register/tier2", "/auth/customer/register/tier3",
            "/auth/customer/register/tier4", "/auth/customer/tier", "/auth/otp/request", "/auth/otp/verify",
            "/auth/%6Ftp/verify", "/auth/customer/%72egister/tier2", "/auth//otp/request", "/auth/customer",
            "/auth/otp"})
    @DisplayName("off (the default): every retired path, any spelling, is a 404 and nothing behind it runs")
    void retiredPaths_are404(String uri) throws Exception {
        for (String method : new String[]{"POST", "GET", "PUT"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);
            filter(false).doFilter(request(method, uri), response, chain);
            assertThat(response.getStatus()).as(method + " " + uri).isEqualTo(404);
            assertThat(response.getContentAsString()).contains("\"404 NOT_FOUND\"");
            verify(chain, never()).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth/exchange", "/auth/login", "/auth/refresh", "/auth/register",
            "/auth/register/phone-code", "/auth/forgot-password", "/auth/reset-password", "/auth/gate/code",
            "/auth/gate/sign-in", "/auth/customers", "/auth/otpx/request", "/users/me"})
    @DisplayName("off: every other path goes through untouched")
    void otherPaths_passThrough(String uri) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter(false).doFilter(request("POST", uri), response, chain);
        assertThat(chain.getRequest()).as(uri).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth/customer/register/tier2", "/auth/otp/verify"})
    @DisplayName("switched back on: the retired paths go through")
    void on_passesThrough(String uri) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter(true).doFilter(request("POST", uri), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }
}
