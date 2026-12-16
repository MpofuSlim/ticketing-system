package innbucks.paymentservice.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import innbucks.paymentservice.dto.PaymentMethod;
import innbucks.paymentservice.dto.ShopCheckoutRequest;
import innbucks.paymentservice.testsupport.PostgresIntegrationTestBase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.crypto.SecretKey;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins the SecurityConfig + JwtFilter wiring. Before this filter chain
 * landed, /payments/** and /actuator/prometheus were anonymously
 * reachable; shop-checkout took msisdn from the request body and would
 * burn any customer's points by phone number. The cases below assert
 * the new floor:
 *
 * <ul>
 *   <li>/actuator/health stays anonymous (orchestrator probe path).</li>
 *   <li>/actuator/prometheus now requires a valid JWT (returns 401 without one).</li>
 *   <li>POST /payments/shop-checkout without a JWT returns 401.</li>
 *   <li>With a valid JWT that PROVED its phone (the Super app's session), the
 *       request reaches the controller — the body-supplied msisdn is dropped
 *       and the principal's MSISDN is used instead. We don't assert success
 *       here (downstream loyalty-service is unreachable in this IT) — only
 *       that the filter chain doesn't 401 the call.</li>
 *   <li>A valid JWT that only NAMES a phone is refused 403 PHONE_NOT_PROVEN
 *       (bot-abuse review, 2026-12-16).</li>
 * </ul>
 */
class PaymentSecurityIT extends PostgresIntegrationTestBase {

    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper objectMapper;

    @Value("${jwt.secret}")
    private String jwtSecret;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void actuatorHealth_isAnonymouslyReachable() throws Exception {
        // The endpoint must accept the call without auth — status 200 (all
        // downstreams healthy) or 503 (Spring health aggregator reports DOWN
        // because the IT config points loyalty/booking at
        // *.invalid hostnames) are both valid here. The contract under
        // test is "the security filter let this through", and that's
        // proven by anything NOT 401.
        mockMvc.perform(get("/actuator/health"))
                .andExpect(result -> {
                    int s = result.getResponse().getStatus();
                    if (s == 401) {
                        throw new AssertionError(
                                "Expected /actuator/health to be anonymously reachable, got 401");
                    }
                });
    }

