package com.innbucks.userservice.service;

import com.innbucks.userservice.cells.CellAffinityChecker;
import com.innbucks.userservice.dto.AuthResponseDTO;
import com.innbucks.userservice.entity.CustomerProfile;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.FederationAssertionVerifier;
import com.innbucks.userservice.security.FederationAssertionVerifierTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Pins what {@code POST /auth/exchange} promises. A REAL verifier with a
 * generated keypair so the signature path is exercised, everything else
 * mocked. Pure Mockito — no Spring, no Docker.
 */
class FederatedLoginServiceTest {

    private static final String ISSUER = "innbucks-middleware";
    private static final String AUDIENCE = "innbucks-foundry";
    private static final String PHONE = "+263771234567";
    private static final AuditContext CTX = new AuditContext("10.0.0.1", "app/2.3.0");

    private static KeyPair keyPair;

    private FederationAssertionVerifier verifier;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private UserRepository userRepository;
    private CustomerProfileRepository profileRepository;
    private PasswordEncoder passwordEncoder;
    private AuthService authService;
    private LoyaltyServiceClient loyalty;
    private AuditService auditService;
    private CellAffinityChecker affinity;

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        keyPair = gen.generateKeyPair();
    }

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        verifier = new FederationAssertionVerifier(
                FederationAssertionVerifierTest.pem(keyPair.getPublic()), "", ISSUER, AUDIENCE, 300);
        verifier.parseKeys();
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        userRepository = mock(UserRepository.class);
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        profileRepository = mock(CustomerProfileRepository.class);
        when(profileRepository.save(any(CustomerProfile.class))).thenAnswer(inv -> inv.getArgument(0));
        passwordEncoder = mock(PasswordEncoder.class);
        when(passwordEncoder.encode(anyString())).thenReturn("$argon2id$unusable");
        authService = mock(AuthService.class);
        when(authService.issuePhoneProofToken(any(User.class), any())).thenReturn(
                AuthResponseDTO.builder().token("access").refreshToken("refresh").roles(List.of("CUSTOMER")).build());
        loyalty = mock(LoyaltyServiceClient.class);
        auditService = mock(AuditService.class);
        affinity = mock(CellAffinityChecker.class);
        // The real prefix rule with nothing adopted: a +263 number homes in ZW.
        when(affinity.homeCountryFor(any())).thenReturn("ZW");
    }

    private FederatedLoginService service(boolean enabled) {
        return new FederatedLoginService(enabled, verifier, redis, userRepository, profileRepository,
                passwordEncoder, authService, loyalty, auditService, affinity, "ZW");
    }

    private static String assertion(String subject, String jti, long ttl) {
        return FederationAssertionVerifierTest.assertion(
                keyPair.getPrivate(), subject, ISSUER, AUDIENCE, Instant.now(), ttl, jti);
    }

    private static User customer(boolean active) {
        return User.builder()
                .id(7L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.CUSTOMER)).active(active).approved(true)
                .password("x").build();
    }

    private static ResponseStatusException statusOf(Runnable call) {
        try {
            call.run();
        } catch (ResponseStatusException e) {
            return e;
        }
        throw new AssertionError("expected a ResponseStatusException");
    }

    // ------------------------------------------------------------------
    // Feature gates
    // ------------------------------------------------------------------

    @Test
    @DisplayName("disabled = 404, and nothing is verified, looked up or audited")
    void disabled_is404() {
        ResponseStatusException ex = statusOf(() -> service(false).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(redis, userRepository, authService, auditService);
    }

    @Test
    @DisplayName("enabled but no public key = 503, not a stream of 401s")
    void halfProvisioned_is503() {
        verifier = new FederationAssertionVerifier("", "", ISSUER, AUDIENCE, 300);
        verifier.parseKeys();

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verifyNoInteractions(redis, userRepository, authService);
    }

    // ------------------------------------------------------------------
    // Refusals — all the same opaque 401
    // ------------------------------------------------------------------

    @Test
    @DisplayName("junk (malformed, or signed by no configured key) is an opaque 401, COUNTED and never audited")
    void junkAssertion_isOpaque401_countedNotAudited() throws Exception {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        UnauditedRefusals refusals = new UnauditedRefusals();
        refusals.setMeterRegistry(meters);
        FederatedLoginService service = service(true);
        service.setUnauditedRefusals(refusals);
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        String signedByAStranger = FederationAssertionVerifierTest.assertion(gen.generateKeyPair().getPrivate(),
                PHONE, ISSUER, AUDIENCE, Instant.now(), 60, "j-stranger");

        for (String junk : List.of("not.a.jws", "~~~", signedByAStranger)) {
            ResponseStatusException ex = statusOf(() -> service.exchange(junk, null, CTX));
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(ex.getReason()).isEqualTo(FederatedLoginService.REJECTED_REASON);
        }
        verifyNoInteractions(auditService, redis, userRepository, authService);
        assertThat(meters.get(UnauditedRefusals.METRIC).tag("endpoint", "exchange").tag("reason", "bad_assertion")
                .counter().count()).isEqualTo(3);
    }

    @Test
    @DisplayName("an assertion OUR key signed but whose claims fail (expired, wrong audience) is still audited")
    void signedButRefusedAssertion_isStillAudited() {
        String expired = FederationAssertionVerifierTest.assertion(keyPair.getPrivate(), PHONE, ISSUER, AUDIENCE,
                Instant.now().minusSeconds(3600), 60, "j-expired");
        String otherAudience = FederationAssertionVerifierTest.assertion(keyPair.getPrivate(), PHONE, ISSUER,
                "innbucks-loyalty", Instant.now(), 60, "j-aud");

        for (String signed : List.of(expired, otherAudience)) {
            ResponseStatusException ex = statusOf(() -> service(true).exchange(signed, null, CTX));
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        verify(auditService, org.mockito.Mockito.times(2)).recordFailure(
                eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), isNull(), any(),
                isNull(), any(), eq("bad_assertion"), any(), eq(CTX));
        verifyNoInteractions(redis, userRepository, authService);
    }

    @Test
    @DisplayName("a replayed jti is refused before any account work, with the same opaque 401")
    void replay_isRefused() {
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(false);

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getReason()).isEqualTo(FederatedLoginService.REJECTED_REASON);
        verify(auditService).recordFailure(eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), eq(PHONE), any(),
                eq(PHONE), any(), eq("replay"), any(), eq(CTX));
        verifyNoInteractions(userRepository, authService);
    }

    @Test
    @DisplayName("if the replay guard cannot be consulted the login is refused 503 — never issued unchecked")
    void replayGuardDown_failsClosed() {
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("down"));

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verifyNoInteractions(userRepository, authService);
    }

    @Test
    @DisplayName("the jti is burned for at least the assertion's remaining lifetime plus the grace window")
    void jtiTtlCoversTheAssertionLifetime() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(true)));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(CustomerProfile.builder().build()));

        service(true).exchange(assertion(PHONE, "j-ttl", 120), null, CTX);

        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(values).setIfAbsent(eq(FederatedLoginService.JTI_KEY_PREFIX + FederatedLoginService.sha256Hex("j-ttl")),
                eq("1"), ttl.capture());
        assertThat(ttl.getValue()).isGreaterThanOrEqualTo(Duration.ofSeconds(120 - 5).plus(FederatedLoginService.JTI_GRACE));
    }

    @Test
    @DisplayName("a business owner's first app sign-in adds CUSTOMER — the session is still CUSTOMER-only")
    void aBusinessOwner_gainsTheCustomerRole_atTheirFirstAppSignIn_andGetsACustomerSession() {
        // Registration gives an organizer or merchant admin the business role
        // only, and this sign-in used to refuse that account (not_a_customer),
        // so a business owner could never use the Super app on their number.
        User merchantAdmin = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN, User.Role.EVENT_ORGANIZER))
                .active(true).approved(true).password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(merchantAdmin));
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(profileRepository.findByUserId(9L)).thenReturn(Optional.empty());
        when(profileRepository.saveAndFlush(any(CustomerProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        service(true).exchange(assertion(PHONE, "j1", 60), null, CTX);

        assertThat(merchantAdmin.getRoles()).containsExactlyInAnyOrder("MERCHANT_ADMIN", "EVENT_ORGANIZER", "CUSTOMER");
        org.mockito.ArgumentCaptor<CustomerProfile> profile = org.mockito.ArgumentCaptor.forClass(CustomerProfile.class);
        verify(profileRepository).saveAndFlush(profile.capture());
        assertThat(profile.getValue().getRegistrationTier()).isEqualTo(1);
        assertThat(profile.getValue().isPhoneVerified()).isTrue();
        // The session is the scoped phone-proof mint (CUSTOMER only), never the business one.
        verify(authService).issuePhoneProofToken(merchantAdmin, null);
        verify(auditService).recordSuccess(eq(AuditEventType.AUTH_FEDERATED_LOGIN_SUCCESS), eq(PHONE), any(),
                eq(PHONE), any(), eq(Map.of("newAccount", false, "customerRoleAdded", true)), eq(CTX));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(value = User.Role.class,
            names = {"SHOP_USER", "SHOP_ADMIN", "PRODUCT_MANAGER", "CALL_CENTER_AGENT"})
    void anyOtherNonCustomerAccount_isStillRefused_andGainsNothing(User.Role role) {
        // Shop staff, and anything holding a staff role, stay refused.
        User account = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.EVENT_ORGANIZER, role)).active(true).approved(true)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(account));

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getReason()).isEqualTo(FederatedLoginService.REJECTED_REASON);
        verify(auditService).recordFailure(eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), eq(PHONE), any(),
                eq(PHONE), any(), eq("not_a_customer"), any(), eq(CTX));
        assertThat(account.getRoles()).doesNotContain("CUSTOMER");
        verify(authService, never()).issuePhoneProofToken(any(), any());
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void aBusinessOwnerNotYetApproved_isRefused_andGainsNothing() {
        User pending = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.EVENT_ORGANIZER)).active(false).approved(false)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(pending));

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).recordFailure(eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), eq(PHONE), any(),
                eq(PHONE), any(), eq("not_a_customer"), any(), eq(CTX));
        assertThat(pending.getRoles()).containsExactly("EVENT_ORGANIZER");
    }

    @Test
    @DisplayName("TIC-186: a registration never approved loses the number its owner just proved")
    void aSquattedNumber_isTakenBack_andItsOwnerSignsIn() {
        User pending = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.EVENT_ORGANIZER)).active(false).approved(false)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(pending));
        when(userRepository.releasePhoneOfUnapprovedRegistration(eq(9L), eq(PHONE), any())).thenReturn(1);
        FederatedLoginService svc = service(true);
        svc.setSquattedPhoneRelease(new SquattedPhoneRelease(userRepository, auditService,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        svc.exchange(assertion(PHONE, "j1", 60), null, CTX);

        org.mockito.ArgumentCaptor<User> minted = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(authService).issuePhoneProofToken(minted.capture(), any());
        assertThat(minted.getValue()).isNotSameAs(pending);
        assertThat(minted.getValue().getPhoneNumber()).isEqualTo(PHONE);
        assertThat(minted.getValue().getRoles()).containsExactly("CUSTOMER");
        verify(auditService).recordSuccess(eq(AuditEventType.REGISTRATION_PHONE_RELEASED), any(), any(),
                eq(String.valueOf(pending.getUserUuid())), any(), any(), eq(CTX));
        assertThat(pending.getRoles()).containsExactly("EVENT_ORGANIZER");
    }

    @Test
    @DisplayName("TIC-186: an approval that lands first wins: nothing is released and the sign-in is refused as before")
    void aSquattedNumber_whoseRegistrationWasJustApproved_isStillRefused() {
        User pending = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.EVENT_ORGANIZER)).active(false).approved(false)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(pending));
        when(userRepository.releasePhoneOfUnapprovedRegistration(eq(9L), eq(PHONE), any())).thenReturn(0);
        FederatedLoginService svc = service(true);
        svc.setSquattedPhoneRelease(new SquattedPhoneRelease(userRepository, auditService,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        ResponseStatusException ex = statusOf(() -> svc.exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(authService, never()).issuePhoneProofToken(any(), any());
        verify(auditService, never()).recordSuccess(eq(AuditEventType.REGISTRATION_PHONE_RELEASED), any(), any(),
                any(), any(), any(), any());
    }

    @Test
    @DisplayName("TIC-186: an APPROVED business account keeps its number")
    void anApprovedAccount_isNeverReleased() {
        User owner = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.SHOP_USER)).active(true).approved(true)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(owner));
        FederatedLoginService svc = service(true);
        svc.setSquattedPhoneRelease(new SquattedPhoneRelease(userRepository, auditService,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        statusOf(() -> svc.exchange(assertion(PHONE, "j1", 60), null, CTX));

        verify(userRepository, never()).releasePhoneOfUnapprovedRegistration(any(), any(), any());
    }

    @Test
    void aBusinessOwnerSwitchedOff_isRefused_andGainsNothing() {
        User deactivated = User.builder().id(9L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.EVENT_ORGANIZER)).active(false).approved(true)
                .password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(deactivated));

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).recordFailure(eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), eq(PHONE), any(),
                eq(PHONE), any(), eq("account_inactive"), any(), eq(CTX));
        assertThat(deactivated.getRoles()).containsExactly("EVENT_ORGANIZER");
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a DUAL-role account signs in — the shopkeeper who also shops, on one number")
    void dualRolePhone_signsInThroughTheScopedMint() {
        // The case that made scoping necessary. A merchant admin using the super
        // app to buy things, on the same number their shop runs on, is ordinary
        // and must work — so the not_a_customer guard has to let them past.
        // What stops phone possession becoming merchant authority is the MINT
        // they go through, not a refusal here.
        User shopkeeperWhoShops = User.builder()
                .id(11L).userUuid(UUID.randomUUID()).phoneNumber(PHONE)
                .roles(User.roleNames(User.Role.CUSTOMER, User.Role.MERCHANT_ADMIN))
                .active(true).approved(true).password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(shopkeeperWhoShops));

        AuthResponseDTO response = service(true).exchange(assertion(PHONE, "j1", 60), "device-1", CTX);

        assertThat(response.getToken()).isEqualTo("access");
        // issuePhoneProofToken, never issueToken: the difference between the two
        // IS the narrowing, so calling the wrong one would hand this account its
        // MERCHANT_ADMIN role and merchant scope off a phone proof alone.
        verify(authService).issuePhoneProofToken(shopkeeperWhoShops, "device-1");
        verify(authService, never()).issueToken(any(), any());
    }

    @Test
    @DisplayName("a sales agent (CUSTOMER + SALES_AGENT, V56) signs in to the app through the scoped mint")
    void salesAgent_signsInThroughTheScopedMint() {
        // An agent sells from the InnBucks app with their ordinary customer
        // session. SALES_AGENT is what forces 2FA on the portal; it must neither
        // refuse the app sign-in nor ride the phone-proof session.
        User agent = User.builder()
                .id(12L).userUuid(UUID.randomUUID()).phoneNumber(PHONE).email("tendai.moyo@gmail.com")
                .roles(User.roleNames(User.Role.CUSTOMER, User.Role.SALES_AGENT))
                .active(true).approved(true).password("x").build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(agent));
        when(profileRepository.findByUserId(12L)).thenReturn(Optional.of(
                CustomerProfile.builder().user(agent).registrationTier(1).build()));

        AuthResponseDTO response = service(true).exchange(assertion(PHONE, "j-agent", 60), "device-1", CTX);

        assertThat(response.getToken()).isEqualTo("access");
        verify(authService).issuePhoneProofToken(agent, "device-1");
        verify(authService, never()).issueToken(any(), any());
        // Nothing about the account changes at an app sign-in.
        assertThat(agent.getRoles()).containsExactlyInAnyOrder("CUSTOMER", "SALES_AGENT");
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("an inactive customer is refused with the same opaque 401")
    void inactiveCustomer_isRefused() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(false)));

        ResponseStatusException ex = statusOf(() -> service(true).exchange(assertion(PHONE, "j1", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).recordFailure(eq(AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED), eq(PHONE), any(),
                eq(PHONE), any(), eq("account_inactive"), any(), eq(CTX));
        verify(authService, never()).issuePhoneProofToken(any(), any());
    }

    // ------------------------------------------------------------------
    // Success paths
    // ------------------------------------------------------------------

    @Test
    @DisplayName("first sign-in creates a passwordless tier-1 CUSTOMER, stamps phoneVerified, tells loyalty, mints a login token")
    void newPhone_createsCustomerAndIssuesLogin() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());

        AuthResponseDTO response = service(true).exchange(assertion(PHONE, "j1", 60), "device-1", CTX);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        User user = saved.getValue();
        assertThat(user.getPhoneNumber()).isEqualTo(PHONE);
        assertThat(user.hasRole(User.Role.CUSTOMER)).isTrue();
        assertThat(user.getRoles()).containsExactly(User.Role.CUSTOMER.name());
        assertThat(user.isActive()).isTrue();
        assertThat(user.isApproved()).isTrue();
        assertThat(user.isMfaEnabled()).isFalse();
        assertThat(user.getHomeCountry()).isEqualTo("ZW");
        // No chosen password: the stored value is an encoder output, never a
        // plaintext this service could have logged or returned.
        assertThat(user.getPassword()).isEqualTo("$argon2id$unusable");
        verify(passwordEncoder).encode(anyString());

        ArgumentCaptor<CustomerProfile> profile = ArgumentCaptor.forClass(CustomerProfile.class);
        verify(profileRepository).save(profile.capture());
        assertThat(profile.getValue().getRegistrationTier()).isEqualTo(1);
        assertThat(profile.getValue().isPhoneVerified()).isTrue();
        assertThat(profile.getValue().getPhoneVerifiedAt()).isNotNull();
        assertThat(profile.getValue().isVerified()).isFalse();

        verify(loyalty).promoteUserByPhone(PHONE);
        verify(authService).issuePhoneProofToken(user, "device-1");
        verify(auditService).recordSuccess(eq(AuditEventType.AUTH_FEDERATED_LOGIN_SUCCESS), eq(PHONE), any(),
                eq(PHONE), any(), eq(Map.of("newAccount", true)), eq(CTX));
        assertThat(response.getToken()).isEqualTo("access");
        assertThat(response.getRefreshToken()).isEqualTo("refresh");
    }

    @Test
    @DisplayName("a returning customer is signed in without a new row; the phone-proof window is refreshed")
    void existingCustomer_isSignedIn() {
        User existing = customer(true);
        CustomerProfile profile = CustomerProfile.builder().user(existing).phoneVerified(false).build();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(existing));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(profile));

        service(true).exchange(assertion(PHONE, "j1", 60), null, CTX);

        verify(userRepository, never()).save(any());
        assertThat(profile.isPhoneVerified()).isTrue();
        assertThat(profile.getPhoneVerifiedAt()).isNotNull();
        verify(profileRepository).save(profile);
        verify(loyalty).promoteUserByPhone(PHONE);
        verify(authService).issuePhoneProofToken(existing, null);
        verify(auditService).recordSuccess(eq(AuditEventType.AUTH_FEDERATED_LOGIN_SUCCESS), eq(PHONE), any(),
                eq(PHONE), any(), eq(Map.of("newAccount", false)), eq(CTX));
    }

    @Test
    @DisplayName("the subject is canonicalised to E.164 before lookup — a local-format number finds the same customer")
    void subjectIsNormalisedBeforeLookup() {
        User existing = customer(true);
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(existing));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(CustomerProfile.builder().build()));

        service(true).exchange(assertion("0771234567", "j1", 60), null, CTX);

        verify(userRepository).findByPhoneNumber(PHONE);
        verify(affinity).requireDomesticMsisdn(PHONE);
        verify(loyalty).promoteUserByPhone(PHONE);
    }

    @Test
    @DisplayName("losing the create race to a concurrent first login re-reads the winner's row instead of failing")
    void createRace_reusesTheWinner() {
        User winner = customer(true);
        when(userRepository.findByPhoneNumber(PHONE))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(userRepository.save(any(User.class))).thenThrow(new DataIntegrityViolationException("uk_users_phone_country"));

        AuthResponseDTO response = service(true).exchange(assertion(PHONE, "j1", 60), null, CTX);

        assertThat(response.getToken()).isEqualTo("access");
        verify(authService).issuePhoneProofToken(winner, null);
    }

    @Test
    @DisplayName("a loyalty outage never fails the login")
    void loyaltyOutage_doesNotFailLogin() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(true)));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(CustomerProfile.builder().build()));
        when(loyalty.promoteUserByPhone(PHONE)).thenReturn(false);

        AuthResponseDTO response = service(true).exchange(assertion(PHONE, "j1", 60), null, CTX);

        assertThat(response.getToken()).isEqualTo("access");
    }

    // ------------------------------------------------------------------
    // Transaction boundaries: loyalty is told AFTER the sign-in commits
    // ------------------------------------------------------------------

    private FederatedLoginService transactional(com.innbucks.userservice.testsupport.RecordingTransactionManager tm) {
        FederatedLoginService service = service(true);
        service.setTransactionManager(tm);
        return service;
    }

    @Test
    @DisplayName("the account work and the mint run in one transaction; loyalty is told after it commits, with none open")
    void loyaltyIsToldAfterTheSignInCommits() {
        var tm = new com.innbucks.userservice.testsupport.RecordingTransactionManager();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(true)));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(CustomerProfile.builder().build()));
        java.util.List<Boolean> mintedInTransaction = new java.util.ArrayList<>();
        when(authService.issuePhoneProofToken(any(User.class), any())).thenAnswer(inv -> {
            mintedInTransaction.add(com.innbucks.userservice.testsupport.RecordingTransactionManager.inTransaction());
            return AuthResponseDTO.builder().token("access").refreshToken("refresh").build();
        });
        java.util.List<Boolean> promotedInTransaction = new java.util.ArrayList<>();
        when(loyalty.promoteUserByPhone(PHONE)).thenAnswer(inv -> {
            promotedInTransaction.add(com.innbucks.userservice.testsupport.RecordingTransactionManager.inTransaction());
            assertThat(tm.outcomes()).containsExactly(
                    com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome.COMMITTED);
            return true;
        });

        AuthResponseDTO response = transactional(tm).exchange(assertion(PHONE, "j-tx", 60), null, CTX);

        assertThat(response.getToken()).isEqualTo("access");
        assertThat(mintedInTransaction).containsExactly(true);
        assertThat(promotedInTransaction).containsExactly(false);
    }

    @Test
    @DisplayName("a sign-in whose database phase fails rolls back and tells loyalty nothing")
    void failedSignInPromotesNobody() {
        var tm = new com.innbucks.userservice.testsupport.RecordingTransactionManager();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(true)));
        when(profileRepository.findByUserId(7L)).thenReturn(Optional.of(CustomerProfile.builder().build()));
        when(authService.issuePhoneProofToken(any(User.class), any()))
                .thenThrow(new IllegalStateException("refresh token insert failed"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> transactional(tm).exchange(assertion(PHONE, "j-fail", 60), null, CTX))
                .isInstanceOf(IllegalStateException.class);

        verify(loyalty, never()).promoteUserByPhone(anyString());
        assertThat(tm.outcomes()).containsExactly(
                com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome.ROLLED_BACK);
    }

    @Test
    @DisplayName("a refused sign-in (inactive account) tells loyalty nothing and keeps its opaque 401")
    void refusedSignInPromotesNobody() {
        var tm = new com.innbucks.userservice.testsupport.RecordingTransactionManager();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(customer(false)));

        ResponseStatusException ex = statusOf(() -> transactional(tm).exchange(assertion(PHONE, "j-off", 60), null, CTX));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getReason()).isEqualTo(FederatedLoginService.REJECTED_REASON);
        verify(loyalty, never()).promoteUserByPhone(anyString());
        assertThat(tm.outcomes()).containsExactly(
                com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome.ROLLED_BACK);
    }

    @Test
    @DisplayName("a lost create race rolls its transaction back and signs in from a FRESH one that finds the winner")
    void createRace_retriesInAFreshTransaction() {
        var tm = new com.innbucks.userservice.testsupport.RecordingTransactionManager();
        User winner = customer(true);
        when(userRepository.findByPhoneNumber(PHONE))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(userRepository.save(any(User.class))).thenThrow(new DataIntegrityViolationException("uk_users_phone_country"));

        AuthResponseDTO response = transactional(tm).exchange(assertion(PHONE, "j-race", 60), "device-1", CTX);

        assertThat(response.getToken()).isEqualTo("access");
        assertThat(tm.outcomes()).containsExactly(
                com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome.ROLLED_BACK,
                com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome.COMMITTED);
        verify(authService).issuePhoneProofToken(winner, "device-1");
        verify(auditService).recordSuccess(eq(AuditEventType.AUTH_FEDERATED_LOGIN_SUCCESS), eq(PHONE), any(),
                eq(PHONE), any(), eq(Map.of("newAccount", false)), eq(CTX));
        verify(loyalty).promoteUserByPhone(PHONE);
        // The jti is burned once — the retry is not a second claim (which would read as a replay).
        verify(values).setIfAbsent(anyString(), eq("1"), any(Duration.class));
    }

    @Test
    @DisplayName("losing the race twice surfaces the original constraint violation, never the internal marker")
    void createRaceTwice_surfacesTheViolation() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());
        DataIntegrityViolationException violation = new DataIntegrityViolationException("uk_users_phone_country");
        when(userRepository.save(any(User.class))).thenThrow(violation);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service(true).exchange(assertion(PHONE, "j-race2", 60), null, CTX))
                .isSameAs(violation);
        verify(loyalty, never()).promoteUserByPhone(anyString());
        verify(authService, never()).issuePhoneProofToken(any(), any());
    }
}
