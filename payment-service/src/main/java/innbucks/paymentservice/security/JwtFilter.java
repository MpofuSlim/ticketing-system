package innbucks.paymentservice.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * Parses {@code Authorization: Bearer <jwt>} and populates Spring's
 * {@link org.springframework.security.core.context.SecurityContext} with an
 * {@link UsernamePasswordAuthenticationToken} whose principal is the JWT's
 * {@code phoneNumber} claim — never a value supplied in the request body.
 *
 * <p>That phone is the one the token NAMES, and many tokens name a phone
 * nobody proved. Whether this session proved it is recorded as the
 * authentication's details ({@link PhoneProof}); an endpoint that spends the
 * caller's own points or money reads {@link PhoneProof#provenPhone}, never
 * {@code getName()} (bot-abuse review, 2026-12-16).
 *
 * <p>Excluded paths (Swagger, health, OPTIONS) are skipped via
 * {@link #shouldNotFilter}. For everything else: a missing token lets the
 * chain proceed (SecurityConfig decides whether to allow) and an invalid
 * token short-circuits with a 401 JSON body so the FE can distinguish "no
 * token sent" from "tampered/expired token."
 */
@Component
@Slf4j
public class JwtFilter extends OncePerRequestFilter {

    /** MDC key for the customer's home-country routing tag, sourced from
     *  the {@code homeCountry} JWT claim. Distinct from {@code
     *  CountryMdcConfig.MDC_KEY} ("country"), which is the DEPLOYMENT pin. */
    public static final String HOME_COUNTRY_MDC_KEY = "homeCountry";

    private final JwtUtil jwtUtil;

    /** Shared cross-service logout denylist (Redis). Checked after the token
     *  is signature/claim-valid so an explicitly logged-out token is rejected
     *  immediately instead of living out its TTL. */
    private final RevokedTokenDenylist revokedTokenDenylist;

    /** Shared cross-service session-supersession store (Redis). Checked right
     *  after the denylist so a token superseded by a newer login / password
     *  change is rejected immediately instead of living out its TTL. */
    private final TokenVersionStore tokenVersionStore;

    /** loyalty's phone sign-out, read side. Never read here: handed to
     *  {@link PhoneProof} for a loyalty phone session, which reads it only
     *  when an endpoint asks {@link PhoneProof#provenPhone}. Null only on a
     *  filter built without it (tests), where a loyalty session is then never
     *  proven. */
    private final LoyaltySessionRevocations loyaltySessionRevocations;

    /** This cell's country (INNBUCKS_COUNTRY). Compared against the JWT's
     *  {@code homeCountry} claim to spot wrong-cell requests. Non-final so
     *  the constructors stay untouched — Spring sets it via field injection
     *  after construction. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry;

    @Autowired
    public JwtFilter(JwtUtil jwtUtil, RevokedTokenDenylist revokedTokenDenylist,
                     TokenVersionStore tokenVersionStore, LoyaltySessionRevocations loyaltySessionRevocations) {
        this.jwtUtil = jwtUtil;
        this.revokedTokenDenylist = revokedTokenDenylist;
        this.tokenVersionStore = tokenVersionStore;
        this.loyaltySessionRevocations = loyaltySessionRevocations;
    }

    /** Without loyalty's sign-out reader: a loyalty phone session is never proven (tests that need no proof). */
    public JwtFilter(JwtUtil jwtUtil, RevokedTokenDenylist revokedTokenDenylist, TokenVersionStore tokenVersionStore) {
        this(jwtUtil, revokedTokenDenylist, tokenVersionStore, null);
    }

    private static final List<String> EXCLUDED_PATHS = List.of(
            "/swagger-ui",
            "/v3/api-docs",
            "/error",
            "/actuator/health",
            "/actuator/info"
    );

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        return EXCLUDED_PATHS.stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");

        // No Authorization header — let the chain proceed; SecurityConfig
        // decides whether the path needs auth.
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7);
        // Verified ONCE per request (signature under the alg-selected key, iss,
        // aud, expiry); every claim below is read from this one result instead
        // of re-parsing and re-verifying the token for each claim.
        Claims claims;
        try {
            try {
                claims = jwtUtil.parseClaims(token);
            } catch (JwtException | IllegalArgumentException e) {
                writeUnauthorized(response, "INVALID_TOKEN", "Token is invalid or expired");
                return;
            }
            // FC-94: a refresh token is never an access token (no userUuid, so no
            // revocation reaches it, and it lives for days). Same answer as an
            // invalid token, so a client simply refreshes.
            if (JwtUtil.isRefreshToken(claims)) {
                writeUnauthorized(response, "INVALID_TOKEN", "Token is invalid or expired");
                return;
            }
            // Shared logout denylist. The token is signature/claim-valid but may
            // have been explicitly revoked on logout (user-service publishes the
            // hash to the shared Redis). Reject those immediately rather than
            // honour them until the access-token TTL elapses. Fail-open inside
            // the denylist on a Redis blip, so this never blanket-401s traffic.
            if (revokedTokenDenylist.isRevoked(token)) {
                log.warn("Rejected revoked (logged-out) token path={}", request.getRequestURI());
                writeUnauthorized(response, "TOKEN_REVOKED", "Token has been revoked");
                return;
            }
            // Cross-service session supersession (OWASP A07 / CWE-613).
            // user-service publishes the user's current token_version to the
            // shared Redis (auth:tokenver:<userUuid>) whenever a newer login /
            // password change supersedes older sessions. Reject a token whose
            // tokenVersion claim is strictly below that value, exactly like a
            // revoked token — otherwise it keeps working here until its short
            // TTL elapses. Fail-open: a legacy token with no userUuid /
            // tokenVersion claim, or a Redis blip (currentVersion == null),
            // passes through unchanged so a store outage never 401s everyone.
            UUID userUuid = jwtUtil.extractUserUuid(claims);
            if (userUuid != null) {
                Long currentVersion = tokenVersionStore.currentVersion(userUuid.toString());
                if (currentVersion != null) {
                    Long tokenVersion = jwtUtil.extractTokenVersion(claims);
                    if (tokenVersion != null && tokenVersion < currentVersion) {
                        log.warn("Rejected superseded token (tokenVersion={} < current={}) path={}",
                                tokenVersion, currentVersion, request.getRequestURI());
                        writeUnauthorized(response, "TOKEN_REVOKED", "Token has been revoked");
                        return;
                    }
                }
            }
            // mustChangePassword gate. A user with a temp password may not
            // touch /payments/** until they've rotated it via user-service's
            // /auth/change-password. Same rule as the other services.
            if (jwtUtil.extractMustChangePassword(claims)) {
                writePasswordChangeRequired(response);
                return;
            }
            String phoneNumber = jwtUtil.extractPhoneNumber(claims);
            if (phoneNumber == null) {
                // Token is signature-valid but missing the phoneNumber claim
                // (e.g. a staff token from MERCHANT_ADMIN). Reject — every
                // /payments/** path is customer-only.
                writeUnauthorized(response, "INVALID_TOKEN", "Token has no phoneNumber claim");
                return;
            }
            var auth = new UsernamePasswordAuthenticationToken(phoneNumber, null, List.of());
            // Whether the token PROVED this phone (PhoneProof). Read from the
            // claims already verified above, with no I/O: loyalty's sign-out
            // is read only when an endpoint that spends the caller's own
            // points asks, and refused there, not here.
            auth.setDetails(PhoneProof.of(claims, loyaltySessionRevocations));
            SecurityContextHolder.getContext().setAuthentication(auth);
        } catch (Exception e) {
            // Defensive: any claim-extraction failure is treated as an invalid
            // token rather than letting the request slip through unauthenticated.
            log.warn("JWT validation error path={} message={}", request.getRequestURI(), e.getMessage());
            writeUnauthorized(response, "INVALID_TOKEN", "Token is invalid or expired");
            return;
        }

        // Push the customer's homeCountry into MDC for the lifetime of the
        // downstream chain so every log line carries the customer's country
        // alongside CountryMdcConfig's deployment country. JwtUtil's
        // extractHomeCountry already returns null on any failure / missing
        // claim, so a legacy token or staff token just skips the put.
        // Cleared in finally so request-thread recycling doesn't leak it.
        String homeCountry = jwtUtil.extractHomeCountry(claims);
        // Step 7 — wrong-cell defence in depth. A JWT minted by another cell
        // that somehow reached this one (misrouted client, stale base URL) is
        // rejected with 409 wrong_cell so the FE can switch base URL and retry.
        // The homeBaseUrl is left null here — only user-service holds the cell
        // registry; the FE either has the URL cached from /cells/lookup or
        // calls it again. Local-cell JWTs and legacy tokens with no
        // homeCountry claim pass through unchanged.
        if (homeCountry != null && !homeCountry.isBlank()
                && !homeCountry.equalsIgnoreCase(deploymentCountry)) {
            writeWrongCell(response, homeCountry);
            return;
        }

        boolean mdcSet = false;
        if (homeCountry != null && !homeCountry.isBlank()) {
            MDC.put(HOME_COUNTRY_MDC_KEY, homeCountry);
            mdcSet = true;
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (mdcSet) {
                MDC.remove(HOME_COUNTRY_MDC_KEY);
            }
        }
    }

    private void writeUnauthorized(HttpServletResponse response, String code, String message) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"data\":null}"
        );
    }

    /** 403 with errorCode=password_change_required — matches user-service's
     *  envelope so the FE branches on the same shape regardless of which
     *  service rejected the request. */
    private void writePasswordChangeRequired(HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"403 FORBIDDEN\",\"message\":\"Password change required before " +
                "this account can use the rest of the app\",\"data\":{\"errorCode\":\"password_change_required\"}}"
        );
    }

    /** 409 wrong_cell when a JWT's homeCountry claim doesn't match this cell.
     *  Shape matches user-service's GlobalExceptionHandler envelope so the FE
     *  has one branch to handle. homeBaseUrl is null here — only user-service
     *  holds the cell registry; the FE either has it cached from /cells/lookup
     *  or calls it again. */
    private void writeWrongCell(HttpServletResponse response, String homeCountry) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_CONFLICT);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"409 CONFLICT\",\"message\":\"Wrong cell \u2014 this request belongs to "
                        + homeCountry + "\",\"data\":{\"errorCode\":\"wrong_cell\",\"homeCountry\":\""
                        + homeCountry + "\",\"homeBaseUrl\":null}}"
        );
    }
}