    @Test
    void actuatorPrometheus_requiresJwt() throws Exception {
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("401 UNAUTHORIZED"));
    }

    @Test
    void ticketPayment_withoutJwt_isOpenForGuests() throws Exception {
        // Guest checkout: POST /payments must NOT 401. The payer is the
        // booking's phoneNumber (looked up downstream), not the token.
        // booking-service points at an *.invalid host in this IT, so the
        // controller returns a 4xx/5xx — anything BUT 401 proves the
        // security layer let the guest through.
        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(result -> {
                    int s = result.getResponse().getStatus();
                    if (s == 401) {
                        throw new AssertionError(
                                "Expected POST /payments to be open for guests, got 401");
                    }
                });
    }

    @Test
    void paymentStatusRead_withoutJwt_isOpen_andAnUnknownIdIs404() throws Exception {
        // The payer polls their own attempt by the transactionId POST /payments
        // returned — no login, like the POST. 404 (not 401) proves the
        // security layer let it through to the controller.
        mockMvc.perform(get("/payments/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/payments/not-a-uuid"))
                .andExpect(status().isNotFound());
    }

    @Test
    void paynowResultUrl_withoutJwt_isOpen_andAnUnsignedUpdateIsIgnoredWith200() throws Exception {
        // Paynow posts status updates without our JWTs. 200 (not 401) proves
        // the chain let it through; an update naming no payment of ours is
        // ignored.
        mockMvc.perform(post("/payments/paynow/result")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("reference=TKZ-NOPE-000000000000&status=Paid&hash=00"))
                .andExpect(status().isOk());
    }

    @Test
    void omariCode_withoutJwt_isOpen_andAnUnknownPaymentIs404() throws Exception {
        // The payer sends O'mari's code with the transactionId as the key, no
        // login, like POST /payments. 404 (not 401) proves the permit.
        mockMvc.perform(post("/payments/" + UUID.randomUUID() + "/otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"482913\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getUnderPayments_deeperThanOneSegment_stillNeedsAJwt() throws Exception {
        // The permit is one path segment only; nothing else under /payments opens.
        mockMvc.perform(get("/payments/" + UUID.randomUUID() + "/anything"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shopCheckout_withoutJwt_returns401() throws Exception {
        ShopCheckoutRequest body = new ShopCheckoutRequest();
        body.setShopId(UUID.randomUUID());
        body.setMsisdn("0712345678");
        body.setPaymentMethod(PaymentMethod.POINTS);
        body.setPointsAmount(new BigDecimal("200"));

        mockMvc.perform(post("/payments/shop-checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shopCheckout_withTamperedJwt_returns401() throws Exception {
        ShopCheckoutRequest body = new ShopCheckoutRequest();
        body.setShopId(UUID.randomUUID());
        body.setMsisdn("0712345678");
        body.setPaymentMethod(PaymentMethod.POINTS);
        body.setPointsAmount(new BigDecimal("200"));

        // Mint with the wrong key → signature won't verify.
        SecretKey wrongKey = Keys.hmacShaKeyFor("not-the-right-secret-not-the-right-secret".getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .claims(Map.of("phoneNumber", "0712345678"))
                .issuer("innbucks-ticketing")
                .audience().add("innbucks-app").and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(wrongKey)
                .compact();

        mockMvc.perform(post("/payments/shop-checkout")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void shopCheckout_withValidJwtButNoPhoneClaim_returns401() throws Exception {
        ShopCheckoutRequest body = new ShopCheckoutRequest();
        body.setShopId(UUID.randomUUID());
        body.setPaymentMethod(PaymentMethod.POINTS);
        body.setPointsAmount(new BigDecimal("200"));

        // Signature-valid but no phoneNumber claim — staff token shape.
        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .claims(Map.of("roles", java.util.List.of("MERCHANT_ADMIN")))
                .issuer("innbucks-ticketing")
                .audience().add("innbucks-app").and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key)
                .compact();

        mockMvc.perform(post("/payments/shop-checkout")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void shopCheckout_withValidJwt_passesAuthAndReachesController() throws Exception {
        // Body says one MSISDN; token claims another. The controller MUST
        // use the token value (the body-supplied one is the attack vector
        // this PR closes). Loyalty downstream is unreachable in IT — we
        // expect a 5xx / 503-class status, NOT a 401. Anything but 401
        // proves auth passed. The token is the Super app's session, which
        // proved its phone (roles [CUSTOMER], phoneProof true): only such a
        // session spends points (2026-12-16).
        ShopCheckoutRequest body = new ShopCheckoutRequest();
        body.setShopId(UUID.randomUUID());
        body.setMsisdn("9999999999"); // attacker tries to redirect to someone else
        body.setPaymentMethod(PaymentMethod.POINTS);
        body.setPointsAmount(new BigDecimal("200"));

        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .claims(Map.of("phoneNumber", "0712345678",
                        "roles", java.util.List.of("CUSTOMER"), "phoneProof", true))
                .issuer("innbucks-ticketing")
                .audience().add("innbucks-app").and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key)
                .compact();

        mockMvc.perform(post("/payments/shop-checkout")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                // Loyalty mock isn't wired in this IT, so the controller's
                // call to loyaltyServiceClient.shopCheckout throws or returns
                // a non-2xx. Either way, status is NOT 401 — that's the only
                // assertion that matters for the security contract.
                .andExpect(result -> {
                    int s = result.getResponse().getStatus();
                    if (s == 401 || s == 403) {
                        throw new AssertionError("Expected auth to pass (neither 401 nor 403), got " + s);
                    }
                });
    }

    @Test
    void shopCheckout_withAJwtThatOnlyNamesAPhone_is403PhoneNotProven() throws Exception {
        // Signature-valid, carries a phone, but never proved it (no roles, no
        // phoneProof, no phone-scoped marker): the shape that used to spend
        // that phone's points. Refused before loyalty is called.
        ShopCheckoutRequest body = new ShopCheckoutRequest();
        body.setShopId(UUID.randomUUID());
        body.setPaymentMethod(PaymentMethod.POINTS);
        body.setPointsAmount(new BigDecimal("200"));

        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .claims(Map.of("phoneNumber", "0712345678", "roles", java.util.List.of("CUSTOMER")))
                .issuer("innbucks-ticketing")
                .audience().add("innbucks-app").and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key)
                .compact();

        mockMvc.perform(post("/payments/shop-checkout")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403 FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Sign in to the InnBucks app to pay with points."))
                .andExpect(jsonPath("$.data.errorCode").value("PHONE_NOT_PROVEN"));
    }
}
