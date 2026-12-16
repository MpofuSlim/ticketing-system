package innbucks.paymentservice.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import innbucks.paymentservice.client.LoyaltyServiceClient;
import innbucks.paymentservice.client.ZimswitchProperties;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.config.SecurityConfig;
import innbucks.paymentservice.dto.ShopCheckoutRequest;
import innbucks.paymentservice.exception.GlobalExceptionHandler;
import innbucks.paymentservice.repository.PaymentRepository;
import innbucks.paymentservice.security.JwtFilter;
import innbucks.paymentservice.security.JwtUtil;
import innbucks.paymentservice.security.LoyaltySessionRevocations;
import innbucks.paymentservice.security.MetricsScrapeAuthFilter;
import innbucks.paymentservice.security.RevokedTokenDenylist;
import innbucks.paymentservice.security.TokenVersionStore;
import innbucks.paymentservice.service.EcocashPaymentService;
import innbucks.paymentservice.service.InnbucksPaymentService;
import innbucks.paymentservice.service.PaymentRecordService;
import innbucks.paymentservice.service.PaynowPaymentService;
import innbucks.paymentservice.service.ZimswitchCardPaymentService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import javax.crypto.SecretKey;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * Bot-abuse review, 2026-12-16: {@code POST /payments/shop-checkout} spends the
 * points of the phone the session names, so only a session that PROVED that
 * phone may call it. Driven through the REAL Spring Security chain
 * ({@link SecurityConfig}, {@link JwtFilter}) to the REAL
 * {@link PaymentController}, with tokens minted the way user-service and
 * loyalty-service mint them, signed with the verifier's key.
 *
 * <p>Before the rule, every token below reached loyalty with its phone and
 * spent that phone's points: each refusal case fails on the old code. A
 * phone-scoped loyalty token loyalty has signed out is refused too: the cell
 * Redis loyalty writes its sign-out cutoff to is faked in memory.
 */
@SpringJUnitWebConfig(ShopCheckoutPhoneProofTest.Ctx.class)
class ShopCheckoutPhoneProofTest {

    static final String SECRET = "test-secret-test-secret-test-secret-1234";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    private static final String PHONE = "+263772000003";

    /** loyalty's sign-out key for {@link #PHONE}: {@code printf '%s' '+263772000003' | sha256sum}. */
    private static final String SIGN_OUT_KEY =
            "loyalty:session:revoked-before:a5fe9f96cd73db7cda435c9e94a6c780a5bc563e0615243be0a00992b43670b1";

    /** The cell Redis, as loyalty's sign-out leaves it. Only read here: nothing in payment-service writes it. */
    static final Map<String, String> REDIS = new ConcurrentHashMap<>();
    static volatile boolean redisDown;
    static final AtomicInteger redisReads = new AtomicInteger();

