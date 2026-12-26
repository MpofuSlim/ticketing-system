package com.innbucks.userservice.service;

import com.innbucks.userservice.dto.*;
import com.innbucks.userservice.entity.CustomerProfile;
import com.innbucks.userservice.entity.TenantProfile;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.TenantProfileRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.TokenVersionPublisher;
import com.innbucks.userservice.testsupport.InMemoryTokenVersionBumper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AuthServiceTest {

    /** Lockout threshold the test profile pins — matches application.yaml default. */
    private static final int LOCKOUT_THRESHOLD = 7;
    /** Lockout duration the test profile pins — matches application.yaml default. */
    private static final int LOCKOUT_MINUTES = 30;

    /**
     * Inject the {@code @Value}-driven lockout config. Without this the
     * primitive defaults (0) would lock every account on its first
     * failed attempt, breaking every existing wrong-pw test.
     */
    private static AuthService withLockoutConfig(AuthService svc) {
        org.springframework.test.util.ReflectionTestUtils.setField(
                svc, "maxFailedLoginAttempts", LOCKOUT_THRESHOLD);
        org.springframework.test.util.ReflectionTestUtils.setField(
                svc, "lockoutDurationMinutes", LOCKOUT_MINUTES);
        // Every token_version bump goes through TokenVersionBumper; with no
        // database the in-memory double applies it to the entity the way
        // UPDATE ... RETURNING would. Tests that assert the Redis publish swap in
        // one wired to a mock publisher.
        org.springframework.test.util.ReflectionTestUtils.setField(
                svc, "tokenVersionBumper", new InMemoryTokenVersionBumper(null));
        // TIC-186: strikes and locks live per (account, address) in this store.
        svc.setLoginLockoutStore(new InMemoryLoginLockoutStore());
        return svc;
    }

    private static InMemoryLoginLockoutStore lockouts(AuthService svc) {
        return (InMemoryLoginLockoutStore) org.springframework.test.util.ReflectionTestUtils
                .getField(svc, "loginLockoutStore");
    }

    /** Seeds alice's (id 101) strikes for the no-address key {@link AuditContext#none()} counts under. */
    private static AuthService seeded(AuthService svc, int attempts, java.time.Instant lockedUntil) {
        if (attempts > 0 || lockedUntil != null) {
            lockouts(svc).put(101L, null, new LoginLockoutStore.State(attempts, lockedUntil));
        }
        return svc;
    }

    private static LoginLockoutStore.State aliceState(AuthService svc) {
        return lockouts(svc).find(101L, null).orElse(null);
    }

    private AuthService newService(UserRepository userRepo,
                                   TenantProfileRepository tenantRepo,
                                   PasswordEncoder encoder,
                                   JwtUtil jwt) {
        return withLockoutConfig(new AuthService(userRepo, tenantRepo,
                mock(CustomerProfileRepository.class), encoder, jwt,
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                mock(AuditService.class)));
    }

    private AuthService newService(UserRepository userRepo,
                                   TenantProfileRepository tenantRepo,
                                   CustomerProfileRepository customerRepo,
                                   PasswordEncoder encoder,
                                   JwtUtil jwt) {
        return withLockoutConfig(new AuthService(userRepo, tenantRepo, customerRepo, encoder, jwt,
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                mock(AuditService.class)));
    }

    /**
     * Overload that lets a test pass an explicit {@link RefreshTokenRepository}
     * mock so it can verify the bulk-revoke call that /auth/login fires for
     * single-active-session enforcement.
     */
    private AuthService newService(UserRepository userRepo,
                                   TenantProfileRepository tenantRepo,
                                   CustomerProfileRepository customerRepo,
                                   PasswordEncoder encoder,
                                   JwtUtil jwt,
                                   RefreshTokenRepository refreshRepo) {
        return withLockoutConfig(new AuthService(userRepo, tenantRepo, customerRepo, encoder, jwt,
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                refreshRepo,
                mock(AuditService.class)));
    }

    private RegisterRequestDTO baseRequest(String email, String phone, String... bundles) {
        RegisterRequestDTO req = new RegisterRequestDTO();
        req.setFirstName("Jane");
        req.setMiddleName("M");
        req.setLastName("Doe");
        req.setPhoneNumber(phone);
        req.setEmail(email);
        req.setCountry("Zimbabwe");
        req.setDefaultServices(List.of(bundles));
        return req;
    }

    @Test
    void register_loyaltyBundle_assignsMerchantAdminRole_pendingApproval() {
        UserRepository userRepo = mock(UserRepository.class);
        TenantProfileRepository tenantRepo = mock(TenantProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(userRepo.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepo.existsByPhoneNumber(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");

        RegisterRequestDTO req = baseRequest("ma@example.com", "0777000001", "loyalty");

        AuthResponseDTO response = newService(userRepo, tenantRepo, encoder, jwt).register(req);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(saved.capture());
        // No password is collected at registration — a placeholder hash is stored,
        // and the account is created inactive + unapproved (pending SUPER_ADMIN).
        assertEquals("hashed", saved.getValue().getPassword());
        assertFalse(saved.getValue().isActive());
        assertFalse(saved.getValue().isApproved());
        assertTrue(saved.getValue().getRoles().contains(User.Role.MERCHANT_ADMIN.name()));
        // Bundle list (not the expanded microservices) is what we store and surface
        assertEquals(new LinkedHashSet<>(List.of("loyalty")), saved.getValue().getDefaultServices());
        // Tenant profile is created only for business accounts (isBusiness=true).
        verify(tenantRepo, never()).save(any());
        assertEquals(List.of("MERCHANT_ADMIN"), response.getRoles());
        assertEquals(List.of("loyalty"), response.getDefaultServices());
        assertFalse(response.isMustChangePassword());
    }

    @Test
    void register_ticketingBundle_assignsEventOrganizerRole_pendingApproval() {
        UserRepository userRepo = mock(UserRepository.class);
        TenantProfileRepository tenantRepo = mock(TenantProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(userRepo.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepo.existsByPhoneNumber(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");

        RegisterRequestDTO req = baseRequest("eo@example.com", "0777111122", "ticketing");

        AuthResponseDTO response = newService(userRepo, tenantRepo, encoder, jwt).register(req);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(saved.capture());
        assertTrue(saved.getValue().getRoles().contains(User.Role.EVENT_ORGANIZER.name()));
        assertEquals(List.of("ticketing"), response.getDefaultServices());
        // No tenant profile for a non-business registration.
        verify(tenantRepo, never()).save(any());
    }

    @Test
    void register_bothBundles_grantsBothRoles() {
        UserRepository userRepo = mock(UserRepository.class);
        TenantProfileRepository tenantRepo = mock(TenantProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(userRepo.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepo.existsByPhoneNumber(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");

        RegisterRequestDTO req = baseRequest("multi@example.com", "0777999999", "ticketing", "loyalty");

        AuthResponseDTO response = newService(userRepo, tenantRepo, encoder, jwt).register(req);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(saved.capture());
        assertTrue(saved.getValue().getRoles().contains(User.Role.EVENT_ORGANIZER.name()));
        assertTrue(saved.getValue().getRoles().contains(User.Role.MERCHANT_ADMIN.name()));
        // Stored bundles, not the expanded set
        assertEquals(new LinkedHashSet<>(List.of("ticketing", "loyalty")),
                saved.getValue().getDefaultServices());
        verify(tenantRepo, never()).save(any());
        assertTrue(response.getRoles().contains("EVENT_ORGANIZER"));
        assertTrue(response.getRoles().contains("MERCHANT_ADMIN"));
        assertTrue(response.getDefaultServices().contains("ticketing"));
        assertTrue(response.getDefaultServices().contains("loyalty"));
    }

    @Test
    void register_businessAccount_createsTenantProfileWithBpoNumber() {
        UserRepository userRepo = mock(UserRepository.class);
        TenantProfileRepository tenantRepo = mock(TenantProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(userRepo.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepo.existsByPhoneNumber(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");

        RegisterRequestDTO req = baseRequest("biz@example.com", "0777333333", "ticketing");
        req.setBusiness(true);
        req.setBusinessName("InnBucks Ticketing Ltd");
        req.setBusinessAddress("123 Samora Machel Ave, Harare");
        req.setBusinessEmail("accounts@innbucks.co.zw");
        req.setBpoNumber("12345");

        newService(userRepo, tenantRepo, encoder, jwt).register(req);

        ArgumentCaptor<User> savedUser = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(savedUser.capture());
        assertTrue(savedUser.getValue().isBusiness());
        assertEquals("Zimbabwe", savedUser.getValue().getCountry());

        ArgumentCaptor<TenantProfile> savedProfile = ArgumentCaptor.forClass(TenantProfile.class);
        verify(tenantRepo).save(savedProfile.capture());
        assertEquals("InnBucks Ticketing Ltd", savedProfile.getValue().getBusinessName());
        assertEquals("123 Samora Machel Ave, Harare", savedProfile.getValue().getBusinessAddress());
        // businessEmail now captured at registration so it surfaces as the
        // organizer's email on event listings (was always null before).
        assertEquals("accounts@innbucks.co.zw", savedProfile.getValue().getBusinessEmail());
        assertEquals("12345", savedProfile.getValue().getBpoNumber());
    }

    @Test
    void register_businessAccount_businessEmailOptional_persistsNullWhenOmitted() {
        UserRepository userRepo = mock(UserRepository.class);
        TenantProfileRepository tenantRepo = mock(TenantProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(userRepo.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepo.existsByPhoneNumber(any())).thenReturn(false);
        when(encoder.encode(any())).thenReturn("hashed");

        // Business account with the required fields but NO businessEmail — it's
        // optional, so registration must succeed and the profile carries null.
        RegisterRequestDTO req = baseRequest("biz2@example.com", "0777444444", "ticketing");
        req.setBusiness(true);
        req.setBusinessName("No Email Co");
        req.setBusinessAddress("1 Nowhere St, Harare");
        req.setBpoNumber("67890");

        newService(userRepo, tenantRepo, encoder, jwt).register(req);

        ArgumentCaptor<TenantProfile> savedProfile = ArgumentCaptor.forClass(TenantProfile.class);
        verify(tenantRepo).save(savedProfile.capture());
        assertEquals("No Email Co", savedProfile.getValue().getBusinessName());
        assertNull(savedProfile.getValue().getBusinessEmail());
    }

    @Test
    void register_rejectsUnknownBundle() {
        UserRepository userRepo = mock(UserRepository.class);
        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                mock(PasswordEncoder.class), mock(JwtUtil.class));

        RegisterRequestDTO req = baseRequest("c@example.com", "0777222222", "not-a-bundle");

        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.register(req));
        // Wording rewritten in the descriptive-error pass — no more "Unknown service
        // bundle: X" jargon; the user sees "We don't recognise the service 'X'.
        // Available services: …" and the GlobalExceptionHandler surfaces it 1:1 via
        // the ResponseStatusException branch (raw RuntimeException would collapse
        // into "We couldn't process your request").
        assertTrue(ex.getMessage().contains("We don't recognise the service"));
        assertTrue(ex.getMessage().contains("not-a-bundle"));
        verify(userRepo, never()).save(any());
    }

    @Test
    void register_rejectsDuplicateEmail() {
        UserRepository userRepo = mock(UserRepository.class);
        when(userRepo.existsByEmailIgnoreCase("dup@example.com")).thenReturn(true);
        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                mock(PasswordEncoder.class), mock(JwtUtil.class));

        RegisterRequestDTO req = baseRequest("dup@example.com", "0777000002", "loyalty");

        org.springframework.web.server.ResponseStatusException ex = assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> service.register(req));
        // getReason() is what GlobalExceptionHandler.handleResponseStatus puts on
        // the wire — that's the user-facing copy. (getMessage() formats it as
        // "400 BAD_REQUEST \"…\"" and isn't what the client sees.)
        assertEquals("Email already registered", ex.getReason());
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(userRepo, never()).save(any());
    }

    @Test
    void login_withValidEmail_issuesToken_andExpandsServicesInJwt() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder()
                .id(1L)
                .email("u@example.com").password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .defaultServices(new LinkedHashSet<>(List.of("loyalty")))
                .active(true).mfaEnabled(false).build();
        when(userRepo.findByEmail("u@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        // The JWT services claim should be the expanded microservices for the loyalty bundle.
        // MERCHANT_ADMIN — JwtUtil emits no name claims for staff roles.
        when(jwt.generateToken(eq("u@example.com"), eq(List.of("MERCHANT_ADMIN")), any(),
                eq(List.of("loyalty", "payments")), eq(4), eq(true), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("pw");

        AuthResponseDTO resp = newService(userRepo, mock(TenantProfileRepository.class),
                encoder, jwt).login(req, null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals("tok", resp.getToken());
        assertEquals(List.of("MERCHANT_ADMIN"), resp.getRoles());
        // Response surfaces the bundle, not the expanded services
        assertEquals(List.of("loyalty"), resp.getDefaultServices());
    }

    @Test
    void login_superAdmin_jwtCarriesAllMicroservices() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder()
                .id(1L)
                .email("admin@innbucks.co.zw").password("hashed")
                .roles(User.roleNames(User.Role.SUPER_ADMIN))
                .defaultServices(new LinkedHashSet<>(List.of("ticketing", "loyalty")))
                .active(true).build();
        when(userRepo.findByEmail("admin@innbucks.co.zw")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        // This superadmin has no stored country, so the JWT country claim
        // defaults to Zimbabwe (see login_superAdminWithoutCountry_* below).
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), isNull(), isNull(), isNull(),
                any(), any(), any(), anyLong(), eq("Zimbabwe"), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("admin@innbucks.co.zw"); req.setPassword("pw");

        AuthResponseDTO resp = newService(userRepo, mock(TenantProfileRepository.class),
                encoder, jwt).login(req, null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals(List.of("SUPER_ADMIN"), resp.getRoles());
        assertEquals(List.of("ticketing", "loyalty"), resp.getDefaultServices());

        // Verify the JWT was issued with the expanded set covering every microservice.
        ArgumentCaptor<List<String>> servicesCaptor = ArgumentCaptor.forClass(List.class);
        verify(jwt).generateToken(any(), any(), any(), servicesCaptor.capture(), anyInt(), anyBoolean(), isNull(), isNull(), isNull(),
                any(), any(), any(), anyLong(), eq("Zimbabwe"), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        List<String> services = servicesCaptor.getValue();
        assertTrue(services.contains("events"));
        assertTrue(services.contains("seats"));
        assertTrue(services.contains("bookings"));
        assertTrue(services.contains("payments"));
        assertTrue(services.contains("loyalty"));
    }

    @Test
    void login_superAdminWithoutCountry_defaultsCountryClaimToZimbabwe() {
        // admin@innbucks.co.zw is seeded with no country. event-service's
        // createEvent rejects a token that carries no country claim, so the
        // superadmin must default to Zimbabwe rather than mint a country-less
        // token that fails downstream.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder()
                .id(1L)
                .email("admin@innbucks.co.zw").password("hashed")
                .roles(User.roleNames(User.Role.SUPER_ADMIN))
                .active(true).build(); // no country stored
        when(userRepo.findByEmail("admin@innbucks.co.zw")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("admin@innbucks.co.zw"); req.setPassword("pw");

        newService(userRepo, mock(TenantProfileRepository.class), encoder, jwt)
                .login(req, null, com.innbucks.userservice.service.AuditContext.none());

        ArgumentCaptor<String> countryCaptor = ArgumentCaptor.forClass(String.class);
        verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), countryCaptor.capture(), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        assertEquals("Zimbabwe", countryCaptor.getValue(),
                "SUPER_ADMIN with no stored country must default the JWT country claim to Zimbabwe");
    }

    @Test
    void login_superAdminWithExplicitCountry_keepsItsOwnCountry() {
        // The default only fills a gap — a superadmin that already carries a
        // country keeps it; we don't clobber real data with the fallback.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder()
                .id(2L)
                .email("admin-ke@innbucks.co.ke").password("hashed")
                .roles(User.roleNames(User.Role.SUPER_ADMIN))
                .country("Kenya")
                .active(true).build();
        when(userRepo.findByEmail("admin-ke@innbucks.co.ke")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("admin-ke@innbucks.co.ke"); req.setPassword("pw");

        newService(userRepo, mock(TenantProfileRepository.class), encoder, jwt)
                .login(req, null, com.innbucks.userservice.service.AuditContext.none());

        ArgumentCaptor<String> countryCaptor = ArgumentCaptor.forClass(String.class);
        verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), countryCaptor.capture(), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        assertEquals("Kenya", countryCaptor.getValue(),
                "An explicit country on a SUPER_ADMIN must NOT be overridden by the Zimbabwe default");
    }

    @Test
    void login_withValidPhoneNumber_issuesTokenWithCustomerTier() {
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        // Stored in canonical E.164 (as registration now persists it).
        User user = User.builder()
                .id(7L)
                .phoneNumber("+263777000099").password("hashed")
                .roles(User.roleNames(User.Role.CUSTOMER))
                .active(true).mfaEnabled(false).build();
        CustomerProfile profile = CustomerProfile.builder()
                .user(user).registrationTier(2).verified(false).build();
        when(userRepo.findByPhoneNumber("+263777000099")).thenReturn(Optional.of(user));
        when(customerRepo.findByUserId(7L)).thenReturn(Optional.of(profile));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(eq("+263777000099"), eq(List.of("CUSTOMER")), any(),
                any(), eq(2), eq(false), eq("+263777000099"), isNull(), isNull(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        // Customer types the national/local form — login normalises it to the
        // stored E.164 before lookup, so it still resolves to the one account.
        req.setIdentifier("0777000099"); req.setPassword("pw");

        AuthResponseDTO resp = newService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt).login(req, null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals("tok", resp.getToken());
        assertEquals(List.of("CUSTOMER"), resp.getRoles());
        assertEquals(2, resp.getTier());
        assertEquals(Boolean.FALSE, resp.getVerified());
    }

    @Test
    void login_mintsTheAccountsStoredHomeCell_notOneDerivedFromItsPhone() {
        // Shop staff are stamped with this cell's country at creation whatever
        // their phone is. The token must carry that, or a till operator with a
        // South African number is refused 409 wrong_cell by every service.
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder()
                .id(8L).email("till@gaap.co.za")
                .phoneNumber("+27832994054").homeCountry("ZW").password("hashed")
                .roles(User.roleNames(User.Role.CUSTOMER))
                .active(true).approved(true).mfaEnabled(false).build();
        when(userRepo.findByEmail("till@gaap.co.za")).thenReturn(Optional.of(user));
        when(customerRepo.findByUserId(8L)).thenReturn(Optional.of(CustomerProfile.builder()
                .user(user).registrationTier(1).verified(false).build()));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("till@gaap.co.za"); req.setPassword("pw");
        newService(userRepo, mock(TenantProfileRepository.class), customerRepo, encoder, jwt)
                .login(req, null, com.innbucks.userservice.service.AuditContext.none());

        verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), eq("+27832994054"), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), eq("ZW"), anyBoolean());
    }

    @Test
    void login_withWrongPassword_throws() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        // Active + approved account (i.e. a normal loggable user) so the flow
        // reaches the password check — an unapproved account would short-circuit
        // to the pending-approval branch instead.
        User user = User.builder().id(1L).email("u@example.com").password("hashed")
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).approved(true).build();
        when(userRepo.findByEmail("u@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(false);

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("wrong");

        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class));
        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.login(req, null, com.innbucks.userservice.service.AuditContext.none()));
        assertEquals("Invalid credentials", ex.getMessage());
    }

    @Test
    void login_withInactiveAccount_throws() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        // Deactivated = previously approved (approved=true) then switched off
        // (active=false). Distinct from a never-approved pending account: this
        // one has a real password and must fall through to the not-active check
        // after the password matches, NOT the pending-approval branch.
        User user = User.builder().id(1L).email("u@example.com").password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .active(false).approved(true).build();
        when(userRepo.findByEmail("u@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(true);

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("pw");

        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class));
        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.login(req, null, com.innbucks.userservice.service.AuditContext.none()));
        assertTrue(ex.getMessage().toLowerCase().contains("not active"));
    }

    @Test
    void login_pendingApprovalAccount_throwsPendingApproval_withoutCheckingPassword() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        // Registered via /auth/register: inactive + unapproved, carrying only an
        // unusable placeholder password. Login must surface "pending approval",
        // NOT the generic "Invalid credentials" — and must never even reach the
        // password check (a pending account has no real password to match).
        User user = User.builder().id(42L).email("pending@example.com").password("placeholder-hash")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .active(false).approved(false).build();
        when(userRepo.findByEmail("pending@example.com")).thenReturn(Optional.of(user));

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("pending@example.com"); req.setPassword("anything-they-type");

        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class));
        AuthService.AccountPendingApprovalException ex = assertThrows(
                AuthService.AccountPendingApprovalException.class,
                () -> service.login(req, null, com.innbucks.userservice.service.AuditContext.none()));
        assertTrue(ex.getMessage().toLowerCase().contains("pending approval"));
        verify(encoder, never()).matches(any(), any());
    }

    @Test
    void login_withUnknownEmail_throws() {
        UserRepository userRepo = mock(UserRepository.class);
        when(userRepo.findByEmail(any())).thenReturn(Optional.empty());

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("missing@example.com"); req.setPassword("pw");

        AuthService service = newService(userRepo, mock(TenantProfileRepository.class),
                mock(PasswordEncoder.class), mock(JwtUtil.class));
        assertThrows(RuntimeException.class, () -> service.login(req, null, com.innbucks.userservice.service.AuditContext.none()));
    }

    @Test
    void login_withMfaEnabled_stillIssuesTokenDirectly() {
        // MFA-at-login is no longer enforced; the mfaEnabled flag doesn't block token issuance.
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = User.builder().id(1L).email("u@example.com").password("hashed")
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).mfaEnabled(true).build();
        CustomerProfile profile = CustomerProfile.builder()
                .user(user).registrationTier(1).verified(false).build();
        when(userRepo.findByEmail(any())).thenReturn(Optional.of(user));
        when(customerRepo.findByUserId(1L)).thenReturn(Optional.of(profile));
        when(encoder.matches(any(), any())).thenReturn(true);
        when(jwt.generateToken(eq("u@example.com"), eq(List.of("CUSTOMER")), any(),
                any(), anyInt(), anyBoolean(), isNull(), isNull(), isNull(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("pw");

        AuthResponseDTO resp = newService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt).login(req, null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals("tok", resp.getToken());
        assertFalse(resp.isMfaRequired());
    }

    @Test
    void login_bumpsTokenVersion_andRevokesAllPriorRefreshTokens() {
        // Single-active-session contract: a fresh login must invalidate
        // every previously-issued token for this user. The mechanism is
        // (1) increment users.token_version (every prior access token's
        // tokenVersion claim now mismatches, JwtFilter rejects them),
        // and (2) bulk-revoke the user's still-live refresh-token rows
        // (the previous device can't extend its session via /auth/refresh).
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);
        when(refreshRepo.revokeAllForUser(anyLong(), any())).thenReturn(2);

        User user = User.builder()
                .id(42L)
                .email("u@example.com")
                .firstName("U").lastName("U")
                .phoneNumber("0777000042")
                .password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .defaultServices(new LinkedHashSet<>(List.of("loyalty")))
                .active(true)
                .tokenVersion(7L) // already had 7 prior sessions
                .build();
        when(userRepo.findByEmail("u@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("pw");

        newService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, refreshRepo).login(req, null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals(8L, user.getTokenVersion(), "login must bump token_version by 1");
        verify(userRepo).save(user);
        verify(refreshRepo).revokeAllForUser(eq(42L), any());

        // The fresh access token must carry the BUMPED version (8), not the
        // pre-login one (7) — otherwise the very token we just issued would
        // be rejected by JwtFilter on the next request.
        ArgumentCaptor<Long> versionCaptor = ArgumentCaptor.forClass(Long.class);
        verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), versionCaptor.capture(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        assertEquals(8L, versionCaptor.getValue());
    }

    @Test
    void login_bumpsTokenVersion_publishesBumpedVersionToSharedRedis() {
        // A07 / CWE-613: the single-active-session bump must ALSO be mirrored to
        // the shared Redis (keyed by the SAME userUuid the JWT carries) so
        // downstream services reject the superseded session immediately, not
        // just user-service's own JwtFilter. The published version must be the
        // BUMPED value (8), matching the tokenVersion claim in the fresh token.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        TokenVersionPublisher publisher = mock(TokenVersionPublisher.class);

        UUID uuid = UUID.randomUUID();
        User user = User.builder()
                .id(42L)
                .userUuid(uuid)
                .email("u@example.com")
                .phoneNumber("0777000042")
                .password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .defaultServices(new LinkedHashSet<>(List.of("loyalty")))
                .active(true)
                .tokenVersion(7L)
                .build();
        when(userRepo.findByEmail("u@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        // The REAL bumper over the mocked repository: the password step's bump is
        // the atomic "only while still active" UPDATE, whose RETURNING value (8)
        // is what the entity, the token and the publish all carry.
        when(userRepo.incrementTokenVersionIfActive(42L)).thenReturn(8L);

        AuthService svc = newService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, publisher));

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("u@example.com"); req.setPassword("pw");

        svc.login(req, null, com.innbucks.userservice.service.AuditContext.none());

        // Same UUID that feeds the JWT userUuid claim; version is the bumped 8,
        // not 7 — and it is published AFTER COMMIT, never inside the transaction.
        verify(publisher).publishAfterCommit(uuid, 8L);
        verify(publisher, never()).publish(any(), anyLong());
        verify(userRepo, never()).incrementTokenVersion(anyLong());
        assertEquals(8L, user.getTokenVersion());
    }

    @Test
    void login_racingADeactivation_isRefused_andMintsNothing() {
        // The account read as active before the (slow) password check, but a
        // deactivation committed in between: the conditional bump matches no
        // row, so the login is refused with the ordinary inactive answer
        // instead of minting a session for a switched-off account.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);
        User user = User.builder().id(43L).userUuid(UUID.randomUUID()).email("race@example.com")
                .phoneNumber("0777000043").password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN)).active(true).tokenVersion(7L).build();
        when(userRepo.findByEmail("race@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(userRepo.incrementTokenVersionIfActive(43L)).thenReturn(null);

        AuthService svc = newService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, refreshRepo);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, mock(TokenVersionPublisher.class)));

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("race@example.com"); req.setPassword("pw");

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> svc.login(req, null, com.innbucks.userservice.service.AuditContext.none()));
        assertEquals("Account is not active. Please contact a SUPER_ADMIN for approval.", ex.getMessage());
        assertEquals(7L, user.getTokenVersion());
        verify(refreshRepo, never()).revokeAllForUser(anyLong(), any());
        verifyNoInteractions(jwt);
    }

    /** Alice (id 101). Her strikes, if any, are seeded into the service's store with {@link #seeded}. */
    private User aliceWithAttempts(int attempts, java.time.Instant lockedUntil) {
        return User.builder()
                .id(101L)
                .email("alice@example.com")
                .password("hashed")
                .roles(User.roleNames(User.Role.CUSTOMER))
                .active(true)
                .build();
    }

    private static LoginRequestDTO loginReq(String pw) {
        LoginRequestDTO r = new LoginRequestDTO();
        r.setIdentifier("alice@example.com");
        r.setPassword(pw);
        return r;
    }

    @Test
    void login_wrongPassword_incrementsFailedAttempts_butStaysBelowThreshold() {
        // Sixth strike (threshold is 7). Counter goes to 6; lockedUntil
        // stays null because we haven't crossed the line yet.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = aliceWithAttempts(5, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("wrong", "hashed")).thenReturn(false);

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class)), 5, null);
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> svc.login(loginReq("wrong"), null, com.innbucks.userservice.service.AuditContext.none()));

        // Still 400 — DIFFERENT exception type from AccountLockedException.
        assertEquals("Invalid credentials", ex.getMessage());
        assertFalse(ex instanceof AuthService.AccountLockedException,
                "Below-threshold failures must NOT throw the 423-mapped AccountLockedException");
        assertEquals(6, aliceState(svc).failedAttempts());
        assertNull(aliceState(svc).lockedUntil(),
                "lockedUntil must stay null while attempts < threshold");
    }

    @Test
    void login_wrongPasswordAtThreshold_locksAccount_butStillReturns400() {
        // Seventh strike → counter reaches threshold → lockedUntil
        // stamped. CRITICAL: still throws "Invalid credentials" (400),
        // NOT AccountLockedException (423). Otherwise the lockout-
        // transition response shape leaks identifier existence — an
        // attacker would know the account is real because they just
        // saw a 423.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = aliceWithAttempts(6, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(false);

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class)), 6, null);
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> svc.login(loginReq("wrong"), null, com.innbucks.userservice.service.AuditContext.none()));

        assertEquals("Invalid credentials", ex.getMessage(),
                "The lockout-triggering attempt MUST return the same 400 shape as wrong-pw " +
                        "on a nonexistent identifier — otherwise the response transition becomes " +
                        "an oracle for identifier enumeration.");
        assertFalse(ex instanceof AuthService.AccountLockedException);

        assertEquals(7, aliceState(svc).failedAttempts());
        assertNotNull(aliceState(svc).lockedUntil(),
                "lockedUntil must be stamped on the threshold-crossing attempt");
        assertTrue(aliceState(svc).lockedUntil().isAfter(java.time.Instant.now()),
                "lockedUntil must be in the future");
        // TIC-186: the account row itself carries no lock any more.
        assertNull(user.getLockedUntil());
    }

    @Test
    void login_throws423_whenAccountIsCurrentlyLocked_evenWithCorrectPassword() {
        // Correct password against a locked account must still 423.
        // Otherwise an attacker who lucky-guesses during the lockout
        // window sneaks in.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        java.time.Instant lockedUntil = java.time.Instant.now().plus(java.time.Duration.ofMinutes(20));
        User user = aliceWithAttempts(7, lockedUntil);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(true);  // would have passed!

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class)), 7, lockedUntil);
        AuthService.AccountLockedException ex = assertThrows(
                AuthService.AccountLockedException.class,
                () -> svc.login(loginReq("right"), null, com.innbucks.userservice.service.AuditContext.none()));
        assertEquals(lockedUntil, ex.getLockedUntil(),
                "423 response must carry the deadline the FE renders as a countdown");

        // Password check must NOT have run (short-circuit before it).
        verify(encoder, never()).matches(any(), any());
        // No state mutation — counter / lockout stay as-is.
        verify(userRepo, never()).save(any());
        assertEquals(7, aliceState(svc).failedAttempts());
        assertEquals(lockedUntil, aliceState(svc).lockedUntil());
    }

    @Test
    void login_throws423_whenAccountIsCurrentlyLocked_withWrongPassword() {
        // Wrong pw against a locked account: 423, NO counter increment,
        // NO write. The wrong attempt doesn't extend the lockout —
        // extending on lock-and-locked attempts would let an attacker
        // refresh the lockout forever and lock a victim out indefinitely.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        java.time.Instant lockedUntil = java.time.Instant.now().plus(java.time.Duration.ofMinutes(20));
        User user = aliceWithAttempts(7, lockedUntil);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class)), 7, lockedUntil);
        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.login(loginReq("wrong-again"), null, com.innbucks.userservice.service.AuditContext.none()));
        verify(encoder, never()).matches(any(), any());
        verify(userRepo, never()).save(any());
        assertEquals(7, aliceState(svc).failedAttempts());
        assertEquals(lockedUntil, aliceState(svc).lockedUntil());
    }

    @Test
    void login_expiredLockout_isAutoReset_andWrongPasswordIncrementsFromOne() {
        // Lockout window has elapsed. User retries with the wrong
        // password (typo). The counter must restart at 1 — NOT carry
        // forward the 7 strikes from before the lockout. Otherwise a
        // single mistake after waiting out the lockout would re-lock
        // immediately.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        java.time.Instant pastLockout = java.time.Instant.now().minus(java.time.Duration.ofMinutes(5));
        User user = aliceWithAttempts(7, pastLockout);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(false);

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                encoder, mock(JwtUtil.class)), 7, pastLockout);
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> svc.login(loginReq("wrong"), null, com.innbucks.userservice.service.AuditContext.none()));

        assertEquals("Invalid credentials", ex.getMessage());
        assertEquals(1, aliceState(svc).failedAttempts(),
                "Expired lockout must reset the counter — a single typo after waiting it out " +
                        "should NOT re-lock immediately");
        assertNull(aliceState(svc).lockedUntil(),
                "Auto-reset must clear the stale lockedUntil even on a failed attempt");
    }

    @Test
    void login_expiredLockout_andRightPassword_resetsCounterAndIssuesToken() {
        // Happy-path recovery: lockout served, user remembers password.
        // Counter resets, lockedUntil cleared, token issued.
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        java.time.Instant pastLockout = java.time.Instant.now().minus(java.time.Duration.ofMinutes(5));
        User user = aliceWithAttempts(7, pastLockout);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        CustomerProfile profile = CustomerProfile.builder().user(user).registrationTier(2).verified(true).build();
        when(customerRepo.findByUserId(101L)).thenReturn(Optional.of(profile));
        when(encoder.matches("right", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt), 7, pastLockout);
        AuthResponseDTO resp = svc.login(loginReq("right"), null, com.innbucks.userservice.service.AuditContext.none());

        assertEquals("tok", resp.getToken());
        assertNull(aliceState(svc), "successful login must clear this address's strikes and lock");
    }

    @Test
    void login_wrongPasswordAtThreshold_emitsBothLoginFailureAndAccountLockedAuditRows() {
        // Threshold-crossing wrong-pw must produce TWO audit events:
        // (1) AUTH_LOGIN_FAILURE with reason=wrong_password (same as
        //     every other wrong-pw — keeps dashboards consistent),
        // (2) AUTH_ACCOUNT_LOCKED — a separate marker so SOC dashboards
        //     can alert on the lockout event without grepping every
        //     failure for metadata.attempts==threshold.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        AuditService audit = mock(AuditService.class);
        User user = aliceWithAttempts(6, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(false);

        AuthService svc = withLockoutConfig(new AuthService(userRepo,
                mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, mock(JwtUtil.class),
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                audit));
        seeded(svc, 6, null);

        assertThrows(AuthService.InvalidCredentialsException.class,
                () -> svc.login(loginReq("wrong"), null, AuditContext.none()));

        verify(audit).recordFailure(
                eq(AuditEventType.AUTH_LOGIN_FAILURE),
                isNull(), eq(AuditService.ACTOR_TYPE_ANONYMOUS),
                eq("101"), eq(AuditService.TARGET_TYPE_USER),
                eq("wrong_password"),
                any(), any());
        verify(audit).recordSuccess(
                eq(AuditEventType.AUTH_ACCOUNT_LOCKED),
                isNull(), eq(AuditService.ACTOR_TYPE_SYSTEM),
                eq("101"), eq(AuditService.TARGET_TYPE_USER),
                any(), any());
    }

    @Test
    void login_aLockFromOneAddress_neverLocksTheOwnerOutFromAnother() {
        // TIC-186 (owner decision, 2026-12-16): seven wrong passwords from an
        // attacker's address lock that address only. The owner, signing in from
        // their own address with the right password, gets in.
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = aliceWithAttempts(0, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(customerRepo.findByUserId(101L)).thenReturn(Optional.of(
                CustomerProfile.builder().user(user).registrationTier(2).verified(true).build()));
        when(encoder.matches("wrong", "hashed")).thenReturn(false);
        when(encoder.matches("right", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");
        AuthService svc = newService(userRepo, mock(TenantProfileRepository.class), customerRepo, encoder, jwt);
        AuditContext attacker = new AuditContext("203.0.113.7", "bot", "ip:203.0.113.7");
        AuditContext owner = new AuditContext("198.51.100.4", "app", "ip:198.51.100.4");

        for (int i = 0; i < LOCKOUT_THRESHOLD; i++) {
            assertThrows(AuthService.InvalidCredentialsException.class,
                    () -> svc.login(loginReq("wrong"), null, attacker));
        }
        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.login(loginReq("right"), null, attacker),
                "the attacker's address stays locked, even with the right password");

        AuthResponseDTO resp = svc.login(loginReq("right"), null, owner);
        assertEquals("tok", resp.getToken(), "the owner's own address is not locked");
        assertTrue(lockouts(svc).find(101L, "ip:203.0.113.7").orElseThrow().lockedAt(java.time.Instant.now()),
                "the owner's success leaves the attacker's address locked");
        assertNull(user.getLockedUntil(), "nothing is stamped on the account itself");
    }

    @Test
    void login_lockedAccount_emitsRejectedLockedAuditRow_notFailure() {
        // A locked account being probed is structurally different from
        // wrong-pw. Separate audit type so "active brute-force against
        // a known-locked account" can be alerted as a distinct signal.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        AuditService audit = mock(AuditService.class);
        java.time.Instant lockedUntil = java.time.Instant.now().plus(java.time.Duration.ofMinutes(20));
        User user = aliceWithAttempts(7, lockedUntil);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));

        AuthService svc = withLockoutConfig(new AuthService(userRepo,
                mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, mock(JwtUtil.class),
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                audit));
        seeded(svc, 7, lockedUntil);

        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.login(loginReq("anything"), null, AuditContext.none()));

        verify(audit).recordFailure(
                eq(AuditEventType.AUTH_LOGIN_REJECTED_LOCKED),
                isNull(), eq(AuditService.ACTOR_TYPE_ANONYMOUS),
                eq("101"), eq(AuditService.TARGET_TYPE_USER),
                eq("account_locked"),
                any(), any());
        // MUST NOT emit AUTH_LOGIN_FAILURE — the row is already locked,
        // so this isn't a "wrong password" event, it's a "probe of a
        // known-locked account".
        verify(audit, never()).recordFailure(
                eq(AuditEventType.AUTH_LOGIN_FAILURE),
                any(), any(), any(), any(), any(), any(), any());
    }

    // ------------------------------------------------------------------
    // FC-111: anonymous failed sign-ins are audited once per address and
    // reason per window; wrong passwords on a real account always are.
    // ------------------------------------------------------------------

    private AuthService throttledService(UserRepository userRepo, PasswordEncoder encoder, AuditService audit) {
        AuthService svc = withLockoutConfig(new AuthService(userRepo,
                mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, mock(JwtUtil.class),
                mock(TokenRevocationService.class),
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                audit));
        svc.setSignInAuditThrottle(new SignInAuditThrottle(java.time.Duration.ofMinutes(10), 500));
        return svc;
    }

    @Test
    void fc111_unknownIdentifier_fromOneAddress_isAuditedOncePerWindow_fromAnotherAddressAgain() {
        UserRepository userRepo = mock(UserRepository.class);
        AuditService audit = mock(AuditService.class);
        when(userRepo.findByEmail(any())).thenReturn(Optional.empty());
        AuthService svc = throttledService(userRepo, mock(PasswordEncoder.class), audit);
        AuditContext first = new AuditContext("203.0.113.7", "bot", "ip:203.0.113.7");
        AuditContext second = new AuditContext("198.51.100.9", "bot", "ip:198.51.100.9");

        for (int i = 0; i < 5; i++) {
            LoginRequestDTO req = new LoginRequestDTO();
            req.setIdentifier("ghost" + i + "@example.com");
            req.setPassword("anything");
            assertThrows(AuthService.InvalidCredentialsException.class, () -> svc.login(req, null, first));
        }
        LoginRequestDTO other = new LoginRequestDTO();
        other.setIdentifier("ghost@example.com");
        other.setPassword("anything");
        assertThrows(AuthService.InvalidCredentialsException.class, () -> svc.login(other, null, second));

        // Every attempt is still refused the same way; only the rows are throttled.
        verify(audit, org.mockito.Mockito.times(2)).recordFailure(
                eq(AuditEventType.AUTH_LOGIN_FAILURE),
                isNull(), eq(AuditService.ACTOR_TYPE_ANONYMOUS),
                any(), eq(AuditService.TARGET_TYPE_USER),
                eq("unknown_identifier"),
                any(), any());
    }

    @Test
    void fc111_wrongPassword_onARealAccount_isAuditedEveryTime() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        AuditService audit = mock(AuditService.class);
        User user = aliceWithAttempts(0, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches(any(), any())).thenReturn(false);
        AuthService svc = throttledService(userRepo, encoder, audit);
        AuditContext ctx = new AuditContext("203.0.113.7", "bot", "ip:203.0.113.7");

        for (int i = 0; i < 3; i++) {
            assertThrows(AuthService.InvalidCredentialsException.class,
                    () -> svc.login(loginReq("wrong"), null, ctx));
        }

        verify(audit, org.mockito.Mockito.times(3)).recordFailure(
                eq(AuditEventType.AUTH_LOGIN_FAILURE),
                isNull(), eq(AuditService.ACTOR_TYPE_ANONYMOUS),
                eq("101"), eq(AuditService.TARGET_TYPE_USER),
                eq("wrong_password"),
                any(), any());
    }

    @Test
    void login_successfulAfterPartialFailures_resetsCounter() {
        // User fat-fingered the password twice (counter=2), then got
        // it right. Counter must reset to 0 — otherwise the next typo
        // weeks later would unfairly push them closer to lockout.
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User user = aliceWithAttempts(2, null);
        when(userRepo.findByEmail("alice@example.com")).thenReturn(Optional.of(user));
        CustomerProfile profile = CustomerProfile.builder().user(user).registrationTier(2).verified(true).build();
        when(customerRepo.findByUserId(101L)).thenReturn(Optional.of(profile));
        when(encoder.matches("right", "hashed")).thenReturn(true);
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), isNull(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        AuthService svc = seeded(newService(userRepo, mock(TenantProfileRepository.class), customerRepo, encoder, jwt),
                2, null);
        svc.login(loginReq("right"), null, com.innbucks.userservice.service.AuditContext.none());

        assertNull(aliceState(svc), "a correct password clears this address's strikes");
    }

    /**
     * Builds an AuthService whose JwtUtil + TokenRevocationService accept any
     * token as valid and unrevoked, and resolve the subject to alice@x.co —
     * so a changePassword call exercises the real per-validation paths
     * (password match / same-pw check) instead of being short-circuited on
     * token gates.
     */
    private AuthService changePasswordService(UserRepository userRepo,
                                              PasswordEncoder encoder) {
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.isTokenValid(anyString())).thenReturn(true);
        when(jwt.extractEmail(anyString())).thenReturn("alice@x.co");
        TokenRevocationService rev = mock(TokenRevocationService.class);
        when(rev.isRevoked(anyString())).thenReturn(false);
        return withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, rev,
                mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class),
                mock(AuditService.class)));
    }

    private ChangePasswordRequestDTO changeReq(String current, String next) {
        ChangePasswordRequestDTO r = new ChangePasswordRequestDTO();
        r.setCurrentPassword(current);
        r.setNewPassword(next);
        return r;
    }

    @Test
    void changePassword_wrongCurrentPassword_throwsTypedExceptionWithSpecificMessage() {
        // The bug this contract pins: a wrong-current-password was throwing a
        // bare RuntimeException that the GlobalExceptionHandler catch-all
        // collapsed into "We couldn't process your request" — the user had no
        // idea what to fix. Typed exception now carries the real reason
        // through to the FE.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = User.builder()
                .id(1L).email("alice@x.co").password("hashed-current")
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).build();
        when(userRepo.findByEmail("alice@x.co")).thenReturn(Optional.of(user));
        when(encoder.matches("wrong", "hashed-current")).thenReturn(false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        changePasswordService(userRepo, encoder)
                                .changePassword("tok", changeReq("wrong", "new"),
                                        com.innbucks.userservice.service.AuditContext.none()))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessage("Current password does not match");
    }

    @Test
    void changePassword_newPasswordSameAsCurrent_throwsTypedExceptionWithSpecificMessage() {
        // Same defence-in-depth requirement: the FE can read the specific
        // "must differ" message and surface it instead of a generic retry hint.
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = User.builder()
                .id(1L).email("alice@x.co").password("hashed-same")
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).build();
        when(userRepo.findByEmail("alice@x.co")).thenReturn(Optional.of(user));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        changePasswordService(userRepo, encoder)
                                .changePassword("tok", changeReq("same", "same"),
                                        com.innbucks.userservice.service.AuditContext.none()))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessage("New password must differ from current password");
        // It compares the two typed values only, so nothing is hashed or counted for it.
        verifyNoInteractions(encoder);
    }

    // -- wrong current passwords are counted, like the sign-in's ----------------

    /** alice (id 7, token version 3) with a session, the password "current", and everything change-password touches. */
    private static final class PasswordChange {
        final UserRepository users = mock(UserRepository.class);
        final PasswordEncoder encoder = mock(PasswordEncoder.class);
        final TokenRevocationService revocation = mock(TokenRevocationService.class);
        final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
        final AuditService audit = mock(AuditService.class);
        final org.springframework.context.ApplicationEventPublisher events =
                mock(org.springframework.context.ApplicationEventPublisher.class);
        final io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        final User alice = User.builder().id(7L).email("alice@x.co").password("hashed-current").tokenVersion(3L)
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).build();
        final AuthService service;

        PasswordChange() {
            when(users.findByEmail("alice@x.co")).thenReturn(Optional.of(alice));
            when(users.lockById(7L)).thenReturn(Optional.of(alice));
            when(users.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
            when(encoder.matches("current", "hashed-current")).thenReturn(true);
            when(encoder.encode("new-pw")).thenReturn("hashed-new");
            JwtUtil jwt = mock(JwtUtil.class);
            when(jwt.isTokenValid(anyString())).thenReturn(true);
            when(jwt.extractEmail(anyString())).thenReturn("alice@x.co");
            when(jwt.extractTokenVersion(anyString())).thenReturn(3L);
            service = withLockoutConfig(new AuthService(users, mock(TenantProfileRepository.class),
                    mock(CustomerProfileRepository.class), encoder, jwt, revocation,
                    mock(RefreshTokenService.class), refreshTokens, audit));
            service.setApplicationEventPublisher(events);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "securityMetrics",
                    new com.innbucks.userservice.config.SecurityMetrics(meters));
        }

        void change(String current) {
            ChangePasswordRequestDTO r = new ChangePasswordRequestDTO();
            r.setCurrentPassword(current);
            r.setNewPassword("new-pw");
            service.changePassword("the-access-token", r, AuditContext.none());
        }

        Optional<LoginLockoutStore.State> strikes() {
            return lockouts(service).find(7L, LoginLockoutStore.CHANGE_PASSWORD_STEP);
        }

        double count(String outcome) {
            return meters.get(com.innbucks.userservice.config.SecurityMetrics.PASSWORD_CHANGE_METRIC)
                    .tag("outcome", outcome).counter().count();
        }
    }

    @Test
    void changePassword_wrongCurrentPassword_isCountedAndLocked() {
        PasswordChange t = new PasswordChange();

        for (int i = 1; i < LOCKOUT_THRESHOLD; i++) {
            assertThrows(AuthService.PasswordChangeException.class, () -> t.change("wrong"));
            assertEquals(i, t.strikes().orElseThrow().failedAttempts());
            assertNull(t.strikes().orElseThrow().lockedUntil());
        }
        verifyNoInteractions(t.events);

        // The last try sign-in would allow locks the change, and says so.
        AuthService.AccountLockedException locked =
                assertThrows(AuthService.AccountLockedException.class, () -> t.change("wrong"));
        assertEquals(AuthService.PASSWORD_CHANGE_LOCKED_MESSAGE, locked.getMessage());
        assertTrue(locked.getLockedUntil().isAfter(java.time.Instant.now().plus(
                java.time.Duration.ofMinutes(LOCKOUT_MINUTES - 1))));

        // From here nothing is compared, not even the right password.
        assertThrows(AuthService.AccountLockedException.class, () -> t.change("current"));
        assertThrows(AuthService.AccountLockedException.class, () -> t.change("wrong"));
        verify(t.encoder, times(LOCKOUT_THRESHOLD)).matches(anyString(), anyString());
        verify(t.encoder, never()).encode(anyString());
        assertEquals("hashed-current", t.alice.getPassword());

        // One audit row per compared password, one alert per lock.
        verify(t.audit, times(LOCKOUT_THRESHOLD)).recordFailure(eq(AuditEventType.AUTH_PASSWORD_CHANGE_FAILURE),
                eq("7"), eq(AuditService.ACTOR_TYPE_USER), eq("7"), eq(AuditService.TARGET_TYPE_USER),
                eq("wrong_current_password"), any(), any());
        verify(t.events, times(1)).publishEvent(any(Object.class));
        verify(t.events).publishEvent(argThat((Object e) ->
                e instanceof com.innbucks.userservice.event.AccountSecurityAlertEvent alert
                        && alert.type() == com.innbucks.userservice.event.AccountSecurityAlertEvent.Type.PASSWORD_CHANGE_LOCKED
                        && alert.userId() == 7L));
        assertEquals(LOCKOUT_THRESHOLD, t.count("wrong_password"));
        assertEquals(2, t.count("locked"));
        assertEquals(0, t.count("changed"));
    }

    @Test
    void changePassword_theRightPassword_clearsTheCount() {
        PasswordChange t = new PasswordChange();
        assertThrows(AuthService.PasswordChangeException.class, () -> t.change("wrong"));
        assertThrows(AuthService.PasswordChangeException.class, () -> t.change("wrong"));

        t.change("current");

        assertEquals("hashed-new", t.alice.getPassword());
        assertTrue(t.strikes().isEmpty(), "an owner who mistyped twice starts clean next time");
        assertEquals(1, t.count("changed"));
    }

    @Test
    void changePassword_aTryThatFindsTheOthersTookTheLastOnes_isNotCompared() {
        // Two requests can both see "not locked"; each try is counted before the
        // password is compared, so the one counted past the limit compares nothing.
        PasswordChange t = new PasswordChange();
        t.service.setLoginLockoutStore(new InMemoryLoginLockoutStore() {
            @Override
            public Optional<State> find(long userId, String addressKey) {
                return Optional.of(new State(LOCKOUT_THRESHOLD - 1, null)); // what it saw a moment ago
            }

            @Override
            public Strike strike(long userId, String addressKey, java.time.Instant now, int max,
                                 java.time.Duration lockFor) {
                return new Strike(max + 1, now.plus(lockFor), false);
            }
        });

        assertThrows(AuthService.AccountLockedException.class, () -> t.change("current"));

        verifyNoInteractions(t.encoder);
        verify(t.users, never()).save(any());
    }

    @Test
    void changePassword_itsLockIsNoSignInLock() {
        // Sign-in counts per address and support shows only sign-in locks: a lock on
        // the change must reach neither, or someone holding a session could keep the
        // account's owner from signing in.
        PasswordChange t = new PasswordChange();
        lockouts(t.service).put(7L, LoginLockoutStore.CHANGE_PASSWORD_STEP, new LoginLockoutStore.State(
                LOCKOUT_THRESHOLD, java.time.Instant.now().plusSeconds(600)));

        assertEquals(LoginLockoutStore.Summary.NONE, lockouts(t.service).summary(7L, java.time.Instant.now()));
        LoginRequestDTO login = new LoginRequestDTO();
        login.setIdentifier("alice@x.co");
        login.setPassword("wrong");
        // The ordinary wrong-password answer, not the 423.
        assertThrows(AuthService.InvalidCredentialsException.class,
                () -> t.service.login(login, null, AuditContext.none()));
    }

    @Test
    void changePassword_hashesWithNoTransactionOpen_andWritesInOne() {
        // The two hashes are tens of milliseconds each: a transaction open around
        // them held one of the pool's connections for all of it.
        PasswordChange t = new PasswordChange();
        t.service.setTransactionManager(new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object tx, org.springframework.transaction.TransactionDefinition d) { }
            @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus s) { }
            @Override protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus s) { }
        });
        List<Boolean> whileHashing = new ArrayList<>();
        when(t.encoder.matches("current", "hashed-current")).thenAnswer(inv -> {
            whileHashing.add(inTransaction());
            return true;
        });
        when(t.encoder.encode("new-pw")).thenAnswer(inv -> {
            whileHashing.add(inTransaction());
            return "hashed-new";
        });
        when(t.users.lockById(7L)).thenAnswer(inv -> {
            assertTrue(inTransaction(), "the account is locked inside the write transaction");
            return Optional.of(t.alice);
        });

        t.change("current");

        assertEquals(List.of(false, false), whileHashing);
        assertEquals("hashed-new", t.alice.getPassword());
    }

    private static boolean inTransaction() {
        return org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive();
    }

    @Test
    void changePassword_whatChangedWhileItHashed_wins() {
        // Read before the hashes, checked again under the row lock.
        java.util.Map<User, Class<? extends RuntimeException>> meanwhile = new java.util.LinkedHashMap<>();
        meanwhile.put(User.builder().id(7L).email("alice@x.co").password("hashed-current").tokenVersion(3L)
                .active(false).build(), com.innbucks.userservice.exception.AccountInactiveException.class);
        meanwhile.put(User.builder().id(7L).email("alice@x.co").password("hashed-current").tokenVersion(4L)
                .active(true).build(), com.innbucks.userservice.exception.SessionSupersededException.class);
        meanwhile.put(User.builder().id(7L).email("alice@x.co").password("hashed-by-an-administrator").tokenVersion(3L)
                .active(true).build(), AuthService.PasswordChangeException.class);

        meanwhile.forEach((now, refusal) -> {
            PasswordChange t = new PasswordChange();
            String kept = now.getPassword();
            when(t.users.lockById(7L)).thenReturn(Optional.of(now));

            assertThrows(refusal, () -> t.change("current"));

            assertEquals(kept, now.getPassword());
            verify(t.users, never()).save(any());
            verify(t.revocation, never()).revoke(anyString());
            verifyNoInteractions(t.refreshTokens);
        });
    }

    @Test
    void changePassword_isHeldToTheLiveSessionGate_beforeAnythingElse() {
        // JwtFilter skips /auth, so change-password checks (token_version,
        // active) itself: a deactivated account's unexpired token, or one a
        // newer login ended, must not change the password — and is refused
        // before the current password is checked, so it is no password oracle.
        for (RuntimeException refusal : List.of(
                new com.innbucks.userservice.exception.AccountInactiveException(),
                new com.innbucks.userservice.exception.SessionSupersededException())) {
            UserRepository userRepo = mock(UserRepository.class);
            PasswordEncoder encoder = mock(PasswordEncoder.class);
            JwtUtil jwt = mock(JwtUtil.class);
            when(jwt.isTokenValid(anyString())).thenReturn(true);
            when(jwt.extractEmail(anyString())).thenReturn("alice@x.co");
            when(jwt.extractTokenVersion("the-access-token")).thenReturn(3L);
            TokenRevocationService rev = mock(TokenRevocationService.class);
            doThrow(refusal).when(rev).requireCurrentSession("alice@x.co", 3L);
            RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);
            AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                    mock(CustomerProfileRepository.class), encoder, jwt, rev,
                    mock(RefreshTokenService.class), refreshRepo, mock(AuditService.class)));

            RuntimeException thrown = assertThrows(RuntimeException.class, () -> svc.changePassword(
                    "the-access-token", changeReq("current", "new-pw"), AuditContext.none()));

            assertSame(refusal, thrown);
            verifyNoInteractions(userRepo, encoder, refreshRepo);
            verify(rev, never()).revoke(anyString());
        }
    }

    @Test
    void changePassword_success_revokesCurrentTokenAndAllRefreshTokens_andBumpsVersion() {
        // The contract pinned here: on a successful password change the user is
        // FORCED to re-authenticate. Three things must happen, in addition to
        // the hash rotation:
        //   1) tokenVersion is bumped (fleet-wide kill via every JwtFilter),
        //   2) the access token on THIS call is denylisted (next request 401s
        //      at the first filter check, not just on version mismatch),
        //   3) every refresh-token family for the user is revoked (a leaked
        //      refresh can't silently mint a new access token under the new pw).
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = User.builder()
                .id(7L).email("alice@x.co").password("hashed-current")
                .tokenVersion(3L)
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).build();
        when(userRepo.findByEmail("alice@x.co")).thenReturn(Optional.of(user));
        when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepo.lockById(7L)).thenReturn(Optional.of(user));
        when(encoder.matches("current", "hashed-current")).thenReturn(true);
        when(encoder.encode("new-pw")).thenReturn("hashed-new");

        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.isTokenValid(anyString())).thenReturn(true);
        when(jwt.extractEmail(anyString())).thenReturn("alice@x.co");
        when(jwt.extractTokenVersion(anyString())).thenReturn(3L);
        TokenRevocationService rev = mock(TokenRevocationService.class);
        when(rev.isRevoked(anyString())).thenReturn(false);
        RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, rev,
                mock(RefreshTokenService.class), refreshRepo, mock(AuditService.class)));

        svc.changePassword("the-access-token", changeReq("current", "new-pw"),
                com.innbucks.userservice.service.AuditContext.none());

        // (0) Held to the live-session gate JwtFilter would have applied.
        verify(rev).requireCurrentSession(eq("alice@x.co"), anyLong());
        // (1) Hash + token-version rotation persisted
        assertEquals("hashed-new", user.getPassword());
        assertEquals(4L, user.getTokenVersion());
        // (2) The exact JWT used for this call is denylisted
        verify(rev).revoke("the-access-token");
        // (3) Every refresh-token family for the user is revoked
        verify(refreshRepo).revokeAllForUser(eq(7L), any());
    }

    // ------------------------------------------------------------------------
    // "Remember this device" — trusted-device 2FA bypass
    // ------------------------------------------------------------------------

    /** A system user (non-CUSTOMER → MFA required on WEB) that is enrolled with a secret. */
    private static User mfaSystemUser() {
        return User.builder()
                .id(55L)
                .email("ops@innbucks.co.zw")
                .password("hashed")
                .roles(User.roleNames(User.Role.MERCHANT_ADMIN))
                .defaultServices(new LinkedHashSet<>(List.of("loyalty")))
                .active(true)
                .mfaEnabled(true)
                .mfaSecret("JBSWY3DPEHPK3PXP")
                .build();
    }

    /**
     * Wire the MFA collaborators so {@code login} actually reaches the MFA gate,
     * plus an explicit {@link DeviceTrustService} so the trusted-device skip can
     * be exercised. Mirrors how the production context field-injects these.
     */
    /** A real {@link com.innbucks.userservice.security.MfaPolicy}: it needs no collaborators. */
    private static com.innbucks.userservice.security.MfaPolicy realMfaPolicy() {
        return new com.innbucks.userservice.security.MfaPolicy();
    }

    private static void wireMfa(AuthService svc, com.innbucks.userservice.security.MfaPolicy policy,
                                com.innbucks.userservice.security.MfaTokenService tokenService,
                                MfaService mfaService, DeviceTrustService deviceTrustService) {
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "mfaPolicy", policy);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "mfaTokenService", tokenService);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "mfaService", mfaService);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "deviceTrustService", deviceTrustService);
    }

    @Test
    void login_trustedDevice_skipsMfaChallenge_andIssuesFullToken() {
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findByEmail("ops@innbucks.co.zw")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaPolicy policy =
                realMfaPolicy(); // real: system user on WEB → challenge
        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        DeviceTrustService trust = mock(DeviceTrustService.class);
        when(trust.isTrusted(55L, "trusted-dev", "good-trust-token")).thenReturn(true);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, policy, tokenService, mock(MfaService.class), trust);

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("ops@innbucks.co.zw");
        req.setPassword("pw");

        AuthResponseDTO resp = svc.login(req, "trusted-dev", "good-trust-token",
                com.innbucks.userservice.security.AuthChannel.WEB, AuditContext.none());

        // Full token issued, NOT an MFA challenge.
        assertEquals("tok", resp.getToken());
        assertFalse(resp.isMfaRequired());
        assertNull(resp.getMfaToken());
        // No step-1 mfaToken was minted — the challenge was skipped entirely.
        verify(tokenService, never()).issue(anyLong(), any());
        verify(refreshTokenService).issueNewFamily(eq(user), eq("trusted-dev"));
    }

    @Test
    void login_wrongTrustToken_stillReturnsMfaChallenge() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);

        User user = mfaSystemUser();
        when(userRepo.findByEmail("ops@innbucks.co.zw")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);

        com.innbucks.userservice.security.MfaPolicy policy =
                realMfaPolicy();
        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.issue(eq(55L),
                eq(com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA)))
                .thenReturn("mfa-step1");
        DeviceTrustService trust = mock(DeviceTrustService.class);
        // Wrong / expired / unknown token → isTrusted returns false (not an error).
        when(trust.isTrusted(anyLong(), any(), any())).thenReturn(false);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, mock(TokenRevocationService.class),
                mock(RefreshTokenService.class), mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, policy, tokenService, mock(MfaService.class), trust);

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("ops@innbucks.co.zw");
        req.setPassword("pw");

        AuthResponseDTO resp = svc.login(req, "some-dev", "wrong-token",
                com.innbucks.userservice.security.AuthChannel.WEB, AuditContext.none());

        // Falls through to the normal MFA challenge.
        assertTrue(resp.isMfaRequired());
        assertEquals("mfa-step1", resp.getMfaToken());
        assertNull(resp.getToken());
    }

    @Test
    void login_noTrustTokenPresented_returnsMfaChallenge_withoutConsultingTrustService() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);

        User user = mfaSystemUser();
        when(userRepo.findByEmail("ops@innbucks.co.zw")).thenReturn(Optional.of(user));
        when(encoder.matches("pw", "hashed")).thenReturn(true);

        com.innbucks.userservice.security.MfaPolicy policy =
                realMfaPolicy();
        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.issue(eq(55L), any())).thenReturn("mfa-step1");
        DeviceTrustService trust = mock(DeviceTrustService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, mock(TokenRevocationService.class),
                mock(RefreshTokenService.class), mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, policy, tokenService, mock(MfaService.class), trust);

        LoginRequestDTO req = new LoginRequestDTO();
        req.setIdentifier("ops@innbucks.co.zw");
        req.setPassword("pw");

        // deviceId present but NO trust token → challenge, and isTrusted never called.
        AuthResponseDTO resp = svc.login(req, "some-dev", null,
                com.innbucks.userservice.security.AuthChannel.WEB, AuditContext.none());

        assertTrue(resp.isMfaRequired());
        verify(trust, never()).isTrusted(anyLong(), any(), any());
    }

    @Test
    void completeLoginWithMfa_rememberDeviceTrue_mintsTrust_andReturnsRawToken() {
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);
        DeviceTrustService trust = mock(DeviceTrustService.class);
        java.time.LocalDateTime until = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(30);
        when(trust.trustDevice(user, "my-dev"))
                .thenReturn(new DeviceTrustService.TrustGrant("RAW-TRUST-TOKEN", until));

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, trust);

        AuthResponseDTO resp = svc.completeLoginWithMfa("step1", "472938", "my-dev", true, AuditContext.none());

        assertEquals("tok", resp.getToken());
        // The RAW token is surfaced once, with its expiry.
        assertEquals("RAW-TRUST-TOKEN", resp.getDeviceTrustToken());
        assertEquals(until, resp.getDeviceTrustExpiresAt());
        verify(trust).trustDevice(user, "my-dev");
    }

    @Test
    void completeLoginWithMfa_capsWrongCodes_thenLocksWith423_andRejectsEvenCorrectCodeWhileLocked() {
        // A04/A07: the MFA step must brute-force-cap. First (threshold-1) wrong
        // codes throw the 400-mapped MfaException; the threshold-th throws the
        // 423-mapped AccountLockedException and stamps mfa_locked_until. While
        // locked, even a CORRECT code is rejected with 423 (the lockout
        // short-circuits before the code check), so a fresh mfaToken can't
        // reopen the window.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "000000")).thenReturn(false); // always wrong
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);  // correct, but never reached once locked

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService,
                mock(DeviceTrustService.class));

        // Wrong codes below threshold: 400-mapped MfaException, NOT a lockout.
        for (int i = 1; i < LOCKOUT_THRESHOLD; i++) {
            RuntimeException ex = assertThrows(RuntimeException.class,
                    () -> svc.completeLoginWithMfa("step1", "000000", null, false, AuditContext.none()));
            assertFalse(ex instanceof AuthService.AccountLockedException,
                    "attempt below threshold must not be a 423 lockout");
            assertTrue(ex instanceof MfaService.MfaException, "expected MfaException, got " + ex.getClass());
        }
        assertNull(lockouts(svc).find(55L, LoginLockoutStore.MFA_STEP).orElseThrow().lockedUntil(),
                "must not be locked before the threshold");

        // Threshold-th wrong code: 423-mapped AccountLockedException + lock stamped.
        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.completeLoginWithMfa("step1", "000000", null, false, AuditContext.none()));
        java.time.Instant mfaLock = lockouts(svc).find(55L, LoginLockoutStore.MFA_STEP).orElseThrow().lockedUntil();
        assertNotNull(mfaLock, "the 2FA step's lock must be stamped at the threshold");
        assertTrue(mfaLock.isAfter(java.time.Instant.now()));

        // Even the CORRECT code is now rejected with 423 until the window elapses.
        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.completeLoginWithMfa("step1", "472938", null, false, AuditContext.none()));
    }

    @Test
    void completeLoginWithMfa_correctCode_clearsAccumulatedMfaStrikes() {
        // A wrong code then a correct one: the correct code resets the MFA
        // strike counter so a later genuine typo run starts fresh.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService,
                mock(DeviceTrustService.class));
        lockouts(svc).put(55L, LoginLockoutStore.MFA_STEP, new LoginLockoutStore.State(3, null)); // 3 prior wrong codes

        AuthResponseDTO resp = svc.completeLoginWithMfa("step1", "472938", null, false, AuditContext.none());
        assertEquals("tok", resp.getToken());
        assertTrue(lockouts(svc).find(55L, LoginLockoutStore.MFA_STEP).isEmpty(),
                "a correct code must clear the MFA strike counter");
    }

    @Test
    void completeLoginWithMfa_success_spendsTheMfaToken_byBumpingBeforeMinting() {
        // A successful verify bumps token_version (compare-and-set against the
        // version the mfaToken is bound to) BEFORE the session is minted: the
        // new session carries the bumped version, and the presented mfaToken —
        // bound to the old one — can never mint again.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        TokenVersionPublisher publisher = mock(TokenVersionPublisher.class);

        User user = mfaSystemUser();
        user.setTokenVersion(5L);
        user.setUserUuid(UUID.randomUUID());
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(userRepo.incrementTokenVersionIfCurrent(55L, 5L)).thenReturn(6L);
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 5L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, publisher));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));

        AuthResponseDTO resp = svc.completeLoginWithMfa("step1", "472938", null, false, AuditContext.none());

        assertEquals("tok", resp.getToken());
        ArgumentCaptor<Long> minted = ArgumentCaptor.forClass(Long.class);
        verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), minted.capture(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        assertEquals(6L, minted.getValue(), "the session is minted at the SPENT (bumped) version");
        verify(publisher).publishAfterCommit(user.getUserUuid(), 6L);
    }

    @Test
    void completeLoginWithMfa_spentOrSupersededToken_isRefused_andMintsNothing() {
        // A replay of an already-spent mfaToken, or one racing a concurrent
        // verify/deactivation: the compare-and-set matches no row, so the
        // existing invalid-mfaToken answer comes back and no session is minted.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        user.setTokenVersion(5L);
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(userRepo.incrementTokenVersionIfCurrent(55L, 5L)).thenReturn(null);

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 5L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, mock(TokenVersionPublisher.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));

        com.innbucks.userservice.security.MfaTokenService.InvalidMfaTokenException ex = assertThrows(
                com.innbucks.userservice.security.MfaTokenService.InvalidMfaTokenException.class,
                () -> svc.completeLoginWithMfa("step1", "472938", null, false, AuditContext.none()));
        assertEquals("mfaToken is invalid or expired", ex.getMessage());
        // Its own subtype: thrown AFTER the code check (which may have burned a
        // backup code), so the step's transaction rolls back on it — pinned by
        // MfaStepRollbackRulesTest.
        assertInstanceOf(com.innbucks.userservice.security.MfaTokenService.MfaTokenSpentException.class, ex);
        verifyNoInteractions(refreshTokenService, jwt);
    }

    @Test
    void completeEnrollmentAndSignIn_spendsTheENROLLMENTTokensOwnVersion_beforeEnrolling_thenMintsAtIt() {
        // The token the client presented is the one spent: compare-and-set on
        // ITS tv, before any side effect. It used to be verified, the enrolment
        // committed, and a FRESH login token minted at whatever version the row
        // then held — so the presented token was never spent and a double
        // submit could end in two sessions.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        TokenVersionPublisher publisher = mock(TokenVersionPublisher.class);

        User user = mfaSystemUser();
        user.setMfaEnabled(false);
        user.setTokenVersion(5L);
        user.setUserUuid(UUID.randomUUID());
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(userRepo.incrementTokenVersionIfCurrent(55L, 5L)).thenReturn(6L);
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("enrol-token",
                com.innbucks.userservice.security.MfaTokenService.Purpose.ENROLLMENT))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 5L));
        MfaService mfaService = mock(MfaService.class);
        List<String> codes = List.of("X4Q7-K9F2-A3B1-M8H6", "B2C3-D4E5-F6G7-H8J9");
        when(mfaService.completeEnrollment(55L, "472938")).thenReturn(codes);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, publisher));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));

        AuthService.EnrollmentSignIn signedIn =
                svc.completeEnrollmentAndSignIn("enrol-token", "472938", "dev-1", AuditContext.none());

        assertEquals("tok", signedIn.session().getToken());
        assertEquals(codes, signedIn.backupCodes());
        org.mockito.InOrder order = inOrder(userRepo, mfaService, jwt);
        order.verify(userRepo).incrementTokenVersionIfCurrent(55L, 5L);
        order.verify(mfaService).completeEnrollment(55L, "472938");
        ArgumentCaptor<Long> minted = ArgumentCaptor.forClass(Long.class);
        order.verify(jwt).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), minted.capture(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean());
        assertEquals(6L, minted.getValue(), "minted at the version the ENROLLMENT token's spend produced");
        verify(publisher).publishAfterCommit(user.getUserUuid(), 6L);
        // No second, synthetic login token — the presented one is what gets spent.
        verify(tokenService, never()).issue(anyLong(), any());
        verify(mfaService, never()).verifyForLogin(any(), any());
    }

    @Test
    void completeEnrollmentAndSignIn_lostCompareAndSet_enrolsNothing_andMintsNothing() {
        // A second submit of the same enrolment token (or a bump since the
        // password step): refused BEFORE the enrolment runs, so no backup codes
        // are minted or replaced and no session is issued.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        user.setMfaEnabled(false);
        user.setTokenVersion(5L);
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(userRepo.incrementTokenVersionIfCurrent(55L, 5L)).thenReturn(null);

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("enrol-token",
                com.innbucks.userservice.security.MfaTokenService.Purpose.ENROLLMENT))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 5L));
        MfaService mfaService = mock(MfaService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService,
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "tokenVersionBumper",
                new TokenVersionBumper(userRepo, mock(TokenVersionPublisher.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));

        com.innbucks.userservice.security.MfaTokenService.MfaTokenSpentException ex = assertThrows(
                com.innbucks.userservice.security.MfaTokenService.MfaTokenSpentException.class,
                () -> svc.completeEnrollmentAndSignIn("enrol-token", "472938", null, AuditContext.none()));
        assertEquals("mfaToken is invalid or expired", ex.getMessage());
        verify(mfaService, never()).completeEnrollment(anyLong(), any());
        verifyNoInteractions(refreshTokenService, jwt);
    }

    @Test
    void completeEnrollmentAndSignIn_whileMfaLocked_is423_andEnrolsNothing() {
        // Enrolment always ended in the login step's lockout short-circuit;
        // folding it into one transaction keeps that, and now refuses before
        // the enrolment rather than after it had already committed.
        UserRepository userRepo = mock(UserRepository.class);
        User user = mfaSystemUser();
        user.setMfaEnabled(false);
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("enrol-token",
                com.innbucks.userservice.security.MfaTokenService.Purpose.ENROLLMENT))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), mock(JwtUtil.class),
                mock(TokenRevocationService.class), mock(RefreshTokenService.class),
                mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));
        lockouts(svc).put(55L, LoginLockoutStore.MFA_STEP,
                new LoginLockoutStore.State(7, java.time.Instant.now().plusSeconds(600)));

        assertThrows(AuthService.AccountLockedException.class,
                () -> svc.completeEnrollmentAndSignIn("enrol-token", "472938", null, AuditContext.none()));
        verify(mfaService, never()).completeEnrollment(anyLong(), any());
        verify(userRepo, never()).incrementTokenVersionIfCurrent(anyLong(), anyLong());
    }

    @Test
    void issueToken_forADeactivatedAccount_isRefusedAtTheMintChokepoint() {
        // buildResponse is where every login, MFA verify, enrolment, exchange,
        // refresh and organization switch ends: a deactivated account is never
        // minted a session, whichever path got it there.
        JwtUtil jwt = mock(JwtUtil.class);
        User user = mfaSystemUser();
        user.setActive(false);
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                mock(RefreshTokenService.class), mock(RefreshTokenRepository.class), mock(AuditService.class)));

        assertThrows(com.innbucks.userservice.exception.AccountInactiveException.class,
                () -> svc.issueToken(user, "dev-1"));
        assertThrows(com.innbucks.userservice.exception.AccountInactiveException.class,
                () -> svc.issuePhoneProofToken(user, "dev-1"));
        verifyNoInteractions(jwt);
    }

    @Test
    void completeLoginWithMfa_rememberDeviceFalse_doesNotMintTrust() {
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);
        DeviceTrustService trust = mock(DeviceTrustService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, trust);

        AuthResponseDTO resp = svc.completeLoginWithMfa("step1", "472938", "my-dev", false, AuditContext.none());

        assertEquals("tok", resp.getToken());
        assertNull(resp.getDeviceTrustToken());
        assertNull(resp.getDeviceTrustExpiresAt());
        verify(trust, never()).trustDevice(any(), any());
    }

    @Test
    void completeLoginWithMfa_rememberDeviceTrue_butNoDeviceId_doesNotMintTrust() {
        UserRepository userRepo = mock(UserRepository.class);
        CustomerProfileRepository customerRepo = mock(CustomerProfileRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);

        User user = mfaSystemUser();
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);
        DeviceTrustService trust = mock(DeviceTrustService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                customerRepo, encoder, jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, trust);

        // rememberDevice=true but deviceId blank → can't scope trust, so none minted.
        AuthResponseDTO resp = svc.completeLoginWithMfa("step1", "472938", "  ", true, AuditContext.none());

        assertNull(resp.getDeviceTrustToken());
        verify(trust, never()).trustDevice(any(), any());
    }

    @Test
    void changePassword_success_clearsDeviceTrust() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        User user = User.builder()
                .id(7L).email("alice@x.co").password("hashed-current")
                .tokenVersion(3L)
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).build();
        when(userRepo.findByEmail("alice@x.co")).thenReturn(Optional.of(user));
        when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepo.lockById(7L)).thenReturn(Optional.of(user));
        when(encoder.matches("current", "hashed-current")).thenReturn(true);
        when(encoder.encode("new-pw")).thenReturn("hashed-new");

        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.isTokenValid(anyString())).thenReturn(true);
        when(jwt.extractEmail(anyString())).thenReturn("alice@x.co");
        when(jwt.extractTokenVersion(anyString())).thenReturn(3L);
        TokenRevocationService rev = mock(TokenRevocationService.class);
        when(rev.isRevoked(anyString())).thenReturn(false);
        DeviceTrustService trust = mock(DeviceTrustService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), encoder, jwt, rev,
                mock(RefreshTokenService.class), mock(RefreshTokenRepository.class), mock(AuditService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "deviceTrustService", trust);

        svc.changePassword("the-access-token", changeReq("current", "new-pw"), AuditContext.none());

        // Password change must wipe any standing trusted-device 2FA bypass.
        verify(trust).clearTrustForUser(7L);
    }

    // ---- the refresh MFA guard ------------------------------------------------

    /**
     * The real {@link com.innbucks.userservice.security.MfaPolicy}. Using it
     * rather than a mock is deliberate: these tests exist to prove the refresh
     * gate consults it correctly, so stubbing it would test nothing.
     */
    private static com.innbucks.userservice.security.MfaPolicy realPolicy() {
        return new com.innbucks.userservice.security.MfaPolicy();
    }

    private static AuthService refreshOnlyService(RefreshTokenService refreshTokenService, JwtUtil jwt) {
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realPolicy(),
                mock(com.innbucks.userservice.security.MfaTokenService.class),
                mock(MfaService.class), mock(DeviceTrustService.class));
        return svc;
    }

    /**
     * The hole a role change opens, and the guard that closes it. A CUSTOMER
     * holds a session that never passed a second factor (legitimately). An admin
     * then widens their roles: {@code UserAdminService.setRoles} bumps
     * tokenVersion so the ACCESS token dies, but it does not revoke the refresh
     * row — and {@code refresh} re-reads the live user, so without this guard it
     * would mint a fresh token carrying the new privileged role, indefinitely,
     * having never satisfied MFA.
     */
    @Test
    void refresh_refusedWhenWidenedRolesMandateMfaButNoneIsEnrolled() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        User escalated = User.builder()
                .id(77L)
                .email("tariro@example.co.zw")
                .roles(User.roleNames(User.Role.CUSTOMER, User.Role.EVENT_ORGANIZER))
                .active(true)
                .mfaEnabled(false)
                .build();
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(escalated, "rt2", false));

        AuthService svc = refreshOnlyService(refreshTokenService, mock(JwtUtil.class));

        assertThrows(AuthService.MfaEnrollmentRequiredException.class,
                () -> svc.refresh("rt", null, AuditContext.none()));
    }

    /**
     * A deactivated account's refresh is audited as what it is. RefreshTokenService
     * checks `active` BEFORE replay detection and has already revoked every
     * family; the audit must say AUTH_REFRESH_ACCOUNT_INACTIVE — never
     * AUTH_REFRESH_REUSE_DETECTED, which reads as token theft and pages someone.
     */
    @Test
    void refresh_forADeactivatedAccount_isAuditedAsInactive_neverAsReuse() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        when(refreshTokenService.rotate("rt", "dev-1"))
                .thenThrow(new com.innbucks.userservice.exception.AccountInactiveException());
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.extractEmail("rt")).thenReturn("tariro.moyo@innbucks.co.zw");
        AuditService audit = mock(AuditService.class);
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), audit));

        assertThrows(com.innbucks.userservice.exception.AccountInactiveException.class,
                () -> svc.refresh("rt", "dev-1", AuditContext.none()));

        verify(audit).recordFailure(eq(AuditEventType.AUTH_REFRESH_ACCOUNT_INACTIVE),
                eq("tariro.moyo@innbucks.co.zw"), eq(AuditService.ACTOR_TYPE_USER),
                eq("tariro.moyo@innbucks.co.zw"), eq(AuditService.TARGET_TYPE_USER),
                eq("account_inactive"), eq(java.util.Map.of("organizationSwitch", false)),
                eq(AuditContext.none()));
        verify(audit, never()).recordFailure(eq(AuditEventType.AUTH_REFRESH_REUSE_DETECTED),
                any(), any(), any(), any(), any(), any(), any());
    }

    /** Same for the organization switch, which is a rotation too. */
    @Test
    void switchOrganization_forADeactivatedAccount_isAuditedAsInactive_neverAsReuse() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        UUID org = UUID.randomUUID();
        when(refreshTokenService.rotateInto("rt", "dev-1", org))
                .thenThrow(new com.innbucks.userservice.exception.AccountInactiveException());
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.extractEmail("rt")).thenReturn("tariro.moyo@innbucks.co.zw");
        AuditService audit = mock(AuditService.class);
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), audit));

        assertThrows(com.innbucks.userservice.exception.AccountInactiveException.class,
                () -> svc.switchOrganization("rt", "dev-1", org, AuditContext.none()));

        verify(audit).recordFailure(eq(AuditEventType.AUTH_REFRESH_ACCOUNT_INACTIVE),
                eq("tariro.moyo@innbucks.co.zw"), eq(AuditService.ACTOR_TYPE_USER),
                eq("tariro.moyo@innbucks.co.zw"), eq(AuditService.TARGET_TYPE_USER),
                eq("account_inactive"), eq(java.util.Map.of("organizationSwitch", true)),
                eq(AuditContext.none()));
        verify(audit, never()).recordFailure(eq(AuditEventType.AUTH_REFRESH_REUSE_DETECTED),
                any(), any(), any(), any(), any(), any(), any());
    }

    /** The guard does not fire for a mandatory role that HAS enrolled — the ordinary staff refresh. */
    @Test
    void refresh_stillWorksForAnEnrolledMandatoryRole() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(mfaSystemUser(), "rt2", false));
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        AuthResponseDTO resp = refreshOnlyService(refreshTokenService, jwt)
                .refresh("rt", null, AuditContext.none());

        assertEquals("tok", resp.getToken());
    }

    /**
     * A phone-proof family is exempt from the refresh MFA guard, because what it
     * mints is narrowed to CUSTOMER with no scope claims — the same authority the
     * exchange login grants without a second factor. Since V39 an organization
     * member is a system user, so without the exemption a shopper added to a
     * business as STAFF would lose their super-app session at the next refresh,
     * with no enrolment flow in the app to recover it.
     */
    @Test
    void refresh_phoneProofFamilyOfAnUnenrolledOrganizationMemberStillMintsACustomerSession() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User cashier = organizationStaffCustomer();
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(cashier, "rt2", true));
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        AuthResponseDTO resp = refreshServiceWithOrganizationMembers(refreshTokenService, jwt, cashier.getId())
                .refresh("rt", null, AuditContext.none());

        assertEquals("tok", resp.getToken());
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<String>> roles =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(jwt).generateToken(any(), roles.capture(), any(), any(), anyInt(), anyBoolean(), any(), any(),
                any(), any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), isNull(), any(), anyBoolean());
        assertEquals(java.util.List.of(User.Role.CUSTOMER.name()), java.util.List.copyOf(roles.getValue()));
    }

    /** The exemption is the family's, not the account's: a password session is still refused. */
    @Test
    void refresh_passwordFamilyOfTheSameUnenrolledOrganizationMemberIsStillRefused() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        User cashier = organizationStaffCustomer();
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(cashier, "rt2", false));

        AuthService svc = refreshServiceWithOrganizationMembers(
                refreshTokenService, mock(JwtUtil.class), cashier.getId());

        assertThrows(AuthService.MfaEnrollmentRequiredException.class,
                () -> svc.refresh("rt", null, AuditContext.none()));
    }

    /**
     * A sales agent (V56: CUSTOMER + SALES_AGENT) who has not enrolled 2FA yet
     * keeps their InnBucks app session: a phone-proof family is exempt from the
     * refresh MFA guard and mints CUSTOMER only, so SALES_AGENT never rides it.
     */
    @Test
    void refresh_phoneProofFamilyOfAnUnenrolledSalesAgentStillMintsACustomerSession() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        User agent = unenrolledSalesAgent();
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(agent, "rt2", true));
        when(jwt.generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean())).thenReturn("tok");

        AuthResponseDTO resp = salesAgentRefreshService(refreshTokenService, jwt, agent.getId())
                .refresh("rt", null, AuditContext.none());

        assertEquals("tok", resp.getToken());
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<String>> roles =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(jwt).generateToken(any(), roles.capture(), any(), any(), anyInt(), anyBoolean(), any(), any(),
                any(), any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), isNull(), any(), anyBoolean());
        assertEquals(java.util.List.of(User.Role.CUSTOMER.name()), java.util.List.copyOf(roles.getValue()));
    }

    /** The agent's PORTAL family is refused until they enrol: SALES_AGENT makes them a system user. */
    @Test
    void refresh_passwordFamilyOfAnUnenrolledSalesAgentIsRefused() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        User agent = unenrolledSalesAgent();
        when(refreshTokenService.rotate("rt", null))
                .thenReturn(new RefreshTokenService.Rotation(agent, "rt2", false));

        AuthService svc = salesAgentRefreshService(refreshTokenService, mock(JwtUtil.class), agent.getId());

        assertThrows(AuthService.MfaEnrollmentRequiredException.class,
                () -> svc.refresh("rt", null, AuditContext.none()));
    }

    private static User unenrolledSalesAgent() {
        return User.builder()
                .id(89L)
                .email("tendai.moyo@gmail.com")
                .phoneNumber("+263771000089")
                .roles(User.roleNames(User.Role.CUSTOMER, User.Role.SALES_AGENT))
                .active(true)
                .mfaEnabled(false)
                .build();
    }

    private static AuthService salesAgentRefreshService(RefreshTokenService refreshTokenService, JwtUtil jwt,
                                                        long userId) {
        CustomerProfileRepository profiles = mock(CustomerProfileRepository.class);
        when(profiles.findByUserId(userId)).thenReturn(java.util.Optional.of(
                com.innbucks.userservice.entity.CustomerProfile.builder().registrationTier(1).build()));
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), profiles,
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        wireMfa(svc, realPolicy(),
                mock(com.innbucks.userservice.security.MfaTokenService.class),
                mock(MfaService.class), mock(DeviceTrustService.class));
        return svc;
    }

    private static User organizationStaffCustomer() {
        return User.builder()
                .id(88L)
                .email("cashier@example.com")
                .phoneNumber("+263771000088")
                .roles(User.roleNames(User.Role.CUSTOMER))
                .active(true)
                .mfaEnabled(false)
                .build();
    }

    private static AuthService refreshServiceWithOrganizationMembers(RefreshTokenService refreshTokenService,
                                                                     JwtUtil jwt, long memberUserId) {
        CustomerProfileRepository profiles = mock(CustomerProfileRepository.class);
        when(profiles.findByUserId(memberUserId)).thenReturn(java.util.Optional.of(
                com.innbucks.userservice.entity.CustomerProfile.builder().registrationTier(1).build()));
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), profiles,
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, mock(RefreshTokenRepository.class), mock(AuditService.class)));
        com.innbucks.userservice.security.MfaPolicy policy = realPolicy();
        com.innbucks.userservice.repository.OrganizationMemberRepository members =
                mock(com.innbucks.userservice.repository.OrganizationMemberRepository.class);
        when(members.existsByUserId(memberUserId)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(policy, "organizationMembers", members);
        wireMfa(svc, policy,
                mock(com.innbucks.userservice.security.MfaTokenService.class),
                mock(MfaService.class), mock(DeviceTrustService.class));
        return svc;
    }

    // ------------------------------------------------------------------
    // V44 staff accounts: an INVITED account never gets a session
    // ------------------------------------------------------------------

    private static com.innbucks.userservice.entity.StaffProfile invitedProfile(long userId) {
        return com.innbucks.userservice.entity.StaffProfile.builder().userId(userId)
                .createdAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)).build();
    }

    /**
     * The 2FA step (and enrolment-complete, which ends in the same
     * {@code issueToken}) for a profiled account whose invite is unredeemed:
     * the mint refuses with StaffInvitePendingException, and nothing is stamped
     * as a sign-in.
     */
    @Test
    void completeLoginWithMfa_forAnInvitedStaffAccount_theMintRefuses() {
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        User user = mfaSystemUser();
        user.setRoles(User.roleNames(User.Role.CALL_CENTER_AGENT));
        when(userRepo.findById(55L)).thenReturn(Optional.of(user));
        when(refreshTokenService.issueNewFamily(any(), any())).thenReturn("refresh");

        com.innbucks.userservice.security.MfaTokenService tokenService =
                mock(com.innbucks.userservice.security.MfaTokenService.class);
        when(tokenService.verifySubject("step1",
                com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA))
                .thenReturn(new com.innbucks.userservice.security.MfaTokenService.Subject(55L, 0L));
        MfaService mfaService = mock(MfaService.class);
        when(mfaService.verifyForLogin(user, "472938")).thenReturn(true);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt,
                mock(TokenRevocationService.class), refreshTokenService, mock(RefreshTokenRepository.class),
                mock(AuditService.class)));
        wireMfa(svc, realMfaPolicy(), tokenService, mfaService, mock(DeviceTrustService.class));
        StaffEligibility eligibility = mock(StaffEligibility.class);
        when(eligibility.profileOf(user)).thenReturn(Optional.of(invitedProfile(55L)));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "staffEligibility", eligibility);

        assertThrows(com.innbucks.userservice.exception.StaffInvitePendingException.class,
                () -> svc.completeLoginWithMfa("step1", "472938", "my-dev", false, AuditContext.none()));
        assertThrows(com.innbucks.userservice.exception.StaffInvitePendingException.class,
                () -> svc.issueToken(user, "my-dev"));
        verify(jwt, never()).generateToken(any(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(),
                any(), any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any());
        verify(userRepo, never()).stampLastSignIn(anyLong(), any());
    }

    /**
     * A refresh for an INVITED account (where the rotation's own guard is not
     * wired): 401 staff_invite_pending, audited as such — and NO database write
     * from AuthService, which runs outside a transaction here (a @Modifying
     * revoke there failed and surfaced as a generic 400).
     */
    @Test
    void refresh_forAnInvitedStaffAccount_is401_auditsIt_andWritesNothing() {
        RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
        RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);
        AuditService audit = mock(AuditService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.extractEmail("rt")).thenReturn("tariro.moyo@innbucks.co.zw");
        User invited = User.builder().id(81L).email("tariro.moyo@innbucks.co.zw")
                .roles(User.roleNames(User.Role.CALL_CENTER_AGENT)).active(true).mfaEnabled(false).build();
        when(refreshTokenService.rotate("rt", "dev-1"))
                .thenReturn(new RefreshTokenService.Rotation(invited, "rt2", false));
        AuthService svc = withLockoutConfig(new AuthService(mock(UserRepository.class),
                mock(TenantProfileRepository.class), mock(CustomerProfileRepository.class),
                mock(PasswordEncoder.class), jwt, mock(TokenRevocationService.class),
                refreshTokenService, refreshRepo, audit));
        wireMfa(svc, realMfaPolicy(), mock(com.innbucks.userservice.security.MfaTokenService.class),
                mock(MfaService.class), mock(DeviceTrustService.class));
        StaffEligibility eligibility = mock(StaffEligibility.class);
        when(eligibility.isInvitePending(invited)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "staffEligibility", eligibility);

        // Staff-invite-pending, not the MFA guard's 403 that would otherwise answer first.
        assertThrows(com.innbucks.userservice.exception.StaffInvitePendingException.class,
                () -> svc.refresh("rt", "dev-1", AuditContext.none()));
        verify(audit).recordFailure(eq(AuditEventType.AUTH_REFRESH_ACCOUNT_INACTIVE),
                eq("tariro.moyo@innbucks.co.zw"), any(), any(), any(), eq("staff_invite_pending"), any(), any());
        verifyNoInteractions(refreshRepo);
    }

    @Test
    void changePassword_refusesARefreshTokenAsItsBearer() {
        // FC-94: the refresh token is signed like an access token; it must not
        // change a password. Refused before anything is read.
        UserRepository userRepo = mock(UserRepository.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.isTokenValid(anyString())).thenReturn(true);
        when(jwt.isRefreshToken(anyString())).thenReturn(true);
        TokenRevocationService rev = mock(TokenRevocationService.class);

        AuthService svc = withLockoutConfig(new AuthService(userRepo, mock(TenantProfileRepository.class),
                mock(CustomerProfileRepository.class), mock(PasswordEncoder.class), jwt, rev,
                mock(RefreshTokenService.class), mock(RefreshTokenRepository.class), mock(AuditService.class)));

        assertThrows(AuthService.PasswordChangeException.class, () -> svc.changePassword("a-refresh-token",
                changeReq("current", "new-pw"), com.innbucks.userservice.service.AuditContext.none()));
        verifyNoInteractions(userRepo);
        verify(rev, never()).requireCurrentSession(anyString(), anyLong());
    }
}
