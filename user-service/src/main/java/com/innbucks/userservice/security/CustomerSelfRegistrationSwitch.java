package com.innbucks.userservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * FC-89: our own Super app customer sign-up is retired. Customers register and
 * sign in through the InnBucks IT middleware, which hands us a signed assertion
 * at {@code POST /auth/exchange} (owner decision, 2026-12-08). The old endpoints
 * were still live and reachable from the internet, unused (0 calls in about 10
 * days on staging and production), and carried three holes: tier 2 let anyone
 * set a customer's email within 30 minutes of that customer signing in, tier 1
 * sent an SMS to any number behind a limiter the caller keys, and both said
 * whether a number was registered.
 *
 * <p>With {@code auth.customer-registration.enabled=false} (the default) every
 * request under these prefixes, any method, is a 404 before anything is read,
 * bound or validated, so the answer says nothing about the endpoint behind it:
 * <ul>
 *   <li>{@code /auth/customer/} — tier 1 to 4 registration and the tier lookup;</li>
 *   <li>{@code /auth/otp/} — the customer OTP request and verify.</li>
 * </ul>
 * The path is matched DECODED ({@link UrlPathHelper}), the way Spring MVC routes
 * it, so {@code /auth/%6Ftp/verify} cannot slip past. Nothing else is touched:
 * {@code /auth/exchange}, gate sign-in, business registration and its phone
 * code, and password reset have their own paths.
 */
@Slf4j
@Configuration
public class CustomerSelfRegistrationSwitch {

    static final List<String> RETIRED_PREFIXES = List.of("/auth/customer/", "/auth/otp/");
    static final String BODY = "{\"code\":\"404 NOT_FOUND\",\"message\":\"Not found\",\"data\":null}";

    private static final UrlPathHelper PATHS = new UrlPathHelper();

    static {
        PATHS.setUrlDecode(true);
        PATHS.setRemoveSemicolonContent(true);
    }

    /** Whether {@code request} is one of the retired customer sign-up paths. */
    static boolean isRetired(HttpServletRequest request) {
        String path = PATHS.getPathWithinApplication(request);
        if (path == null) {
            return false;
        }
        String normalised = path.replaceAll("/{2,}", "/");
        for (String prefix : RETIRED_PREFIXES) {
            String bare = prefix.substring(0, prefix.length() - 1);
            if (normalised.startsWith(prefix) || normalised.equals(bare)) {
                return true;
            }
        }
        return false;
    }

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> customerSelfRegistrationSwitchRegistration(
            @Value("${auth.customer-registration.enabled:false}") boolean enabled) {
        if (enabled) {
            log.warn("Customer self-registration endpoints are ON (auth.customer-registration.enabled=true): "
                    + "/auth/customer/** and /auth/otp/** are reachable. Super app customers sign up through "
                    + "the IT middleware; switch this off unless a client still needs them.");
        }
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>();
        reg.setFilter(new OncePerRequestFilter() {
            @Override
            protected boolean shouldNotFilter(HttpServletRequest request) {
                return enabled || !isRetired(request);
            }

            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.getWriter().write(BODY);
            }
        });
        // Right after the correlation id, ahead of security and MVC: nothing
        // behind these paths runs.
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        reg.addUrlPatterns("/*");
        return reg;
    }
}