    @SuppressWarnings("unchecked")
    static StringRedisTemplate fakeRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(inv -> {
            redisReads.incrementAndGet();
            if (redisDown) {
                throw new RedisConnectionFailureException("down");
            }
            return REDIS.get(inv.<String>getArgument(0));
        });
        return redis;
    }

    /** What a refused call answers, compared strictly as JSON. */
    private static final String REFUSAL = """
            {"code":"403 FORBIDDEN","message":"Sign in to the InnBucks app to pay with points.",
             "data":{"errorCode":"PHONE_NOT_PROVEN"}}
            """;

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GlobalExceptionHandler.class})
    static class Ctx {
        @Bean JwtUtil jwtUtil() { return new JwtUtil(SECRET); }
        @Bean RevokedTokenDenylist revokedTokenDenylist() { return mock(RevokedTokenDenylist.class); }
        @Bean TokenVersionStore tokenVersionStore() { return mock(TokenVersionStore.class); }
        @Bean LoyaltySessionRevocations loyaltySessionRevocations(PaymentMetrics metrics) {
            return new LoyaltySessionRevocations(fakeRedis(), metrics);
        }
        @Bean JwtFilter jwtFilter(JwtUtil u, RevokedTokenDenylist d, TokenVersionStore s,
                                  LoyaltySessionRevocations r) {
            return new JwtFilter(u, d, s, r);
        }
        @Bean MetricsScrapeAuthFilter metricsScrapeAuthFilter() { return new MetricsScrapeAuthFilter(""); }
        @Bean MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
        @Bean PaymentMetrics paymentMetrics(MeterRegistry registry) { return new PaymentMetrics(registry); }
        @Bean LoyaltyServiceClient loyaltyServiceClient() { return mock(LoyaltyServiceClient.class); }
        @Bean PaynowPaymentService paynowPaymentService() { return mock(PaynowPaymentService.class); }
        /** The real controller; its other collaborators are never reached from shop checkout. */
        @Bean PaymentController paymentController(LoyaltyServiceClient loyalty, PaymentMetrics metrics) {
            return new PaymentController(loyalty, metrics, mock(InnbucksPaymentService.class),
                    mock(ZimswitchCardPaymentService.class), new ZimswitchProperties(),
                    mock(EcocashPaymentService.class), mock(PaymentRecordService.class),
                    mock(PaymentRepository.class));
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired LoyaltyServiceClient loyalty;
    @Autowired MeterRegistry registry;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        Mockito.reset(loyalty);
        REDIS.clear();
        redisDown = false;
        redisReads.set(0);
    }

    // ---- the token shapes, as their issuers mint them -------------------------

    /** user-service's /auth/exchange (the Super app), kept on every refresh: AuthService.buildResponse. */
    static Map<String, Object> superAppSession() {
        Map<String, Object> c = accessToken(List.of("CUSTOMER"));
        c.put("phoneProof", true);
        return c;
    }

    /** user-service's LoyaltySessionTokenIssuer (an SMS code), or loyalty-service's own issuer. */
    static Map<String, Object> phoneScoped(String marker) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("jti", UUID.randomUUID().toString());
        c.put("sub", PHONE);
        c.put("roles", List.of());
        c.put("services", List.of(marker));
        c.put("phoneNumber", PHONE);
        return c;
    }

    /** AuthService.buildResponse's access token, before any phone-proof marker. */
    static Map<String, Object> accessToken(List<String> roles) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("sub", PHONE);
        c.put("roles", roles);
        c.put("perms", List.of());
        c.put("services", List.of("ticketing", "loyalty"));
        c.put("tier", 1);
        c.put("verified", false);
        c.put("tokenVersion", 0);
        c.put("userUuid", UUID.randomUUID().toString());
        c.put("phoneNumber", PHONE);
        c.put("homeCountry", "ZW");
        return c;
    }

    static Map<String, Object> with(Map<String, Object> claims, String name, Object value) {
        claims.put(name, value);
        return claims;
    }

    static Map<String, Object> without(Map<String, Object> claims, String name) {
        claims.remove(name);
        return claims;
    }

    static String sign(Map<String, Object> claims) {
        return sign(claims, Instant.now());
    }

    /** Signed with {@code iat} = {@code issuedAt}, or no {@code iat} when null. */
    static String sign(Map<String, Object> claims, Instant issuedAt) {
        var builder = Jwts.builder()
                .claims(claims)
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .expiration(new Date(System.currentTimeMillis() + 60_000));
        if (issuedAt != null) {
            builder.issuedAt(Date.from(issuedAt));
        }
        return builder.signWith(KEY, Jwts.SIG.HS256).compact();
    }

    private ResultActions checkout(Map<String, Object> claims, String body) throws Exception {
        return checkout(sign(claims), body);
    }

    private ResultActions checkout(String token, String body) throws Exception {
        return mvc.perform(post("/payments/shop-checkout")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    /** What loyalty's sign-out of {@link #PHONE} at {@code at} leaves in Redis: its second plus one. */
    private static void loyaltySignsThePhoneOut(Instant at) {
        REDIS.put(SIGN_OUT_KEY, Long.toString(at.getEpochSecond() + 1));
    }

    private double revocations(String outcome) {
        Counter c = registry.find("payment.loyalty_session_revocation").tag("outcome", outcome).counter();
        assertThat(c).as("payment.loyalty_session_revocation{outcome=%s} is registered", outcome).isNotNull();
        return c.count();
    }

    /** A valid POINTS checkout whose body names ANOTHER phone: the token decides whose points. */
    private static String pointsBody() {
        return """
                {"shopId":"5b1c2d3e-4567-890a-bcde-f01234567890","msisdn":"+263779999999",
                 "paymentMethod":"POINTS","pointsAmount":200.0000}
                """;
    }

    private double refused() {
        Counter c = registry.find("payment.phone_proof.refused").tag("endpoint", "shop-checkout").counter();
        assertThat(c).as("payment.phone_proof.refused{endpoint=shop-checkout} is registered").isNotNull();
        return c.count();
    }

    /** Every payment.shop_checkout{outcome, mode} counted so far. */
    private double checkoutOutcomes() {
        return registry.find("payment.shop_checkout").counters().stream().mapToDouble(Counter::count).sum();
    }

    private void loyaltyAnswers() {
        when(loyalty.shopCheckout(any(), any(), any(), any(), any()))
                .thenReturn(new LoyaltyServiceClient.CheckoutResult(
                        UUID.fromString("5b1c2d3e-4567-890a-bcde-f01234567890"), UUID.randomUUID(),
                        UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ZERO, new BigDecimal("200.0000"),
                        BigDecimal.ZERO, new BigDecimal("1600.0000"), null, UUID.randomUUID()));
    }

    // ---- proven: these spend their OWN phone's points ---------------------------

    static Stream<Arguments> provenSessions() {
        return Stream.of(
                Arguments.of("the Super app's session (roles [CUSTOMER], phoneProof true)", superAppSession()),
                Arguments.of("user-service's loyalty-otp session (an SMS code)", phoneScoped("loyalty-otp")),
                Arguments.of("loyalty-service's loyalty-session", phoneScoped("loyalty-session")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provenSessions")
    void aSessionThatProvedItsPhone_spendsThatPhonesPoints(String shape, Map<String, Object> claims)
            throws Exception {
        loyaltyAnswers();
        double before = refused();

        checkout(claims, pointsBody())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.data.msisdn").value(PHONE));

        verify(loyalty).shopCheckout(eq(UUID.fromString("5b1c2d3e-4567-890a-bcde-f01234567890")), eq(PHONE),
                any(), eq(new BigDecimal("200.0000")), any());
        assertThat(refused()).isEqualTo(before);
    }

    // ---- unproven: a phone the session only names --------------------------------

    static Stream<Arguments> unprovenSessions() {
        return Stream.of(
                Arguments.of("[CUSTOMER] without phoneProof (a password sign-in, or an account an admin set "
                        + "to CUSTOMER)", accessToken(List.of("CUSTOMER"))),
                Arguments.of("[SHOP_ADMIN] with the phone its supervisor typed",
                        with(with(accessToken(List.of("SHOP_ADMIN")), "merchantId", UUID.randomUUID().toString()),
                                "shopId", UUID.randomUUID().toString())),
                Arguments.of("[CUSTOMER, MERCHANT_ADMIN] (a business owner's password sign-in)",
                        accessToken(List.of("CUSTOMER", "MERCHANT_ADMIN"))),
                Arguments.of("[CUSTOMER, MERCHANT_ADMIN] even with phoneProof true",
                        with(accessToken(List.of("CUSTOMER", "MERCHANT_ADMIN")), "phoneProof", true)),
                Arguments.of("[GATE_SCANNER] with phoneProof true (a gate sign-in: it scans, nothing else)",
                        with(accessToken(List.of("GATE_SCANNER")), "phoneProof", true)),
                Arguments.of("[CUSTOMER] with the loyalty-otp marker but no phoneProof",
                        with(accessToken(List.of("CUSTOMER")), "services", List.of("loyalty-otp"))),
                Arguments.of("[CUSTOMER] with phoneProof the string \"true\"",
                        with(accessToken(List.of("CUSTOMER")), "phoneProof", "true")),
                Arguments.of("no roles and services [loyalty] (not the phone-scoped marker)",
                        with(phoneScoped("loyalty-otp"), "services", List.of("loyalty"))),
                Arguments.of("no roles, no services, no phoneProof (a bare token naming a phone)",
                        without(without(phoneScoped("loyalty-otp"), "roles"), "services")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unprovenSessions")
    void aSessionThatOnlyNamesAPhone_isRefused403_andNothingIsSpent(String shape, Map<String, Object> claims)
            throws Exception {
        loyaltyAnswers(); // loyalty WOULD spend the points: only the rule stops it
        double before = refused();

        checkout(claims, pointsBody())
                .andExpect(status().isForbidden())
                .andExpect(content().json(REFUSAL, JsonCompareMode.STRICT));

        verifyNoInteractions(loyalty);
        assertThat(refused()).isEqualTo(before + 1);
    }

    // ---- loyalty's sign-out ends a phone-scoped session here too ----------------

    @ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"loyalty-session", "loyalty-otp"})
    void aLoyaltySessionLoyaltySignedOut_isRefused403_whileOneIssuedAfterTheSignOutSpends(String marker)
            throws Exception {
        loyaltyAnswers(); // loyalty WOULD spend the points: only the sign-out stops it
        Instant signedOutAt = Instant.now().minusSeconds(30);
        loyaltySignsThePhoneOut(signedOutAt);
        double refusedBefore = refused();
        double revokedBefore = revocations("revoked");

        checkout(sign(phoneScoped(marker), signedOutAt.minusSeconds(60)), pointsBody())
                .andExpect(status().isForbidden())
                .andExpect(content().json(REFUSAL, JsonCompareMode.STRICT));
        verifyNoInteractions(loyalty);
        assertThat(refused()).isEqualTo(refusedBefore + 1);
        assertThat(revocations("revoked")).isEqualTo(revokedBefore + 1);

        checkout(sign(phoneScoped(marker), signedOutAt.plusSeconds(2)), pointsBody())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.msisdn").value(PHONE));
        verify(loyalty).shopCheckout(any(), eq(PHONE), any(), any(), any());
        assertThat(refused()).isEqualTo(refusedBefore + 1);
    }

    @Test
    void aLoyaltySessionWithNoIat_cannotBeDated_andIsRefusedUnderASignOut() throws Exception {
        loyaltySignsThePhoneOut(Instant.now().minusSeconds(30));

        checkout(sign(phoneScoped("loyalty-session"), null), pointsBody())
                .andExpect(status().isForbidden())
                .andExpect(content().json(REFUSAL, JsonCompareMode.STRICT));
        verifyNoInteractions(loyalty);
    }

    @Test
    void redisDown_failsOpen_aLoyaltySessionStillSpends_andItIsCounted() throws Exception {
        loyaltyAnswers();
        loyaltySignsThePhoneOut(Instant.now().minusSeconds(30));
        redisDown = true;
        double unavailableBefore = revocations("unavailable");

        checkout(sign(phoneScoped("loyalty-session"), Instant.now().minusSeconds(120)), pointsBody())
                .andExpect(status().isOk());

        verify(loyalty).shopCheckout(any(), eq(PHONE), any(), any(), any());
        assertThat(revocations("unavailable")).isEqualTo(unavailableBefore + 1);
    }

    @Test
    void theSignOutIsReadOnlyForALoyaltySession() throws Exception {
        // A Super app session has its own sign-out (the fleet's token version):
        // loyalty's cutoff for the same phone is not its business, and not read.
        loyaltyAnswers();
        loyaltySignsThePhoneOut(Instant.now().minusSeconds(30));

        checkout(sign(superAppSession(), Instant.now().minusSeconds(120)), pointsBody())
                .andExpect(status().isOk());
        checkout(accessToken(List.of("SHOP_ADMIN")), pointsBody())
                .andExpect(status().isForbidden());

        assertThat(redisReads.get()).isZero();
    }

    @Test
    void theRefusalComesBeforeTheRequestIsChecked() throws Exception {
        // A cash body is a 400 for a proven session (validateAmounts). An
        // unproven one never gets that far: 403, and nothing is counted as a
        // checkout outcome.
        String cash = """
                {"shopId":"5b1c2d3e-4567-890a-bcde-f01234567890","paymentMethod":"CASH","cashAmount":10.00}
                """;

        double outcomesBefore = checkoutOutcomes();

        checkout(accessToken(List.of("CUSTOMER")), cash)
                .andExpect(status().isForbidden())
                .andExpect(content().json(REFUSAL, JsonCompareMode.STRICT));

        verifyNoInteractions(loyalty);
        assertThat(checkoutOutcomes()).isEqualTo(outcomesBefore);

        checkout(superAppSession(), cash)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith(
                        "paymentMethod=CASH is not accepted")));
    }

    @Test
    void theRefusalCounter_isRegisteredAtZero() {
        MeterRegistry fresh = new SimpleMeterRegistry();
        new PaymentMetrics(fresh);

        Counter c = fresh.find("payment.phone_proof.refused").tag("endpoint", "shop-checkout").counter();
        assertThat(c).as("registered before the first refusal, so increase() sees it").isNotNull();
        assertThat(c.count()).isZero();
        assertThat(PaymentMetrics.PHONE_PROOF_ENDPOINTS).containsExactly(PaymentController.SHOP_CHECKOUT_ENDPOINT);
    }

    @Test
    void theSwagger403Example_isExactlyWhatIsSent() throws Exception {
        ApiResponses responses = PaymentController.class
                .getMethod("shopCheckout", ShopCheckoutRequest.class, Authentication.class)
                .getAnnotation(ApiResponses.class);
        List<ApiResponse> forbidden = Arrays.stream(responses.value())
                .filter(r -> r.responseCode().equals("403")).toList();
        assertThat(forbidden).as("one 403 response").hasSize(1);
        ExampleObject[] examples = forbidden.get(0).content()[0].examples();
        assertThat(examples).hasSize(1);
        assertThat(examples[0].name()).isEqualTo("Phone not proven");

        String sent = checkout(accessToken(List.of("CUSTOMER")), pointsBody())
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        ObjectMapper json = new ObjectMapper();
        assertThat(json.readTree(sent)).isEqualTo(json.readTree(examples[0].value()));
    }
}
