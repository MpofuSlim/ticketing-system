package innbucks.paymentservice.security;

import innbucks.paymentservice.security.PhoneProof.Via;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The rule ({@link PhoneProof#via}) on claims parsed from real signed tokens,
 * so every claim has the type the verifier really hands over; the accessor
 * ({@link PhoneProof#provenPhone}), which reads loyalty's sign-out only for a
 * loyalty phone session; and {@link JwtFilter} recording the proof with no I/O.
 * The endpoint's answer is {@code ShopCheckoutPhoneProofTest}'s; the sign-out
 * comparison is {@code LoyaltySessionRevocationsTest}'s.
 */
class PhoneProofTest {

    private static final String SECRET = "test-secret-test-secret-test-secret-1234";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    private static final String PHONE = "+263772000003";

    private final JwtUtil jwtUtil = new JwtUtil(SECRET);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static String sign(Map<String, Object> claims) {
        return Jwts.builder()
                .claims(claims)
                .claim("phoneNumber", PHONE)
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(KEY, Jwts.SIG.HS256)
                .compact();
    }

    private Claims claims(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return jwtUtil.parseClaims(sign(m));
    }

    @Test
    void theTwoProvenShapes() {
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER"), "phoneProof", true)))
                .isEqualTo(Via.CUSTOMER_SESSION);
        assertThat(PhoneProof.via(claims("roles", List.of(), "services", List.of("loyalty-otp"))))
                .isEqualTo(Via.LOYALTY_SESSION);
        assertThat(PhoneProof.via(claims("roles", List.of(), "services", List.of("loyalty-session"))))
                .isEqualTo(Via.LOYALTY_SESSION);
        // The marker may sit beside other services; an absent roles claim reads as none.
        assertThat(PhoneProof.via(claims("services", List.of("loyalty", "loyalty-session"))))
                .isEqualTo(Via.LOYALTY_SESSION);
    }

    @Test
    void nullAndBlankRoleEntriesAreIgnored_asUserServicesMintDropsThem() {
        assertThat(PhoneProof.via(claims("roles", Arrays.asList(null, "", " ", "CUSTOMER"),
                "phoneProof", true))).isEqualTo(Via.CUSTOMER_SESSION);
        assertThat(PhoneProof.via(claims("roles", Arrays.asList(null, " "),
                "services", List.of("loyalty-otp")))).isEqualTo(Via.LOYALTY_SESSION);
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER", "CUSTOMER"), "phoneProof", true)))
                .as("a role listed twice is still exactly {CUSTOMER}").isEqualTo(Via.CUSTOMER_SESSION);
    }

    @Test
    void everyOtherShapeIsUnproven() {
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER")))).as("no phoneProof").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER"), "phoneProof", false))).isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER"), "phoneProof", "true")))
                .as("a string is not a JSON true").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("customer"), "phoneProof", true)))
                .as("role names are exact").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("CUSTOMER", "SHOP_USER"), "phoneProof", true)))
                .isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("GATE_SCANNER"), "phoneProof", true)))
                .isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("SOME_FUTURE_ROLE"), "phoneProof", true)))
                .as("an unknown role fails closed").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of("SHOP_ADMIN"), "services", List.of("loyalty-otp"))))
                .as("the marker counts only on a role-less token").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of(), "phoneProof", true)))
                .as("phoneProof without CUSTOMER").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of(), "services", List.of("loyalty")))).isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", List.of(), "services", "loyalty-otp")))
                .as("services not a list").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims("roles", "CUSTOMER", "phoneProof", true)))
                .as("roles not a list").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(claims())).as("a bare token naming a phone").isEqualTo(Via.NONE);
        assertThat(PhoneProof.via(null)).isEqualTo(Via.NONE);
    }

    @Test
    void provenPhone_isTheNameOnlyForAProvenSession() {
        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.CUSTOMER_SESSION, null, null))))
                .isEqualTo(PHONE);
        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.NONE, null, null)))).isNull();
        assertThat(PhoneProof.provenPhone(session(PHONE, null))).as("no details: unproven").isNull();
        assertThat(PhoneProof.provenPhone(session(PHONE, "something else"))).isNull();
        assertThat(PhoneProof.provenPhone(session(" ", new PhoneProof(Via.CUSTOMER_SESSION, null, null)))).isNull();
        assertThat(PhoneProof.provenPhone(null)).isNull();
    }

    @Test
    void aLoyaltySession_isProvenUntilLoyaltySignsThePhoneOut_andOnlyItAsks() {
        Instant iat = Instant.ofEpochSecond(1_800_000_000L);
        LoyaltySessionRevocations revocations = mock(LoyaltySessionRevocations.class);

        when(revocations.isRevoked(PHONE, iat)).thenReturn(false);
        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.LOYALTY_SESSION, iat, revocations))))
                .isEqualTo(PHONE);

        when(revocations.isRevoked(PHONE, iat)).thenReturn(true);
        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.LOYALTY_SESSION, iat, revocations))))
                .as("signed out by loyalty after the token was issued").isNull();

        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.LOYALTY_SESSION, iat, null))))
                .as("nothing can check it: fail closed").isNull();

        LoyaltySessionRevocations untouched = mock(LoyaltySessionRevocations.class);
        assertThat(PhoneProof.provenPhone(session(PHONE, new PhoneProof(Via.CUSTOMER_SESSION, iat, untouched))))
                .isEqualTo(PHONE);
        verifyNoInteractions(untouched);
    }

    private static Authentication session(String name, Object details) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(name, null, List.of());
        auth.setDetails(details);
        return auth;
    }

    @Test
    void jwtFilter_recordsTheProof_withTheTokensIat_andReadsNothingFromRedis() throws Exception {
        LoyaltySessionRevocations revocations = mock(LoyaltySessionRevocations.class);
        JwtFilter filter = new JwtFilter(jwtUtil, mock(RevokedTokenDenylist.class), mock(TokenVersionStore.class),
                revocations);
        List<Authentication> seen = new ArrayList<>();
        for (Map<String, Object> token : List.of(
                Map.<String, Object>of("roles", List.of("CUSTOMER"), "phoneProof", true),
                Map.<String, Object>of("roles", List.of(), "services", List.of("loyalty-session")),
                Map.<String, Object>of("roles", List.of("CUSTOMER")))) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/payments/shop-checkout");
            req.addHeader("Authorization", "Bearer " + sign(token));
            MockFilterChain chain = new MockFilterChain() {
                @Override
                public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                    seen.add(SecurityContextHolder.getContext().getAuthentication());
                }
            };
            filter.doFilter(req, new MockHttpServletResponse(), chain);
            SecurityContextHolder.clearContext();
        }

        assertThat(seen).hasSize(3);
        assertThat(seen).allSatisfy(a -> assertThat(a.getName())
                .as("the principal is still the phone the token names").isEqualTo(PHONE));
        PhoneProof customer = (PhoneProof) seen.get(0).getDetails();
        PhoneProof loyalty = (PhoneProof) seen.get(1).getDetails();
        PhoneProof unproven = (PhoneProof) seen.get(2).getDetails();
        assertThat(customer.via()).isEqualTo(Via.CUSTOMER_SESSION);
        assertThat(loyalty.via()).isEqualTo(Via.LOYALTY_SESSION);
        assertThat(loyalty.issuedAt()).as("the token's own iat, to compare with loyalty's cutoff").isNotNull()
                .isBetween(Instant.now().minusSeconds(60), Instant.now().plusSeconds(1));
        assertThat(unproven.via()).isEqualTo(Via.NONE);
        verify(revocations, never()).isRevoked(anyString(), any());
    }
}
