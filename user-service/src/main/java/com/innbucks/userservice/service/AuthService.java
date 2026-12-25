package com.innbucks.userservice.service;

import com.innbucks.userservice.dto.*;
import com.innbucks.userservice.entity.*;
import com.innbucks.userservice.event.AccountLockedEvent;
import com.innbucks.userservice.repository.*;
import com.innbucks.userservice.util.HtmlSanitizer;
import com.innbucks.userservice.util.MsisdnMasking;
import com.innbucks.userservice.util.MsisdnValidator;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.MfaTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService implements ApplicationEventPublisherAware {

    // Setter-injected (not constructor) so @RequiredArgsConstructor — and every
    // unit-test construction of AuthService — is unaffected. Null only in a
    // plain unit test that didn't set it; publishAccountLocked() null-guards.
    private ApplicationEventPublisher eventPublisher;

    // MFA collaborators — setter-injected so the existing 8 AuthServiceTest
    // construction sites don't need to widen. A login that finds them null
    // (only in plain unit tests) behaves as if MFA were disabled, matching the
    // pre-feature behaviour those tests were written against.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.security.MfaPolicy mfaPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.security.MfaTokenService mfaTokenService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfaService mfaService;
    // "Remember this device" trusted-device bypass. Setter-/field-injected like
    // the other MFA collaborators so the existing AuthServiceTest construction
    // sites don't widen. Null in a plain unit test means no trusted-device skip
    // (and no trust minted) — i.e. every login still goes through the MFA gate,
    // matching the pre-feature behaviour those tests assert.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DeviceTrustService deviceTrustService;

    // The one writer of users.token_version (OWASP A07 / CWE-613): atomic
    // UPDATE ... RETURNING, in-memory copy, Redis publish after commit. Field-
    // injected (not a constructor arg) so the many AuthServiceTest construction
    // sites don't have to widen — but REQUIRED in the running service, and
    // bumper() fails loudly rather than skipping a bump when it is missing: a
    // skipped bump is a session that should have ended and didn't.
    @org.springframework.beans.factory.annotation.Autowired
    private TokenVersionBumper tokenVersionBumper;

    private TokenVersionBumper bumper() {
        if (tokenVersionBumper == null) {
            throw new IllegalStateException("TokenVersionBumper is not wired");
        }
        return tokenVersionBumper;
    }

    // A09 security-abuse counters (feed prometheus/alerts.yaml). Field-injected
    // (not a constructor arg) so the many AuthServiceTest construction sites
    // don't widen; null in a plain unit test => sec(...) is a no-op.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.config.SecurityMetrics securityMetrics;

    /**
     * Expands the account's roles into the {@code perms} JWT claim (V35).
     * Field-injected for the same reason as the collaborators above — the many
     * AuthServiceTest construction sites shouldn't have to widen.
     *
     * <p>Null in a plain unit test means an empty {@code perms} claim, which is
     * exactly what a pre-V35 token carries: the holder authorizes through
     * {@code hasRole} as before. So a missing resolver narrows what the token can
     * do, never widens it.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.security.PermissionResolver permissionResolver;

    /**
     * Organizations (V39): created at registration, and the source of the
     * orgId / orgRole / products claims. Field-injected for the same reason as
     * the collaborators above; null in a plain unit test means no organization
     * is created and no organization claims are minted — exactly the pre-V39
     * token those tests assert.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrganizationService organizationService;

    /**
     * Staff accounts (V44): registration reserves the staff email domains, an
     * INVITED staff account is refused a session, and a profiled account never
     * carries organization claims. Field-injected for the same reason as the
     * collaborators above; null only in a plain unit test, where no account has
     * a staff profile.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private StaffEligibility staffEligibility;

    /**
     * Adds a business to the InnBucks app account that already holds the phone
     * (registration with {@code phoneCode}). Field-injected like the rest; null
     * only in the plain unit tests, where a taken phone is refused as before.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BusinessRegistrationService businessRegistrations;

    /**
     * The mint-time eligibility filter (V44) — see {@link StaffMintFilter}. Null
     * only in a plain unit test, where the token is minted unfiltered.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private StaffMintFilter staffMintFilter;

    /**
     * Withholds the roles of a suspended service (V53) — see
     * {@link com.innbucks.userservice.security.ServiceSuspensionFilter}. Null
     * only in a plain unit test, where nothing is suspended.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.security.ServiceSuspensionFilter serviceSuspensionFilter;

    /**
     * Bank support-portal agents (FC-85): their accounts sign in ONLY through
     * {@code POST /auth/support-portal/token}, so the password login and the mint
     * refuse them. Required in the running service; null only in a plain unit
     * test, where the reserved address alone still identifies an agent.
     */
    @org.springframework.beans.factory.annotation.Autowired
    private com.innbucks.userservice.security.SupportPortalAgents supportPortalAgents;

    private boolean isSupportPortalAgent(User user) {
        return supportPortalAgents != null
                ? supportPortalAgents.isAgent(user)
                : com.innbucks.userservice.security.SupportPortalAgents.isReservedEmail(user.getEmail());
    }

    /**
     * The mint's refusal of a support-portal agent (FC-85): the ordinary
     * invalid-credentials answer. Run before a refresh family is written, so no
     * refresh row ever exists for such an account, and again in
     * {@link #buildResponse} as the backstop no path can skip.
     */
    private void refuseSupportPortalAgentMint(User user) {
        if (isSupportPortalAgent(user)) {
            log.error("Mint refused — support-portal agent account userId={} (portal sign-in only)", user.getId());
            throw new InvalidCredentialsException();
        }
    }

    /** Null-safe security-metric emit — no-op when SecurityMetrics isn't wired
     *  (plain unit tests). Keeps the call sites free of repeated null checks. */
    private void sec(java.util.function.Consumer<com.innbucks.userservice.config.SecurityMetrics> op) {
        if (securityMetrics != null) op.accept(securityMetrics);
    }

    /**
     * Per-(account, address) password strikes (TIC-186). Spring always injects
     * {@link JdbcLoginLockoutStore}; a service built with {@code new} in a plain
     * unit test gets its own in-memory store, the way {@link #sec} tolerates a
     * missing SecurityMetrics.
     */
    private LoginLockoutStore loginLockoutStore;

    @org.springframework.beans.factory.annotation.Autowired
    public void setLoginLockoutStore(LoginLockoutStore loginLockoutStore) {
        this.loginLockoutStore = loginLockoutStore;
    }

    /** FC-111: anonymous failed sign-ins reach the audit chain at most once per address and reason per window. */
    private SignInAuditThrottle signInAuditThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSignInAuditThrottle(SignInAuditThrottle signInAuditThrottle) {
        this.signInAuditThrottle = signInAuditThrottle;
    }

    /**
     * Writes an ANONYMOUS sign-in refusal to the audit chain unless the
     * per-address throttle has already recorded this reason from this address
     * in the window (FC-111). The refusal itself, and its metric, are unchanged.
     * Never used for a wrong password on a real account: the lock bounds those.
     */
    private void recordAnonymousSignInRefusal(AuditEventType type, String targetId, String reason,
                                              java.util.Map<String, Object> metadata, AuditContext auditContext) {
        if (signInAuditThrottle != null
                && !signInAuditThrottle.shouldRecord(reason, auditContext == null ? null : auditContext.addressKey())) {
            return;
        }
        auditService.recordFailure(type, null, AuditService.ACTOR_TYPE_ANONYMOUS,
                targetId, AuditService.TARGET_TYPE_USER, reason, metadata, auditContext);
    }

    /**
     * The short transactions {@link #changePassword} runs its writes in, so the
     * password hashes between them hold no connection. A setter so every unit-test
     * construction of this class is unaffected; with none set a phase runs inline.
     */
    private TransactionTemplate phaseTx;

    @org.springframework.beans.factory.annotation.Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.phaseTx = new TransactionTemplate(transactionManager);
    }

    private LoginLockoutStore loginLockouts() {
        if (loginLockoutStore == null) {
            loginLockoutStore = new InMemoryLoginLockoutStore();
        }
        return loginLockoutStore;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    private void publishAccountLocked(User user, Instant lockedUntil) {
        if (eventPublisher == null) {
            return; // plain unit test without a Spring context
        }
        eventPublisher.publishEvent(new AccountLockedEvent(
                user.getId(), user.getFirstName(), user.getEmail(), user.getPhoneNumber(),
                user.hasRole(User.Role.CUSTOMER), lockedUntil));
    }

    private void publishSecurityAlert(User user, com.innbucks.userservice.event.AccountSecurityAlertEvent.Type type) {
        if (eventPublisher == null) {
            return; // plain unit test without a Spring context
        }
        eventPublisher.publishEvent(new com.innbucks.userservice.event.AccountSecurityAlertEvent(
                user.getId(), user.getFirstName(), user.getEmail(), user.getPhoneNumber(),
                user.hasRole(User.Role.CUSTOMER), type));
    }

    /**
     * The password step's refusal for a deactivated account — shared by the
     * up-front check and the race backstop on the token-version bump, so both
     * answer and audit identically.
     */
    private void refuseInactiveLogin(User user, AuditContext auditContext) {
        recordAnonymousSignInRefusal(AuditEventType.AUTH_LOGIN_FAILURE,
                String.valueOf(user.getId()), "account_inactive", null, auditContext);
        sec(m -> m.loginFailure("account_inactive"));
        throw new RuntimeException("Account is not active. Please contact a SUPER_ADMIN for approval.");
    }

    private final UserRepository userRepository;
    private final TenantProfileRepository tenantProfileRepository;
    private final CustomerProfileRepository customerProfileRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final TokenRevocationService tokenRevocationService;
    private final RefreshTokenService refreshTokenService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditService auditService;

    @Value("${innbucks.account-lockout.max-attempts:7}")
    private int maxFailedLoginAttempts;

    @Value("${innbucks.account-lockout.duration-minutes:30}")
    private int lockoutDurationMinutes;

    /** Deployment country pin (ISO 3166-1 alpha-2). System users (EVENT_ORGANIZER,
     *  MERCHANT_ADMIN) created here are by definition rooted in THIS cell, so
     *  their home_country is the deployment country — no MSISDN derivation
     *  for the staff path. Set via INNBUCKS_COUNTRY env var. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry = "ZW";

    // SUPER_ADMIN accounts are seeded without a country, but downstream
    // services (e.g. event-service createEvent) reject a token that carries
    // no country claim. Default superadmins to Zimbabwe. Scoped to
    // SUPER_ADMIN only — for any other role a blank country is a real data
    // gap we don't want to silently paper over.
    private static final String DEFAULT_SUPER_ADMIN_COUNTRY = "Zimbabwe";

    /** The one role a gate sign-in's session carries (V57). Reserved: no account may hold it. */
    private static final String GATE_SCANNER_ROLE = com.innbucks.userservice.security.GateSession.ROLE;

    /**
     * Raised by {@link #login} when the resolved account has an active
     * lockout for this address (see {@link LoginLockoutStore}), and by
     * {@link #changePassword} when that account's password change is locked.
     * Carries the deadline the FE renders as a countdown; the controller maps this
     * to a 423 LOCKED response and surfaces {@code lockedUntil} in the body.
     */
    public static class AccountLockedException extends RuntimeException {
        private final Instant lockedUntil;

        public AccountLockedException(Instant lockedUntil) {
            this(lockedUntil, "Account temporarily locked due to too many failed login attempts");
        }

        public AccountLockedException(Instant lockedUntil, String message) {
            super(message);
            this.lockedUntil = lockedUntil;
        }

        public Instant getLockedUntil() {
            return lockedUntil;
        }
    }

    /**
     * Raised on every "Invalid credentials" outcome (unknown identifier
     * OR wrong password). A dedicated subclass lets the @Transactional
     * {@code noRollbackFor} preserve the failed_login_attempts /
     * locked_until writes that fire on the wrong-password path —
     * Spring's default rollback-on-RuntimeException would otherwise
     * undo them and the lockout would never actually persist.
     * The 400 response shape matches whatever the generic
     * RuntimeException handler renders ("Invalid credentials" in the
     * message field) so the lockout-transition response stays
     * indistinguishable from wrong-pw-against-nonexistent-account.
     */
    public static class InvalidCredentialsException extends RuntimeException {
        public InvalidCredentialsException() {
            super("Invalid credentials");
        }
    }

    /**
     * Raised by {@link #login} when the resolved account has been registered
     * but never approved (first-activated) by a SUPER_ADMIN. Such an account
     * carries only an unusable placeholder password, so a login attempt would
     * otherwise fail the password check and surface the generic
     * "Invalid credentials" — misleading for someone who has simply not been
     * approved yet. The exception's message is a typed constant, safe to
     * passthrough. The handler maps it to 403 with a distinct
     * {@code account_pending_approval} error code so the FE can route the user
     * to a "pending approval" screen rather than a "wrong password" one.
     */
    public static class AccountPendingApprovalException extends RuntimeException {
        public AccountPendingApprovalException() {
            super("Your account is pending approval. You'll be able to sign in once an administrator approves it.");
        }
    }

    /**
     * Raised by {@link #refresh} when the account's CURRENT role set mandates a
     * second factor but the account has none enrolled. Only reachable when the
     * two drift apart while a session is live, which happens two ways:
     *
     * <ul>
     *   <li>An account the policy does not challenge — a CUSTOMER — is granted
     *       a role that mandates MFA. {@code UserAdminService.setRoles} bumps
     *       {@code tokenVersion}, so the old ACCESS token dies — but it does
     *       not revoke the refresh-token row, and {@link #refresh} re-reads the
     *       live user and mints a fresh access token carrying the new
     *       privileged roles. Without this guard that token would never have
     *       passed an MFA gate, indefinitely, because each refresh rotates a
     *       new one.</li>
     *   <li>A SUPER_ADMIN calls {@code /admin/users/{id}/mfa/reset}, which
     *       wipes the secret so the user "must re-enrol on next login" — but
     *       leaves their refresh token live, so refreshing instead of logging
     *       in dodged the re-enrolment entirely. The same guard closes it.</li>
     * </ul>
     *
     * <p>403 rather than 400 for the same reason as
     * {@link AccountPendingApprovalException}: the token is genuine, the
     * account state is simply not permitted to hold a session. The
     * {@code mfa_enrollment_required} code tells the FE to send the user
     * through a full login, which lands them on forced enrolment.
     */
    public static class MfaEnrollmentRequiredException extends RuntimeException {
        public MfaEnrollmentRequiredException() {
            super("Your role now requires two-factor authentication. Please sign in again to set it up.");
        }
    }

    /**
     * Thrown by {@link #changePassword(String, ChangePasswordRequestDTO,
     * AuditContext)} when the request can't be processed. The {@link #message}
     * is user-facing and safe to forward verbatim — every constructor argument
     * comes from this class's own throw sites, never from raw upstream text.
     * Mapped to 400 by {@link com.innbucks.userservice.exception.GlobalExceptionHandler}
     * so the FE sees the specific reason ("Current password does not match")
     * instead of the generic catch-all ("We couldn't process your request").
     */
    public static class PasswordChangeException extends RuntimeException {
        public PasswordChangeException(String message) {
            super(message);
        }
    }

    @Transactional
    public AuthResponseDTO register(RegisterRequestDTO request) {
        log.info("Starting system user registration email={} defaultServices={}",
                request.getEmail(), request.getDefaultServices());

        // Registration creates business owners only; its roles come from
        // defaultServices. A non-empty `roles` used to be dropped silently, so a
        // console creating "staff" here got an organizer or merchant admin with
        // an organization of their own. Refused now; absent or [] still accepted.
        if (request.getRoles() != null && !request.getRoles().isEmpty()) {
            log.warn("Registration refused — a roles list was sent email={}", request.getEmail());
            throw com.innbucks.userservice.exception.StaffPolicyException.rolesNotAccepted();
        }
        // A staff address is never self-registered (V44). Checked BEFORE the
        // duplicate-email check below, so registration cannot be used to find
        // out which staff addresses exist.
        if (staffEligibility != null) {
            staffEligibility.requireEmailNotReserved(request.getEmail(), null, "register");
        }

        Set<String> bundles = parseBundles(request.getDefaultServices());
        // Services.rolesFor still speaks the built-in Role enum — bundle-to-role
        // is a fixed platform mapping, not something an operator composes — so
        // convert to the names User.roles now holds.
        Set<String> roles = Services.rolesFor(bundles).stream()
                .map(Enum::name)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (roles.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "We don't have a role available for the services you selected.");
        }

        // The InnBucks app account already on this phone, when it is one a
        // business can be added to (BusinessRegistrationService). Looked up
        // quietly here so the email check below can leave out that account's
        // own address: the customer may have given it at tier 2.
        String phoneForLookup = MsisdnValidator.normalizeToE164(request.getPhoneNumber(), deploymentCountry)
                .orElse(null);
        User appAccount = businessRegistrations == null || phoneForLookup == null ? null
                : userRepository.findByPhoneNumber(phoneForLookup)
                        .filter(u -> deploymentCountry.equalsIgnoreCase(u.getHomeCountry()))
                        .filter(businessRegistrations::isCustomerOnly)
                        .orElse(null);

        // Case-insensitive so a case-variant of an existing address is caught
        // (uk_users_email is case-sensitive, so an exact check alone would let
        // John@Example.com register alongside john@example.com).
        boolean emailTaken = appAccount == null
                ? userRepository.existsByEmailIgnoreCase(request.getEmail())
                : userRepository.findAllByEmailIgnoreCase(request.getEmail()).stream()
                        .anyMatch(other -> !other.getId().equals(appAccount.getId()));
        if (emailTaken) {
            log.warn("Registration failed, email already registered email={}", request.getEmail());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email already registered");
        }
        // Step 4: use the composite (phone, home_country) check matching the
        // new uk_users_phone_country constraint. System users are anchored
        // to this cell's deployment country.
        // Canonicalise to E.164 (+<cc><national>) against this cell's country
        // before the uniqueness check and before storing — one format
        // everywhere, and uk_users_phone_country can't be fooled by a trunk-0
        // or no-country-code spelling of an already-registered number.
        String normalizedPhone = MsisdnValidator.normalizeToE164(request.getPhoneNumber(), deploymentCountry)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Invalid phone number: " + request.getPhoneNumber()));
        if (userRepository.existsByPhoneNumberAndHomeCountry(normalizedPhone, deploymentCountry)) {
            if (appAccount != null) {
                // An InnBucks app customer registering a business: add it to
                // that account once the phone is proven with a code.
                return businessRegistrations.addBusiness(appAccount, normalizedPhone, request, bundles);
            }
            log.warn("Registration failed, phone already registered phone={}", MsisdnMasking.mask(normalizedPhone));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone number already registered");
        }
        // Staff never belong to a business (owner rule): a staff member's own
        // phone cannot become one either. Answered like any taken number, so it
        // tells an anonymous caller nothing about who is staff.
        if (businessRegistrations != null && businessRegistrations.isStaffContactPhone(normalizedPhone)) {
            log.warn("Registration failed, phone is a staff contact phone phone={}", MsisdnMasking.mask(normalizedPhone));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone number already registered");
        }

        // No password is collected at registration. Store an unguessable
        // placeholder so the NOT NULL column is satisfied and the account
        // cannot be logged into; the real default password (#Pass123) is
        // assigned by UserAdminService when a SUPER_ADMIN approves (first
        // activates) the account. Created inactive + unapproved by default.
        User user = User.builder()
                // Strip any HTML from the free-text name fields before they are
                // persisted (OWASP A03 / stored-XSS). Invisible to legitimate
                // callers — real names carry no markup.
                .firstName(HtmlSanitizer.stripAll(request.getFirstName()))
                .middleName(HtmlSanitizer.stripAll(request.getMiddleName()))
                .lastName(HtmlSanitizer.stripAll(request.getLastName()))
                .phoneNumber(normalizedPhone)
                .email(request.getEmail())
                .country(HtmlSanitizer.stripAll(request.getCountry()))
                // home_country is the cell-routing key — different from the
                // free-text `country` field above. Staff are rooted in the
                // cell they were created in.
                .homeCountry(deploymentCountry)
                .password(passwordEncoder.encode("!PENDING-" + java.util.UUID.randomUUID()))
                .roles(roles)
                .defaultServices(bundles)
                .business(request.isBusiness())
                .mfaEnabled(false)
                .build();

        userRepository.save(user);
        log.info("User entity saved (pending approval) email={} userId={} roles={} bundles={} isBusiness={}",
                user.getEmail(), user.getId(), roles, bundles, request.isBusiness());

        if (request.isBusiness()) {
            log.info("Business account, creating tenant profile userId={}", user.getId());
            String bpoNumber = HtmlSanitizer.stripAll(request.getBpoNumber());
            // BPO / tax number is unique across registered businesses — reject a
            // second business claiming the same number (checked on the sanitised
            // value, the same form that gets stored).
            if (bpoNumber != null && !bpoNumber.isBlank()
                    && tenantProfileRepository.existsByBpoNumber(bpoNumber)) {
                log.warn("Registration failed, BPO number already registered userId={}", user.getId());
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "BPO number already registered");
            }
            TenantProfile profile = TenantProfile.builder()
                    .user(user)
                    // Strip HTML from the free-text business name before persisting
                    // (OWASP A03 / stored-XSS); surfaces on organizer/event listings.
                    .businessName(HtmlSanitizer.stripAll(request.getBusinessName()))
                    .businessAddress(HtmlSanitizer.stripAll(request.getBusinessAddress()))
                    .businessEmail(request.getBusinessEmail())
                    .bpoNumber(bpoNumber)
                    .build();
            tenantProfileRepository.save(profile);
            log.info("Tenant profile saved userId={}", user.getId());
        }

        // Every account registered here owns a business: the bundles above only
        // grant owner roles (EVENT_ORGANIZER / MERCHANT_ADMIN). So each gets the
        // organization it runs, named after the business when there is one and
        // after the person otherwise, with the chosen bundles as its products.
        // Same transaction as the user row — a registration never leaves an
        // owner without their organization.
        if (organizationService != null) {
            organizationService.createForOwner(user,
                    request.isBusiness() ? request.getBusinessName() : null,
                    request.isBusiness() && request.getBusinessEmail() != null
                            && !request.getBusinessEmail().isBlank()
                            ? request.getBusinessEmail() : user.getEmail(),
                    user.getPhoneNumber(),
                    request.isBusiness() ? request.getBusinessAddress() : null,
                    null,
                    bundles);
        }

        log.info("Registration complete (pending approval) email={} roles={} bundles={}", user.getEmail(), roles, bundles);
        return AuthResponseDTO.builder()
                .email(user.getEmail())
                .roles(roleNames(user.getRoles()))
                .defaultServices(new ArrayList<>(bundles))
                .mfaRequired(false)
                .mustChangePassword(false)
                .build();
    }

    // noRollbackFor: the wrong-password branch persists the
    // failed_login_attempts increment (and possibly the locked_until
    // stamp) and THEN throws InvalidCredentialsException so the caller
    // sees a 400. Without this, Spring's default rollback would undo
    // the save and the lockout counter would never accumulate.
    // AccountLockedException doesn't actually need to suppress rollback
    // (it throws without any writes) but is listed for clarity in case
    // we add side-effects later.
    @Transactional(noRollbackFor = {
            InvalidCredentialsException.class,
            AccountLockedException.class
    })
    /**
     * Backwards-compatible overload used by tests / callers that don't have a
     * channel header. Defaults to WEB — the strictest-by-default policy means
     * unit tests get the same MFA decisions a real WEB login would.
     */
    public AuthResponseDTO login(LoginRequestDTO request, String deviceId, AuditContext auditContext) {
        return login(request, deviceId,
                com.innbucks.userservice.security.AuthChannel.WEB, auditContext);
    }

    /**
     * Backwards-compatible overload that carries no trusted-device token —
     * delegates to the full 5-arg method with a null trust token (so the
     * trusted-device skip never fires). Preserves the existing 4-arg signature
     * that tests call. Transactional itself for the reason given on the 5-arg
     * method: the delegation below is a self-invocation that bypasses the proxy.
     */
    @Transactional(noRollbackFor = {
            InvalidCredentialsException.class,
            AccountLockedException.class
    })
    public AuthResponseDTO login(LoginRequestDTO request, String deviceId,
                                 com.innbucks.userservice.security.AuthChannel channel,
                                 AuditContext auditContext) {
        return login(request, deviceId, null, channel, auditContext);
    }

    // This 5-arg method is the real transactional boundary. The 3-/4-arg
    // overloads above delegate here by a self-invocation (which bypasses the
    // Spring proxy), so the annotation MUST live here too — otherwise a direct
    // caller (the controller, which always passes the channel) runs the
    // failed-attempt / last-login writes with no active transaction and Hibernate
    // throws InvalidDataAccessApiUsageException ("No active transaction for update
    // or delete query"). noRollbackFor mirrors the overload so a bad-credential /
    // lockout failure still commits its counter increment + audit row.
    //
    // deviceTrustToken is the raw X-Device-Trust-Token header (nullable). When a
    // login that WOULD be MFA-challenged presents a matching, non-expired trust
    // token for this (user, deviceId), the whole challenge is skipped — see the
    // trusted-device check inside the MFA gate below.
    @Transactional(noRollbackFor = {
            InvalidCredentialsException.class,
            AccountLockedException.class
    })
    public AuthResponseDTO login(LoginRequestDTO request, String deviceId, String deviceTrustToken,
                                 com.innbucks.userservice.security.AuthChannel channel,
                                 AuditContext auditContext) {
        java.util.Optional<User> resolved = resolveUser(request);
        if (resolved.isEmpty()) {
            // Unknown identifier. actor stays ANONYMOUS; target_id is
            // the offered identifier so forensics can answer "who's
            // probing for accounts that don't exist".
            recordAnonymousSignInRefusal(AuditEventType.AUTH_LOGIN_FAILURE,
                    request.getIdentifier(), "unknown_identifier",
                    java.util.Map.of("identifier", String.valueOf(request.getIdentifier())),
                    auditContext);
            sec(m -> m.loginFailure("unknown_identifier"));
            throw new InvalidCredentialsException();
        }
        User user = resolved.get();

        // A bank support-portal agent's account (FC-85, owner decision 2026-12-08)
        // signs in only through the portal's exchange: key + allow-listed address +
        // the bank's signed note. Here it is answered EXACTLY like an unknown
        // identifier — same exception, no password check, no strike counted, no
        // lockout — so the password step is no oracle for which agents exist.
        if (isSupportPortalAgent(user)) {
            log.warn("Login refused — support-portal agent account userId={} (portal sign-in only)", user.getId());
            recordAnonymousSignInRefusal(AuditEventType.AUTH_LOGIN_FAILURE,
                    String.valueOf(user.getId()), "support_portal_agent", null, auditContext);
            sec(m -> m.loginFailure("support_portal_agent"));
            throw new InvalidCredentialsException();
        }

        // Registered-but-not-yet-approved accounts (created via /auth/register)
        // land inactive + unapproved with an unusable placeholder password, so a
        // login attempt would otherwise fail the password check below and return
        // the generic "Invalid credentials" — misleading for someone who is simply
        // waiting on a SUPER_ADMIN to approve them. Surface the real reason up
        // front instead. This MUST run before the password check because a pending
        // account has no real password to match. Every other account type is
        // created already-approved (OtpService / ShopStaffService) and pre-existing rows are back-filled by V26, so
        // "inactive AND unapproved" is uniquely a still-pending registration — a
        // deactivated (previously-approved) account keeps approved=true and falls
        // through to the not-active check further down.
        if (!user.isActive() && !user.isApproved()) {
            log.info("Login rejected — account pending approval userId={}", user.getId());
            recordAnonymousSignInRefusal(AuditEventType.AUTH_LOGIN_FAILURE,
                    String.valueOf(user.getId()), "account_pending_approval", null, auditContext);
            sec(m -> m.loginFailure("account_pending_approval"));
            throw new AccountPendingApprovalException();
        }

        Instant now = Instant.now();
        // TIC-186 (owner decision, 2026-12-16): strikes and the lock belong to
        // this (account, client address) pair, never to the account as a whole.
        // An account-wide lock let anyone who knew a sign-in email keep its owner
        // out by typing junk passwords. The owner is still emailed at each lock.
        String addressKey = LoginLockoutStore.normalise(auditContext == null ? null : auditContext.addressKey());
        LoginLockoutStore.State lockout = loginLockouts().find(user.getId(), addressKey).orElse(null);
        // A lock written to the account before V59 still holds until it lapses
        // (at most the lock duration after the deploy); nothing writes it now.
        if (lockout == null && user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            lockout = new LoginLockoutStore.State(user.getFailedLoginAttempts(), user.getLockedUntil());
        }

        // Active lockout — short-circuit BEFORE the password check so an
        // attacker who guesses the right password during the lock still can't
        // sneak in from this address.
        if (lockout != null && lockout.lockedAt(now)) {
            log.warn("Login rejected — locked for this address userId={} lockedUntil={}",
                    user.getId(), lockout.lockedUntil());
            recordAnonymousSignInRefusal(AuditEventType.AUTH_LOGIN_REJECTED_LOCKED,
                    String.valueOf(user.getId()), "account_locked",
                    java.util.Map.of("lockedUntil", lockout.lockedUntil().toString()),
                    auditContext);
            sec(m -> m.loginFailure("account_locked"));
            throw new AccountLockedException(lockout.lockedUntil());
        }
        // Lockout served — the strike below (or the success) starts a fresh
        // count for this address. A09: record the auto-unlock so the lockout
        // lifecycle is complete in the audit trail (pairs with AUTH_ACCOUNT_LOCKED).
        if (lockout != null && lockout.lockElapsedAt(now)) {
            auditService.recordSuccess(
                    AuditEventType.AUTH_ACCOUNT_UNLOCKED,
                    null, AuditService.ACTOR_TYPE_SYSTEM,
                    String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                    java.util.Map.of("reason", "lockout_window_elapsed"),
                    auditContext);
            sec(m -> m.accountUnlocked());
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            // One atomic statement: two wrong passwords at once can never both
            // read 6 and both write 7 (TIC-186). justLocked is true exactly once.
            LoginLockoutStore.Strike strike = loginLockouts().strike(user.getId(), addressKey, now,
                    maxFailedLoginAttempts, Duration.ofMinutes(lockoutDurationMinutes));
            int attempts = strike.attempts();
            boolean justLocked = strike.justLocked();
            if (justLocked) {
                log.warn("Account locked for one address userId={} attempts={} until={}",
                        user.getId(), attempts, strike.lockedUntil());
                publishAccountLocked(user, strike.lockedUntil());
            } else {
                log.info("Failed login attempt userId={} attempts={} threshold={}",
                        user.getId(), attempts, maxFailedLoginAttempts);
            }

            auditService.recordFailure(
                    AuditEventType.AUTH_LOGIN_FAILURE,
                    null, AuditService.ACTOR_TYPE_ANONYMOUS,
                    String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                    "wrong_password",
                    java.util.Map.of("attempts", attempts),
                    auditContext);
            if (justLocked) {
                // Separate event so dashboards can alert specifically on
                // "this pair just crossed the threshold".
                auditService.recordSuccess(
                        AuditEventType.AUTH_ACCOUNT_LOCKED,
                        null, AuditService.ACTOR_TYPE_SYSTEM,
                        String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                        java.util.Map.of(
                                "attempts", attempts,
                                "lockedUntil", strike.lockedUntil().toString(),
                                "durationMinutes", lockoutDurationMinutes,
                                "scope", "address"),
                        auditContext);
            }
            sec(m -> m.loginFailure("wrong_password"));
            if (justLocked) {
                sec(m -> m.accountLocked());
            }
            // Same response shape as wrong-pw on a nonexistent account so
            // the lockout-triggering attempt doesn't become an oracle for
            // "this identifier exists". Later attempts from this address hit
            // the 423 branch above. The @Transactional noRollbackFor on this
            // method keeps the strike committed despite the throw.
            throw new InvalidCredentialsException();
        }
        if (!user.isActive()) {
            refuseInactiveLogin(user, auditContext);
        }
        // An INVITED staff account signs in only after redeeming its invite
        // (V44) — refused here, before any mfaToken is handed out. A backstop:
        // creation, adoption and reactivation all leave the account with an
        // unusable password, so a correct one should never reach this line.
        if (staffEligibility != null && staffEligibility.isInvitePending(user)) {
            auditService.recordFailure(
                    AuditEventType.AUTH_LOGIN_FAILURE,
                    null, AuditService.ACTOR_TYPE_ANONYMOUS,
                    String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                    "staff_invite_pending", null, auditContext);
            sec(m -> m.loginFailure("staff_invite_pending"));
            throw new com.innbucks.userservice.exception.StaffInvitePendingException();
        }

        // Single-active-session: bump the token version BEFORE minting and
        // revoke every still-live refresh-token row for this user. The
        // version bump invalidates every access token previously issued
        // (JwtFilter compares the claim to users.token_version on each
        // request); the refresh-revoke prevents the previous device from
        // extending its session via /auth/refresh. Together they enforce
        // "last login wins" — and the @Transactional means both writes
        // commit atomically. The lockout-counter reset rides on the same
        // save so a successful login wipes any prior strikes.
        //
        // The bump is conditional on the account STILL being active, in the
        // same atomic UPDATE. The isActive() check above read the row before the
        // (slow, Argon2) password check; a deactivation committed in between
        // makes this match nothing, and the login is refused instead of minting
        // a session for an account that was just switched off. The other
        // interleaving — this bump first — is safe too: the deactivation's own
        // UPDATE waits on this row and bumps past it (v+2), killing whatever this
        // login mints. The new version reaches the shared Redis after commit.
        if (!bumper().bumpIfActive(user)) {
            refuseInactiveLogin(user, auditContext);
        }
        long newVersion = user.getTokenVersion();
        // A correct password clears this address's strikes only: an attacker's
        // other addresses stay counted (TIC-186).
        if (lockout != null) {
            loginLockouts().clear(user.getId(), addressKey);
        }
        userRepository.save(user);
        int revokedFamilies = refreshTokenRepository.revokeAllForUser(user.getId(), Instant.now());
        log.info("Login bumped tokenVersion userId={} newVersion={} revokedRefreshTokens={}",
                user.getId(), newVersion, revokedFamilies);

        auditService.recordSuccess(
                AuditEventType.AUTH_LOGIN_SUCCESS,
                String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                java.util.Map.of(
                        "tokenVersion", newVersion,
                        "hasDeviceId", deviceId != null && !deviceId.isBlank(),
                        "revokedPriorFamilies", revokedFamilies),
                auditContext);

        // MFA gate. On USSD/WhatsApp the policy bypasses 2FA entirely; on
        // WEB/MOBILE, system users MUST satisfy 2FA, customers only if they've
        // opted in. mfaPolicy is null only in plain unit tests (no Spring) —
        // such tests get the pre-feature behaviour (no MFA challenge).
        if (mfaPolicy != null && mfaPolicy.shouldChallenge(user, channel)) {
            // Trusted-device bypass — BEFORE any mfaToken is minted. If this
            // device was "remembered" at a prior step-2 (matching, non-expired
            // trust token presented for THIS user+device), skip the whole 2FA
            // challenge and issue the real token. A mismatched / expired /
            // unknown token is NOT an error — isTrusted() returns false and we
            // fall through to the normal challenge below.
            if (deviceTrustService != null
                    && deviceId != null && !deviceId.isBlank()
                    && deviceTrustToken != null && !deviceTrustToken.isBlank()
                    && deviceTrustService.isTrusted(user.getId(), deviceId, deviceTrustToken)) {
                log.info("MFA skipped via trusted device userId={}", user.getId());
                auditService.recordSuccess(
                        AuditEventType.AUTH_LOGIN_SUCCESS,
                        String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                        String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                        java.util.Map.of("mfaSkippedViaTrustedDevice", true),
                        auditContext);
                return issueToken(user, deviceId);
            }
            if (!user.isMfaEnabled() || user.getMfaSecret() == null) {
                // System user on web/mobile but no secret yet → force enrolment.
                String enrolToken = mfaTokenService.issue(user.getId(),
                        com.innbucks.userservice.security.MfaTokenService.Purpose.ENROLLMENT);
                log.info("Login requires MFA enrolment userId={}", user.getId());
                return AuthResponseDTO.builder()
                        .mfaEnrollmentRequired(true)
                        .mfaToken(enrolToken)
                        .build();
            }
            String loginToken = mfaTokenService.issue(user.getId(),
                    com.innbucks.userservice.security.MfaTokenService.Purpose.LOGIN_MFA);
            log.info("Login requires MFA code userId={}", user.getId());
            return AuthResponseDTO.builder()
                    .mfaRequired(true)
                    .mfaToken(loginToken)
                    .build();
        }

        return issueToken(user, deviceId);
    }

    /**
     * Step 2 of an MFA-required login: verify the TOTP / backup code carried
     * with the step-1 mfaToken, and (if it matches) mint the real access +
     * refresh tokens via {@link #issueToken}. Same authorization model as the
     * original {@code login} from here on.
     *
     * <p>When {@code rememberDevice} is true AND a non-blank {@code deviceId}
     * was supplied, this also mints a one-time "remember this device" trust
     * token (via {@link DeviceTrustService}), persists its hash against the
     * device, and returns the RAW token + expiry on the response so the client
     * can present it on future logins to skip the 2FA challenge.
     *
     * <p><b>Rollback rules.</b> A wrong code, a lockout and a bad token COMMIT
     * (the strike counter and lockout stamp must survive the refusal). A LOST
     * compare-and-set does not: {@link MfaTokenService.MfaTokenSpentException}
     * is thrown after {@code verifyForLogin} may already have consumed a backup
     * code, and that consumption must not outlive a refusal that minted nothing.
     * It is the more specific rule, so it wins over the
     * {@code InvalidMfaTokenException} it extends; {@code MfaStepRollbackRulesTest}
     * pins both.
     */
    @Transactional(noRollbackFor = {InvalidCredentialsException.class,
            MfaService.MfaException.class,
            AccountLockedException.class,
            MfaTokenService.InvalidMfaTokenException.class},
            rollbackFor = MfaTokenService.MfaTokenSpentException.class)
    public AuthResponseDTO completeLoginWithMfa(String mfaToken, String code, String deviceId,
                                                boolean rememberDevice, AuditContext auditContext) {
        requireMfaWired();
        // Verify refuses a token for a DEACTIVATED account (401 account_inactive)
        // and one whose `tv` claim no longer equals the live token_version (the
        // existing invalid-mfaToken 400) — so a deactivation, role change,
        // password reset or admin MFA reset since step 1 ends this challenge.
        MfaTokenService.Subject subject = mfaTokenService.verifySubject(mfaToken,
                MfaTokenService.Purpose.LOGIN_MFA);
        User user = userRepository.findById(subject.userId())
                .orElseThrow(InvalidCredentialsException::new);
        refuseWhileMfaLocked(user, auditContext);

        // A04/A07: MFA step-2 brute-force cap. The mfaToken is deliberately
        // reusable across FAILED retries (a mistyped code must NOT force a fresh
        // login) — it is spent only by a success, below — so the throttle lives
        // on the account via dedicated
        // mfa_failed_attempts / mfa_locked_until columns (V31) that the
        // password path does NOT reset — otherwise a password-holding attacker
        // could clear their strikes by re-authenticating. An active lockout
        // short-circuits BEFORE the code check (refuseWhileMfaLocked above), so
        // a fresh mfaToken can't reopen the window.
        if (!mfaService.verifyForLogin(user, code)) {
            Instant now = Instant.now();
            // One atomic statement (TIC-186), per account: concurrent wrong codes
            // can never both read the same count.
            LoginLockoutStore.Strike strike = loginLockouts().strike(user.getId(), LoginLockoutStore.MFA_STEP,
                    now, maxFailedLoginAttempts, Duration.ofMinutes(lockoutDurationMinutes));
            int attempts = strike.attempts();
            boolean justLocked = strike.justLocked();
            Instant lockedUntil = strike.lockedUntil();
            if (justLocked) {
                log.warn("MFA step locked userId={} attempts={} until={}",
                        user.getId(), attempts, lockedUntil);
                publishAccountLocked(user, lockedUntil);
            } else {
                log.info("Failed MFA attempt userId={} attempts={} threshold={}",
                        user.getId(), attempts, maxFailedLoginAttempts);
            }
            auditService.recordFailure(
                    AuditEventType.AUTH_LOGIN_FAILURE,
                    String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                    String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                    "mfa_code_invalid", java.util.Map.of("attempts", attempts), auditContext);
            sec(m -> { m.loginFailure("mfa_code_invalid"); m.mfaFailure(); });
            if (justLocked) {
                auditService.recordSuccess(
                        AuditEventType.AUTH_ACCOUNT_LOCKED,
                        null, AuditService.ACTOR_TYPE_SYSTEM,
                        String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                        java.util.Map.of(
                                "attempts", attempts,
                                "lockedUntil", lockedUntil.toString(),
                                "durationMinutes", lockoutDurationMinutes,
                                "step", "mfa"),
                        auditContext);
                sec(m -> m.accountLocked());
                // 423 so the FE renders the same lockout UX as a password
                // lockout; the @Transactional noRollbackFor keeps the save above
                // committed despite the throw.
                throw new AccountLockedException(lockedUntil);
            }
            throw new MfaService.MfaException("That code didn't match. Try the next one your app shows.");
        }
        // Correct code — SPEND the mfaToken before anything is minted.
        spendMfaToken(user, subject.tokenVersion());

        // Mint device trust ONLY when the user opted in AND we can scope it to a
        // device. The raw token is surfaced once on the response below; only its
        // hash is persisted. deviceTrustService is null in plain unit tests — no
        // trust is minted there (matches pre-feature behaviour).
        DeviceTrustService.TrustGrant trustGrant = null;
        if (rememberDevice && deviceId != null && !deviceId.isBlank() && deviceTrustService != null) {
            trustGrant = deviceTrustService.trustDevice(user, deviceId);
        }
        AuthResponseDTO response = finishMfaSignIn(user, deviceId, trustGrant != null, auditContext);
        if (trustGrant != null) {
            // Surface the RAW token once — the FE stores it and replays it via
            // X-Device-Trust-Token on future logins. We never persist the raw form.
            response.setDeviceTrustToken(trustGrant.rawToken());
            response.setDeviceTrustExpiresAt(trustGrant.trustedUntil());
        }
        return response;
    }

    /** What {@link #completeEnrollmentAndSignIn} hands back: the new session and the once-only backup codes. */
    public record EnrollmentSignIn(AuthResponseDTO session, List<String> backupCodes) {
    }

    /**
     * {@code POST /auth/mfa/enroll/complete}: confirm the first authenticator
     * code, enable 2FA, and sign in — as ONE transaction that spends the
     * ENROLLMENT mfaToken itself.
     *
     * <p>It used to be three separate steps in the controller: verify the
     * enrolment token, commit the enrolment (backup codes and all), then mint a
     * FRESH login mfaToken bound to whatever {@code token_version} the row held
     * by then and spend that. The token the client presented was never spent,
     * so two submits of it could both pass the first check and each end in a
     * session, and a bump landing between the steps (a role change, an admin
     * MFA reset, a password reset) was silently absorbed. Now:
     * <ol>
     *   <li>the enrolment token's own {@code tv} is compare-and-set FIRST, before
     *       any side effect — of two submits exactly one gets past it, and a
     *       bump since {@code /auth/login} fails it;</li>
     *   <li>then the enrolment runs in the same transaction; a wrong code rolls
     *       the spend back with it, so the same token works for the retry the
     *       error message invites;</li>
     *   <li>then the session is minted at the spent version.</li>
     * </ol>
     * Everything rolls back on any failure: a refusal enrols nothing, writes no
     * backup codes and mints nothing. (Unlike the login step there is no strike
     * counter here to preserve — the enrolment has never had one — and the only
     * write before the throw on a lockout is its audit row, which is written in
     * its own transaction.)
     */
    @Transactional
    public EnrollmentSignIn completeEnrollmentAndSignIn(String enrollmentMfaToken, String code, String deviceId,
                                                        AuditContext auditContext) {
        requireMfaWired();
        MfaTokenService.Subject subject = mfaTokenService.verifySubject(enrollmentMfaToken,
                MfaTokenService.Purpose.ENROLLMENT);
        User user = userRepository.findById(subject.userId())
                .orElseThrow(InvalidCredentialsException::new);
        // Same short-circuit the login step applies before minting — enrolment
        // always ended in that step until now, so an MFA-locked account was
        // already refused here.
        refuseWhileMfaLocked(user, auditContext);
        spendMfaToken(user, subject.tokenVersion());
        List<String> backupCodes = mfaService.completeEnrollment(user.getId(), code);
        return new EnrollmentSignIn(finishMfaSignIn(user, deviceId, false, auditContext), backupCodes);
    }

    private void requireMfaWired() {
        if (mfaPolicy == null || mfaTokenService == null || mfaService == null) {
            // Misconfigured / unit-test path — fail closed.
            throw new MfaService.MfaException("MFA is not available");
        }
    }

    /**
     * 423 while the account's MFA step is locked out; clears an elapsed lockout
     * so this attempt starts a fresh count.
     */
    private void refuseWhileMfaLocked(User user, AuditContext auditContext) {
        Instant now = Instant.now();
        Instant lockedUntil = loginLockouts().find(user.getId(), LoginLockoutStore.MFA_STEP)
                .filter(state -> state.lockedAt(now))
                .map(LoginLockoutStore.State::lockedUntil)
                .orElse(null);
        // A pre-V59 lock on the account still holds until it lapses.
        if (lockedUntil == null && user.getMfaLockedUntil() != null && user.getMfaLockedUntil().isAfter(now)) {
            lockedUntil = user.getMfaLockedUntil();
        }
        if (lockedUntil != null) {
            auditService.recordFailure(
                    AuditEventType.AUTH_LOGIN_REJECTED_LOCKED,
                    String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                    String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                    "mfa_locked",
                    java.util.Map.of("mfaLockedUntil", lockedUntil.toString(), "step", "mfa"),
                    auditContext);
            sec(m -> m.loginFailure("mfa_locked"));
            throw new AccountLockedException(lockedUntil);
        }
        // An elapsed lock needs nothing here: the next strike restarts the count.
    }

    /**
     * SPEND an mfaToken: bump token_version, but only if it is still the version
     * the token is bound to and the account is still active (one atomic
     * compare-and-set). Of two concurrent requests presenting the same token
     * exactly one gets past this; the other, and any later replay, finds the
     * version moved and gets the same invalid-mfaToken answer as a stale token.
     * The password step already ended every other session, so this bump costs
     * nothing else.
     */
    private void spendMfaToken(User user, long boundVersion) {
        if (!bumper().bumpIfCurrent(user, boundVersion)) {
            log.info("mfaToken already spent or superseded userId={}", user.getId());
            sec(m -> m.loginFailure("mfa_token_spent"));
            throw new MfaTokenService.MfaTokenSpentException();
        }
    }

    /** After a spent mfaToken: clear MFA strikes, audit the sign-in, mint. */
    private AuthResponseDTO finishMfaSignIn(User user, String deviceId, boolean deviceTrusted,
                                            AuditContext auditContext) {
        // Clear any accumulated MFA strikes / lockout so a later genuine typo
        // run starts fresh.
        loginLockouts().clear(user.getId(), LoginLockoutStore.MFA_STEP);
        auditService.recordSuccess(
                AuditEventType.AUTH_LOGIN_SUCCESS,
                String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                java.util.Map.of("mfa", true, "deviceTrusted", deviceTrusted),
                auditContext);
        return issueToken(user, deviceId);
    }

    /** The refusal once an account's password change is locked. Says how to go on without waiting. */
    public static final String PASSWORD_CHANGE_LOCKED_MESSAGE =
            "You entered the wrong current password too many times. Try again later, "
                    + "or use Forgot password on the sign-in page.";

    /**
     * Rotates the caller's password. Requires the existing (current) password
     * as a re-authentication step. Bumps {@code token_version} as part of the
     * same write so the current JWT (which may carry
     * {@code mustChangePassword: true}) is immediately rejected by every
     * service's JwtFilter — the user re-logs in with the new password to get
     * a fresh JWT without the must-change claim. The cross-service eviction is
     * intentional: it stops a leaked temp password from being used to call any
     * other endpoint after the rightful owner has rotated it.
     *
     * <p><b>Wrong current passwords are counted</b>, like the sign-in's: as many
     * tries as sign-in allows, then the change is refused (423) for the lockout
     * window and the owner is told ({@link #requireCurrentPassword}).
     *
     * <p><b>Not {@code @Transactional}.</b> Two password hashes run here, each tens
     * of milliseconds and 16 MB; inside one transaction they would hold a pooled
     * connection the whole time. Every read decides and closes on its own, the
     * hashes run with nothing open, and one short transaction makes the change
     * after locking the account and checking again what was read before them.
     */
    public void changePassword(String token, ChangePasswordRequestDTO request, AuditContext auditContext) {
        // FC-94: a refresh token is never an access token, here as in JwtFilter.
        if (token == null || token.isBlank() || !jwtUtil.isTokenValid(token)
                || jwtUtil.isRefreshToken(token)) {
            throw new PasswordChangeException("Invalid or expired token");
        }
        if (tokenRevocationService.isRevoked(token)) {
            throw new PasswordChangeException("Token revoked");
        }
        String subject = jwtUtil.extractEmail(token);
        if (subject == null || subject.isBlank()) {
            throw new PasswordChangeException("Token has no subject");
        }
        // JwtFilter skips /auth, so this handler's Bearer token has not been held
        // to the (token_version, active) gate every other endpoint applies: a
        // deactivated account's unexpired token (401 account_inactive), or one a
        // newer login / logout / role change ended (401 session_superseded),
        // must not change the password. Checked before the current password is,
        // so a refused session is not a password oracle either.
        long tokenVersion = jwtUtil.extractTokenVersion(token);
        tokenRevocationService.requireCurrentSession(subject, tokenVersion);
        User caller = findBySubject(subject)
                .orElseThrow(() -> new PasswordChangeException("User not found"));

        // The two values just typed, compared with each other: says nothing about
        // the stored password, so it is answered before a try is counted.
        if (request.getNewPassword().equals(request.getCurrentPassword())) {
            throw new PasswordChangeException("New password must differ from current password");
        }
        requireCurrentPassword(caller, request.getCurrentPassword(), auditContext);
        String newHash = passwordEncoder.encode(request.getNewPassword());
        TransactionPhases.runInTransaction(phaseTx,
                () -> replacePassword(caller, tokenVersion, newHash, token, auditContext));
    }

    private java.util.Optional<User> findBySubject(String subject) {
        return subject.contains("@")
                ? userRepository.findByEmail(subject)
                : userRepository.findByPhoneNumber(subject);
    }

    /**
     * Checks the current password, at most as many times as sign-in allows before
     * the change is locked for the lockout window.
     *
     * <p>Counted per ACCOUNT ({@link LoginLockoutStore#CHANGE_PASSWORD_STEP}),
     * never per address: whoever gets here already holds the session, and this
     * lock stops only the password change, so it keeps nobody from signing in.
     * Forgot-password lifts it.
     *
     * <p>Each try is counted BEFORE the password is compared. Counted afterwards,
     * requests sent together would all be compared before the first of them was
     * counted. The one that turns out right clears the count with the change.
     */
    private void requireCurrentPassword(User user, String currentPassword, AuditContext auditContext) {
        Instant now = Instant.now();
        LoginLockoutStore.State state =
                loginLockouts().find(user.getId(), LoginLockoutStore.CHANGE_PASSWORD_STEP).orElse(null);
        if (state != null && state.lockedAt(now)) {
            throw passwordChangeLocked(user, state.lockedUntil());
        }
        LoginLockoutStore.Strike strike = TransactionPhases.inTransaction(phaseTx,
                () -> loginLockouts().strike(user.getId(), LoginLockoutStore.CHANGE_PASSWORD_STEP, now,
                        maxFailedLoginAttempts, Duration.ofMinutes(lockoutDurationMinutes)));
        if (strike.attempts() > maxFailedLoginAttempts) {
            // Others took the last tries between the look and the count.
            throw passwordChangeLocked(user, strike.lockedUntil());
        }
        if (passwordEncoder.matches(currentPassword, user.getPassword())) {
            return;
        }
        boolean locked = strike.justLocked();
        log.warn("Password change refused — wrong current password userId={} attempts={} locked={}",
                user.getId(), strike.attempts(), locked);
        auditService.recordFailure(
                AuditEventType.AUTH_PASSWORD_CHANGE_FAILURE,
                String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                "wrong_current_password",
                java.util.Map.of("attempts", strike.attempts(), "locked", locked),
                auditContext);
        sec(com.innbucks.userservice.config.SecurityMetrics::passwordChangeWrongPassword);
        if (!locked) {
            throw new PasswordChangeException("Current password does not match");
        }
        // Once per lock: a locked change is refused above without another strike.
        publishSecurityAlert(user,
                com.innbucks.userservice.event.AccountSecurityAlertEvent.Type.PASSWORD_CHANGE_LOCKED);
        throw new AccountLockedException(strike.lockedUntil(), PASSWORD_CHANGE_LOCKED_MESSAGE);
    }

    private AccountLockedException passwordChangeLocked(User user, Instant lockedUntil) {
        log.warn("Password change refused — locked userId={} lockedUntil={}", user.getId(), lockedUntil);
        sec(com.innbucks.userservice.config.SecurityMetrics::passwordChangeLocked);
        return new AccountLockedException(lockedUntil, PASSWORD_CHANGE_LOCKED_MESSAGE);
    }

    /**
     * The change itself, in one transaction. {@code verified} was read before the
     * hashes ran, so the account is locked and checked again: a deactivation, a
     * newer session or another password that landed meanwhile wins.
     */
    private void replacePassword(User verified, long tokenVersion, String newHash, String token,
                                 AuditContext auditContext) {
        User user = userRepository.lockById(verified.getId())
                .orElseThrow(() -> new PasswordChangeException("User not found"));
        if (!user.isActive()) {
            throw new com.innbucks.userservice.exception.AccountInactiveException();
        }
        if (user.getTokenVersion() != tokenVersion) {
            throw new com.innbucks.userservice.exception.SessionSupersededException();
        }
        if (!java.util.Objects.equals(user.getPassword(), verified.getPassword())) {
            throw new PasswordChangeException("Current password does not match");
        }

        user.setPassword(newHash);
        user.setMustChangePassword(false);
        userRepository.save(user);
        // Bump the session epoch — every service's JwtFilter compares the
        // claim's tokenVersion against users.token_version and rejects on
        // mismatch, so this is the fleet-wide kill switch for the old JWT.
        // Atomic, and published to the shared Redis after commit so downstream
        // services enforce the kill switch too (not just user-service's JwtFilter).
        bumper().bump(user);

        // Force a re-login: defence-in-depth on top of the tokenVersion bump.
        //   1) Denylist the exact access token used for THIS call so the very
        //      next request is rejected at the first filter check (not the
        //      version-mismatch check) and on the gateway too.
        //   2) Revoke every refresh-token family for this user so a stolen /
        //      cached refresh can't silently mint a fresh access token under
        //      the new password.
        tokenRevocationService.revoke(token);
        refreshTokenRepository.revokeAllForUser(user.getId(), Instant.now());
        // Security hygiene: a password change must not leave a standing 2FA
        // bypass behind. Clear "remember this device" trust on every device so
        // the next login from any of them is challenged afresh. Null only in a
        // plain unit test without a Spring context.
        if (deviceTrustService != null) {
            deviceTrustService.clearTrustForUser(user.getId());
        }
        loginLockouts().clear(user.getId(), LoginLockoutStore.CHANGE_PASSWORD_STEP);
        log.info("Password changed userId={}", user.getId());
        auditService.recordSuccess(
                AuditEventType.AUTH_PASSWORD_CHANGED,
                String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                null, auditContext);
        sec(com.innbucks.userservice.config.SecurityMetrics::passwordChanged);
        // Security alert (email + SMS): a password change is a takeover tripwire.
        publishSecurityAlert(user, com.innbucks.userservice.event.AccountSecurityAlertEvent.Type.PASSWORD_CHANGED);
    }

    /**
     * Logout session teardown (OWASP A07). The controller already denylists the
     * exact access token, but that denylist is only consulted in user-service and
     * — critically — does NOT touch refresh tokens. Without this, a refresh token
     * captured/cached before logout stays valid for its full 7-day TTL and can
     * mint fresh access tokens via {@code /auth/refresh} after the user "logged
     * out". Here we:
     *   1) bump {@code token_version} and publish it to shared Redis so every
     *      service's JwtFilter rejects the just-logged-out access token
     *      immediately (not just after its 15-min TTL), and
     *   2) revoke every refresh-token family for the user so none can be
     *      exchanged for a new access token.
     *
     * <p><b>Only for a token whose own session is still going</b>
     * ({@link #speaksForALiveSession}). A token keeps its valid signature after its
     * session has ended (an access token for up to 15 minutes, a refresh token for
     * up to 7 days), and it must not end sessions started since.
     *
     * <p>Device-trust ("remember this device") is deliberately left intact — it
     * is designed to survive logout so the next login on that device can still
     * skip the MFA challenge; a password change / MFA-disable is what clears it.
     *
     * <p>Best-effort and idempotent: an unresolvable subject is a no-op so a
     * repeat logout (or a logout with a token that's about to expire) still
     * returns 200.
     */
    @Transactional
    public void revokeSessionOnLogout(String token) {
        String subject = jwtUtil.extractEmail(token);
        if (subject == null || subject.isBlank()) {
            return;
        }
        User user = findBySubject(subject).orElse(null);
        if (user == null) {
            return;
        }
        Instant now = Instant.now();
        if (!speaksForALiveSession(token, user, now)) {
            log.info("Logout with a token whose session had already ended — nothing else changed userId={}",
                    user.getId());
            return;
        }
        bumper().bump(user);
        int revoked = refreshTokenRepository.revokeAllForUser(user.getId(), now);
        log.info("Logout revoked session userId={} newTokenVersion={} revokedRefreshTokens={}",
                user.getId(), user.getTokenVersion(), revoked);
    }

    /**
     * Whether the session {@code token} belongs to is still going, so that signing
     * out with it ends the account's sessions.
     *
     * <ul>
     *   <li><b>A refresh token:</b> while ANY token of its chain is live, not only
     *       itself. One that was already renewed still speaks for its session: it
     *       may be the owner signing out of a session somebody else renewed. Once
     *       the whole chain has ended (a sign-out, a newer sign-in, expiry) it ends
     *       nothing.</li>
     *   <li><b>An access token:</b> while it carries the account's current version;
     *       or while a chain that already existed when it was issued is live, because
     *       a role change ends access tokens and leaves the refresh tokens alone. A
     *       token from before a newer sign-in finds no such chain: that sign-in
     *       ended them all.</li>
     * </ul>
     */
    private boolean speaksForALiveSession(String token, User user, Instant now) {
        if (jwtUtil.isRefreshToken(token)) {
            return refreshTokenRepository.findByTokenHash(RefreshTokenService.sha256(token))
                    .map(row -> refreshTokenRepository.isFamilyLive(row.getFamilyId(), now))
                    .orElse(false);
        }
        if (user.isActive() && jwtUtil.extractTokenVersion(token) == user.getTokenVersion()) {
            return true;
        }
        java.util.Date issuedAt = jwtUtil.parseClaims(token).getIssuedAt();
        // iat is cut to the second and the sign-in's refresh row is written just
        // before it, so that row can carry a later part of the same second.
        return issuedAt != null && refreshTokenRepository.hasLiveFamilyStartedBefore(
                user.getId(), issuedAt.toInstant().plusSeconds(1), now);
    }

    /**
     * Rotates the supplied refresh token: consumes it, mints a brand-new
     * refresh token in the same family, and returns a fresh access token
     * with the latest user claims. Replay of an already-rotated refresh
     * token is treated as theft and revokes the entire family.
     *
     * <p>The {@code deviceId} is the raw {@code X-Device-Id} header from
     * the caller. If the original refresh-token row was issued with a
     * device hash, this rotate request MUST present the same device id —
     * mismatch is treated as token theft (family revoked).
     */
    public AuthResponseDTO refresh(String refreshToken, String deviceId, AuditContext auditContext) {
        // Best-effort subject extraction for audit attribution. The
        // RefreshTokenService validates the token's signature again
        // before doing anything; we just want a name to hang the audit
        // row off if something goes wrong. Garbage tokens get a null
        // subject — the row still lands, just with actor_id=null.
        String subject = safeRefreshSubject(refreshToken);
        try {
            RefreshTokenService.Rotation rotation = refreshTokenService.rotate(refreshToken, deviceId);
            // Re-apply the MFA policy to the LIVE role set before minting. A
            // refresh is the one mint site that can hand out authority the
            // session never held: rotate() re-reads the user, so a role granted
            // since login rides the new access token. Refuse when the current
            // roles mandate a second factor the account hasn't enrolled — the
            // user must do a full login, which routes them to enrolment.
            // mfaPolicy is null only in plain unit tests (no Spring), matching
            // the login gate's convention.
            //
            // A PHONE-PROOF family is exempt, for the same reason its login is:
            // buildResponse narrows it to CUSTOMER and withholds every scope
            // claim, so this rotation cannot mint the authority the guard
            // exists to protect. Applying it anyway refused the super-app
            // session of any customer whose account ALSO holds staff authority
            // — a dual-role merchant admin not yet enrolled, or (since V39) a
            // customer added to an organization as STAFF — and the super app
            // has no enrolment flow to send them to.
            User rotated = rotation.user();
            refuseInvitePendingRefresh(rotated);
            if (mfaPolicy != null
                    && !rotation.phoneProof()
                    && mfaPolicy.required(rotated, com.innbucks.userservice.security.AuthChannel.WEB)
                    && (!rotated.isMfaEnabled() || rotated.getMfaSecret() == null)) {
                log.warn("Refresh refused — role set mandates MFA but none enrolled userId={} roles={}",
                        rotated.getId(), rotated.getRoles());
                auditService.recordFailure(
                        AuditEventType.AUTH_REFRESH_MFA_REQUIRED,
                        String.valueOf(rotated.getId()), AuditService.ACTOR_TYPE_USER,
                        String.valueOf(rotated.getId()), AuditService.TARGET_TYPE_USER,
                        "mfa_enrollment_required",
                        java.util.Map.of("roles", String.valueOf(rotated.getRoles())),
                        auditContext);
                throw new MfaEnrollmentRequiredException();
            }
            // rotation.phoneProof() carries the scope decided when this family
            // was born. Re-deriving it from `rotated` is impossible by
            // construction — the live user's roles are exactly what a phone
            // proof declines to trust — which is why it rides the refresh row.
            // rotation.gateOnly() likewise (V57): a gate sign-in's family stays
            // GATE_SCANNER-only for its whole life.
            AuthResponseDTO response =
                    buildResponse(rotated, rotation.refreshToken(), rotation.phoneProof(),
                            rotation.organizationId(), rotation.gateOnly());
            log.info("Token refreshed subject={} roles={} tier={} verified={}",
                    rotation.user().getEmail() != null ? rotation.user().getEmail() : rotation.user().getPhoneNumber(),
                    response.getRoles(), response.getTier(), response.getVerified());
            auditService.recordSuccess(
                    AuditEventType.AUTH_REFRESH_SUCCESS,
                    String.valueOf(rotation.user().getId()), AuditService.ACTOR_TYPE_USER,
                    String.valueOf(rotation.user().getId()), AuditService.TARGET_TYPE_USER,
                    java.util.Map.of("hasDeviceId", deviceId != null && !deviceId.isBlank()),
                    auditContext);
            return response;
        } catch (RefreshTokenService.ReuseDetectedException ex) {
            // RefreshTokenService throws the same exception class for
            // both the "token already rotated" replay case AND the
            // "device-id mismatch" case. Both are equally serious
            // (family revoked, customer + attacker forced to relogin)
            // so we audit them under the same broader event type.
            // Operators tail the WARN log line in RefreshTokenService
            // to distinguish "replay" from "device-mismatch" today.
            auditService.recordFailure(
                    AuditEventType.AUTH_REFRESH_REUSE_DETECTED,
                    subject, AuditService.ACTOR_TYPE_USER,
                    subject, AuditService.TARGET_TYPE_USER,
                    "refresh_token_reuse_or_device_mismatch",
                    java.util.Map.of("hasDeviceId", deviceId != null && !deviceId.isBlank()),
                    auditContext);
            sec(m -> m.tokenReuse());
            throw ex;
        } catch (com.innbucks.userservice.exception.AccountInactiveException ex) {
            recordInactiveRefresh(subject, false, auditContext);
            throw ex;
        } catch (com.innbucks.userservice.exception.StaffInvitePendingException ex) {
            recordInvitePendingRefresh(subject, false, auditContext);
            throw ex;
        }
    }

    /**
     * Audit row for a refresh or organization switch refused because the
     * account is deactivated (RefreshTokenService has already revoked its
     * families). A distinct event from reuse, so deactivated users' clients
     * retrying a refresh never read as token theft.
     */
    private void recordInactiveRefresh(String subject, boolean organizationSwitch, AuditContext auditContext) {
        auditService.recordFailure(
                AuditEventType.AUTH_REFRESH_ACCOUNT_INACTIVE,
                subject, AuditService.ACTOR_TYPE_USER,
                subject, AuditService.TARGET_TYPE_USER,
                "account_inactive",
                java.util.Map.of("organizationSwitch", organizationSwitch),
                auditContext);
        sec(m -> m.loginFailure("account_inactive"));
    }

    /**
     * Moves the session into {@code organizationId} (V39): a rotation, like
     * {@link #refresh}, whose successor acts for the chosen organization.
     *
     * <p>The person must belong to it and it must be ACTIVE — checked inside the
     * rotation before anything is consumed, so a refusal leaves the presented
     * refresh token working. Everything else is refresh's contract verbatim:
     * device binding, replay detection, and the MFA guard, because a switch can
     * hand out authority exactly as a refresh can.
     */
    public AuthResponseDTO switchOrganization(String refreshToken, String deviceId, UUID organizationId,
                                              AuditContext auditContext) {
        String subject = safeRefreshSubject(refreshToken);
        try {
            RefreshTokenService.Rotation rotation =
                    refreshTokenService.rotateInto(refreshToken, deviceId, organizationId);
            User rotated = rotation.user();
            refuseInvitePendingRefresh(rotated);
            if (mfaPolicy != null
                    && mfaPolicy.required(rotated, com.innbucks.userservice.security.AuthChannel.WEB)
                    && (!rotated.isMfaEnabled() || rotated.getMfaSecret() == null)) {
                log.warn("Organization switch refused — role set mandates MFA but none enrolled userId={}",
                        rotated.getId());
                auditService.recordFailure(
                        AuditEventType.AUTH_REFRESH_MFA_REQUIRED,
                        String.valueOf(rotated.getId()), AuditService.ACTOR_TYPE_USER,
                        String.valueOf(rotated.getId()), AuditService.TARGET_TYPE_USER,
                        "mfa_enrollment_required",
                        java.util.Map.of("organizationSwitch", true),
                        auditContext);
                throw new MfaEnrollmentRequiredException();
            }
            AuthResponseDTO response = buildResponse(rotated, rotation.refreshToken(),
                    rotation.phoneProof(), rotation.organizationId(), rotation.gateOnly());
            log.info("Organization context switched userId={} organizationId={}",
                    rotated.getId(), rotation.organizationId());
            auditService.recordSuccess(
                    AuditEventType.AUTH_REFRESH_SUCCESS,
                    String.valueOf(rotated.getId()), AuditService.ACTOR_TYPE_USER,
                    String.valueOf(rotated.getId()), AuditService.TARGET_TYPE_USER,
                    java.util.Map.of("organizationSwitch", true,
                            "organizationId", String.valueOf(rotation.organizationId())),
                    auditContext);
            return response;
        } catch (RefreshTokenService.ReuseDetectedException ex) {
            auditService.recordFailure(
                    AuditEventType.AUTH_REFRESH_REUSE_DETECTED,
                    subject, AuditService.ACTOR_TYPE_USER,
                    subject, AuditService.TARGET_TYPE_USER,
                    "refresh_token_reuse_or_device_mismatch",
                    java.util.Map.of("organizationSwitch", true),
                    auditContext);
            sec(m -> m.tokenReuse());
            throw ex;
        } catch (com.innbucks.userservice.exception.AccountInactiveException ex) {
            recordInactiveRefresh(subject, true, auditContext);
            throw ex;
        } catch (com.innbucks.userservice.exception.StaffInvitePendingException ex) {
            recordInvitePendingRefresh(subject, true, auditContext);
            throw ex;
        }
    }

    /**
     * A refresh (or organization switch) for an account whose staff invite is
     * pending (V44). The authoritative check is inside the rotation
     * ({@code RefreshTokenService}), ahead of replay detection and in its own
     * writable transaction, where it also revokes every family; this one only
     * makes sure no later check (the MFA guard below it) answers first where no
     * rotation guard is wired. It writes NOTHING: this method runs outside any
     * transaction, where a {@code @Modifying} revoke fails and the client would
     * get a generic 400 instead of 401 {@code staff_invite_pending}.
     */
    private void refuseInvitePendingRefresh(User rotated) {
        if (staffEligibility == null || !staffEligibility.isInvitePending(rotated)) return;
        log.warn("Refresh refused — staff invite pending userId={}", rotated.getId());
        throw new com.innbucks.userservice.exception.StaffInvitePendingException();
    }

    /**
     * Audit row for a refresh or organization switch refused because the
     * account is an INVITED staff account (V44). Raised by the rotation itself
     * (ahead of replay detection, revoking every family), by
     * {@link #refuseInvitePendingRefresh}, or by the mint.
     */
    private void recordInvitePendingRefresh(String subject, boolean organizationSwitch, AuditContext auditContext) {
        auditService.recordFailure(
                AuditEventType.AUTH_REFRESH_ACCOUNT_INACTIVE,
                subject, AuditService.ACTOR_TYPE_USER,
                subject, AuditService.TARGET_TYPE_USER,
                "staff_invite_pending",
                java.util.Map.of("organizationSwitch", organizationSwitch),
                auditContext);
        sec(m -> m.loginFailure("staff_invite_pending"));
    }

    private String safeRefreshSubject(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            return jwtUtil.extractEmail(token);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Mints a full session (access token + a fresh refresh family) for a user
     * that some OTHER path has already authenticated. Public for
     * {@link FederatedLoginService}, which proves the customer via a
     * middleware-signed assertion and must then hand out exactly the token a
     * password login would — same claims, same refresh semantics, same
     * revocation — rather than a second token shape.
     */
    public AuthResponseDTO issueToken(User user, String deviceId) {
        refuseSupportPortalAgentMint(user);
        String refreshToken = refreshTokenService.issueNewFamily(user, deviceId);
        // The organization the new session starts in: the person's only one, or
        // none when they have several and must choose. issueNewFamily recorded
        // the same answer on the refresh row — same function, same data, same
        // transaction — and the next refresh re-validates it either way.
        UUID organizationId = organizationService == null
                ? null : organizationService.defaultOrganizationFor(user);
        AuthResponseDTO response = buildResponse(user, refreshToken, false, organizationId);
        // Every path through here is a sign-in that ends in a session — a
        // password login without a second factor, a trusted-device skip, a 2FA
        // verify, enrolment-complete — never the password step before the
        // second factor, and never a refresh (which does not come here). Stamped
        // only once the mint has succeeded, so a refused mint is no "sign-in".
        stampLastSignIn(user);
        return response;
    }

    /**
     * The mint for a PHONE PROOF — today, {@code POST /auth/exchange}.
     *
     * <p>Identical to {@link #issueToken} in every respect that a consumer can
     * observe: same token shape, same claims, same refresh family, same
     * tokenVersion revocation. Nothing downstream needs to learn a new format,
     * which is the rule this endpoint has always followed. The one difference is
     * the CONTENT of the roles claim, narrowed to {@code CUSTOMER}.
     *
     * <p><b>Why narrowing is the whole point.</b> A merchant admin may legitimately
     * shop on the super app with the same phone number they run their shop on —
     * that is an ordinary thing for a shopkeeper to do, and it is the case this
     * exists to serve. But the assertion proves one fact: whoever holds that
     * number authenticated at the middleware. It does not prove they are the
     * merchant admin, and it never passed the MFA challenge
     * {@code MfaPolicy.required} demands of one on the password path. Handing
     * back the account's full role set would let phone possession alone reach
     * every merchant surface in the fleet — marketplace's payout destination
     * among them, which is where a seller's money is sent.
     *
     * <p>So the split follows the surfaces the fleet already has: the super app
     * is the customer surface and this mint serves it; the admin portal is the
     * merchant surface and it stays behind password + MFA. A dual-role account
     * uses both, with the same number, and neither is degraded.
     *
     * <p>The scope is recorded on the refresh family rather than inferred later,
     * because {@code refresh} re-reads the live user — see the migration note on
     * {@code refresh_tokens.phone_proof}.
     */
    public AuthResponseDTO issuePhoneProofToken(User user, String deviceId) {
        refuseSupportPortalAgentMint(user);
        String refreshToken = refreshTokenService.issueNewFamily(user, deviceId, true);
        return buildResponse(user, refreshToken, true, null);
    }

    /**
     * The Organizer app's gate sign-in ({@code POST /auth/gate/sign-in}): an SMS
     * code proved the phone, and that is all it proved. The session carries ONLY
     * the {@code GATE_SCANNER} role, with no permissions, no services and no
     * scope claims, whatever the account holds; booking-service and
     * event-service confine that role to the gate endpoints, and this service's
     * JwtFilter refuses it. The scope rides the refresh family (V57), so
     * {@code /auth/refresh} keeps it.
     */
    public AuthResponseDTO issueGateScannerToken(User user, String deviceId) {
        refuseSupportPortalAgentMint(user);
        String refreshToken = refreshTokenService.issueGateFamily(user, deviceId);
        return buildResponse(user, refreshToken, true, null, true);
    }

    /**
     * {@code users.last_sign_in_at} (V44), by a targeted UPDATE so the sign-in
     * never writes a stale snapshot of any other column back; the entity is
     * updated in memory too.
     *
     * <p>Part of the sign-in's own transaction, NOT best-effort: a failure fails
     * the sign-in like any other write in it. It cannot be split into a
     * {@code REQUIRES_NEW} to make it best-effort — every path here has already
     * bumped {@code token_version} on this same row (the password step's
     * {@code bumpIfActive}, the second factor's {@code bumpIfCurrent}), so the
     * caller holds the row lock and a second transaction updating the row would
     * wait on its own caller forever.
     */
    private void stampLastSignIn(User user) {
        if (user == null || user.getId() == null) return;
        java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
        userRepository.stampLastSignIn(user.getId(), now);
        user.setLastSignInAt(now);
    }

    private AuthResponseDTO buildResponse(User user, String refreshToken) {
        return buildResponse(user, refreshToken, false, null);
    }

    /**
     * @param phoneProof when true, the session was authenticated by a phone
     *                   proof, so the roles claim is narrowed to {@code CUSTOMER}
     *                   and the merchant/shop scope claims are withheld. See
     *                   {@link #issuePhoneProofToken}.
     */
    private AuthResponseDTO buildResponse(User user, String refreshToken, boolean phoneProof,
                                          UUID organizationId) {
        return buildResponse(user, refreshToken, phoneProof, organizationId, false);
    }

    /**
     * @param gateOnly when true (a gate sign-in's family, V57), the session
     *                 carries only {@code GATE_SCANNER}: no permissions, no
     *                 services and no scope claims. Always also phone-proof.
     */
    private AuthResponseDTO buildResponse(User user, String refreshToken, boolean phoneProof,
                                          UUID organizationId, boolean gateOnly) {
        // A gate session is a phone proof and then narrower still.
        phoneProof = phoneProof || gateOnly;
        // The mint chokepoint: every login, MFA verify, enrolment, exchange,
        // refresh and organization switch ends here, so this is the one check
        // that no path can forget. A deactivated account is never handed a
        // session. Each path also refuses earlier, with its own answer — this is
        // the backstop for any path that doesn't (or a future one).
        if (!user.isActive()) {
            log.warn("Mint refused — account is deactivated userId={}", user.getId());
            throw new com.innbucks.userservice.exception.AccountInactiveException();
        }
        // A bank support-portal agent never gets a session here (FC-85): its only
        // sign-in is POST /auth/support-portal/token, which mints its own 15-minute
        // token with no refresh family. The backstop for any path (an MFA step, an
        // enrolment, a refresh) that did not refuse it earlier.
        refuseSupportPortalAgentMint(user);
        // A staff account whose invite is pending never gets a session (V44):
        // the backstop for any path that did not refuse it earlier.
        boolean profiled = false;
        if (staffEligibility != null) {
            java.util.Optional<StaffProfile> staffProfile = staffEligibility.profileOf(user);
            if (staffProfile.isPresent() && staffProfile.get().isInvitePending()) {
                log.warn("Mint refused — staff invite pending userId={}", user.getId());
                throw new com.innbucks.userservice.exception.StaffInvitePendingException();
            }
            profiled = staffProfile.isPresent();
        }
        // The JWT subject: the email, else the phone. An account with neither
        // cannot be issued a session — refused rather than minting a subjectless
        // token that every filter would then reject as invalid.
        String subject = user.getEmail() != null ? user.getEmail() : user.getPhoneNumber();
        if (subject == null || subject.isBlank()) {
            log.error("Mint refused — account has no email and no phone userId={}", user.getId());
            throw new InvalidCredentialsException();
        }

        int tier;
        boolean verified;
        // Display names ride in the JWT only for tier-2+ CUSTOMERS (tier-1 names
        // are placeholders like "Customer Pending" set by OtpService at signup).
        // Staff roles never carry names — JwtUtil enforces this independently.
        String firstName = null;
        String middleName = null;
        String lastName = null;
        if (gateOnly) {
            // A gate session reads no profile and carries no names: it is a
            // phone that may scan, nothing more.
            tier = 1;
            verified = false;
        } else if (user.hasRole(User.Role.CUSTOMER)) {
            CustomerProfile profile = customerProfileRepository.findByUserId(user.getId())
                    .orElseThrow(() -> new RuntimeException("Customer profile missing"));
            tier = profile.getRegistrationTier();
            verified = profile.isVerified();
            if (tier >= 2) {
                firstName = user.getFirstName();
                middleName = user.getMiddleName();
                lastName = user.getLastName();
            }
        } else {
            tier = 4;
            verified = true;
        }

        // A phone proof authenticates a CUSTOMER and nothing more, whatever else
        // the account holds. Narrowed HERE, at the single mint site every login
        // and every refresh funnels through, so there is no second path that
        // could forget — and so the account itself is untouched: the same person
        // still signs in to the admin portal with a password and gets their full
        // role set there.
        List<String> roleNames = gateOnly
                ? List.of(GATE_SCANNER_ROLE)
                : phoneProof
                ? List.of(User.Role.CUSTOMER.name())
                : roleNames(user.getRoles());
        // A suspended service's role is not minted (V53). Before every claim
        // below that keys on a role, so the organizer and shop claims go with it.
        if (!phoneProof && serviceSuspensionFilter != null) {
            roleNames = serviceSuspensionFilter.withholdSuspended(user, roleNames);
        }
        List<String> bundles = user.getDefaultServices() == null
                ? List.of() : new ArrayList<>(user.getDefaultServices());

        // SUPER_ADMIN is granted access to every microservice across every bundle, even if their
        // stored bundle list happens to be empty. Otherwise, expand the picked bundles to their
        // backing microservices for the JWT services claim.
        Set<String> microservices = gateOnly
                ? Set.of()
                : user.hasRole(User.Role.SUPER_ADMIN) && !phoneProof
                ? Services.expandToMicroservices(Services.ALL_BUNDLES)
                : Services.expandToMicroservices(bundles);

        // Shop staff carry both shopId and merchantId stamped on their User row by
        // ShopStaffService at creation time — no lookup required. A MERCHANT_ADMIN
        // gets NO merchantId claim: a business is scoped by its organization
        // (orgId, below), and loyalty and marketplace both read that instead.
        // The claim used to be resolved here by asking loyalty-service for the
        // merchants bound to the admin's email, which made every merchant-admin
        // login depend on loyalty and refused anyone who ran two merchants.
        // Withheld entirely on a phone proof. These are SCOPE claims — they say
        // which merchant's or shop's money and inventory the caller speaks for —
        // and loyalty reads them as authoritative for shop staff. Leaving them
        // on a token whose roles no longer include the staff role would be the
        // worst of both: a claim naming authority the roles do not grant,
        // waiting for the first consumer that trusts the claim alone.
        java.util.UUID loyaltyMerchantId = null;
        java.util.UUID loyaltyShopId = null;
        if (!phoneProof) {
            // The MINTED roles, not the account's: a suspended merchant's cashier
            // (V53) gets neither the role nor the scope.
            if (roleNames.contains(User.Role.SHOP_ADMIN.name()) || roleNames.contains(User.Role.SHOP_USER.name())) {
                loyaltyShopId = user.getLoyaltyShopId();
                loyaltyMerchantId = user.getLoyaltyMerchantId();
            }
        }

        String country = user.getCountry();
        if ((country == null || country.isBlank()) && user.hasRole(User.Role.SUPER_ADMIN)) {
            country = DEFAULT_SUPER_ADMIN_COUNTRY;
        }

        // Stable cross-service caller identifier + organizer-scoping claim.
        // organizerUuid resolves to:
        //   - EVENT_ORGANIZER : their own user_uuid
        //   - everyone else   : null (no organizer scoping applies)
        // (Team members, which carried their parent organizer's uuid here, were
        // retired by V55: gate staff are super-app scanners, authorized live by
        // event-service, never by a claim.)
        // Booking-service uses this to authorize ticket scans without a
        // per-request lookup back into user-service.
        // Also a scope claim, so also withheld on a phone proof: it authorizes
        // ticket scans in booking-service without a lookup, which is organiser
        // authority and not something phone possession establishes.
        UUID organizerUuid;
        if (phoneProof) {
            organizerUuid = null;
        } else if (roleNames.contains(User.Role.EVENT_ORGANIZER.name())) {
            // The minted role (V53): withheld while the owner's ticketing is suspended.
            organizerUuid = user.getUserUuid();
        } else {
            organizerUuid = null;
        }

        // Expand the account's roles into the flat permission set the token
        // carries (V35). Resolved here, at the single mint site, so a permission
        // change reaches a holder on their next login or refresh — the same
        // latency the roles claim has always had, and bumping tokenVersion is
        // the same lever for forcing it sooner.
        List<String> permissions = permissionResolver == null || gateOnly
                ? List.of()
                : new ArrayList<>(permissionResolver.resolve(roleNames));

        // The mint-time eligibility filter (V44): a holder of staff authority
        // who is not staff-eligible is counted (watch) or has the PLATFORM codes
        // and NAMED staff roles withheld (enforce). Whatever wrote the grant.
        if (staffMintFilter != null && !gateOnly) {
            StaffMintFilter.Minted minted = staffMintFilter.apply(user, roleNames, permissions);
            roleNames = minted.roles();
            permissions = new ArrayList<>(minted.permissions());
        }

        // Organization scope (V39): the business this session acts for. Withheld
        // on a phone proof for the same reason as merchantId / shopId / organizerUuid
        // above — it is authority phone possession does not establish.
        com.innbucks.userservice.security.OrgScope orgScope = null;
        boolean organizationSelectionRequired = false;
        // Never for a staff account (V44), whatever organization_members holds:
        // a support agent is never also a merchant or a seller. The backstop for
        // any membership writer the staff rules missed.
        if (!phoneProof && !profiled && organizationService != null) {
            orgScope = organizationService.scopeFor(user, organizationId).orElse(null);
            organizationSelectionRequired = organizationService.selectionRequired(user,
                    orgScope == null ? null : orgScope.orgId());
        }

        String newToken = jwtUtil.generateToken(subject, roleNames, permissions,
                new ArrayList<>(microservices),
                tier, verified, user.getPhoneNumber(), loyaltyMerchantId, loyaltyShopId,
                firstName, middleName, lastName, user.getTokenVersion(), country,
                // Never on a gate session: booking-service refuses any token
                // carrying it before the scan runs, and a gate session has no
                // password screen to send anyone to.
                user.getUserUuid(), organizerUuid, user.isMustChangePassword() && !gateOnly, orgScope,
                // The account's home cell, not its phone prefix: shop staff may
                // hold any number (a South African till operator lives here).
                user.getHomeCountry(),
                // FC-90: marks a phone-only session, refused on the business surfaces.
                phoneProof);

        return AuthResponseDTO.builder()
                .token(newToken)
                .refreshToken(refreshToken)
                // A gate session's screen needs no email, and the account's may
                // be a business owner's portal address.
                .email(gateOnly ? null : user.getEmail())
                .roles(roleNames)
                // The list exactly as minted into the token's perms claim, so a
                // client gates its menus without decoding the JWT.
                .permissions(List.copyOf(permissions))
                .defaultServices(gateOnly ? List.of() : bundles)
                .mfaRequired(false)
                .mustChangePassword(user.isMustChangePassword() && !gateOnly)
                .tier(tier)
                .verified(verified)
                .organizationId(orgScope == null ? null : orgScope.orgId())
                .organizationRole(orgScope == null ? null : orgScope.orgRole())
                .organizationProducts(orgScope == null ? null : orgScope.products())
                .organizationSelectionRequired(organizationSelectionRequired ? Boolean.TRUE : null)
                .build();
    }

    private java.util.Optional<User> resolveUser(LoginRequestDTO request) {
        String identifier = request.getIdentifier();
        if (identifier == null || identifier.isBlank()) {
            return java.util.Optional.empty();
        }
        String trimmed = identifier.trim();
        if (trimmed.contains("@")) {
            return userRepository.findByEmail(trimmed);
        }
        // Login-by-phone: normalise to the same E.164 form registration stored,
        // so a customer typing 0772..., 772... or +263772... all resolve to
        // their one account. Best-effort — an unparseable value falls through
        // raw and simply won't match (invalid credentials).
        String phone = MsisdnValidator.normalizeToE164(trimmed, deploymentCountry).orElse(trimmed);
        return userRepository.findByPhoneNumber(phone);
    }

    private Set<String> parseBundles(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Please select at least one service to register for.");
        }
        Set<String> parsed = new LinkedHashSet<>();
        for (String b : raw) {
            if (b == null || b.isBlank()) {
                throw new RuntimeException("defaultServices values must be non-blank");
            }
            String normalised = b.trim().toLowerCase(Locale.ROOT);
            if (!Services.isKnownBundle(normalised)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "We don't recognise the service '" + b
                                + "'. Available services: " + Services.ALL_BUNDLES + ".");
            }
            parsed.add(normalised);
        }
        return parsed;
    }

    /**
     * The account's role names for the JWT claim and the auth response. Since
     * V35 {@code User.roles} already holds names, so this is now just a
     * null-tolerant copy — kept as a named method because both call sites read
     * better for it and it is the one place to change if the claim shape ever
     * needs filtering.
     */
    private List<String> roleNames(Set<String> roles) {
        if (roles == null) return List.of();
        return List.copyOf(roles);
    }
}
