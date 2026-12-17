package com.innbucks.userservice.service;

import com.innbucks.userservice.cells.CellAffinityChecker;
import com.innbucks.userservice.dto.AuthResponseDTO;
import com.innbucks.userservice.entity.CustomerProfile;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.FederationAssertionVerifier;
import com.innbucks.userservice.security.FederationAssertionVerifier.AssertionInvalidException;
import com.innbucks.userservice.security.FederationAssertionVerifier.VerifiedAssertion;
import com.innbucks.userservice.util.MsisdnCountryResolver;
import com.innbucks.userservice.util.MsisdnMasking;
import com.innbucks.userservice.util.MsisdnValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Federated customer login: trades a middleware-signed assertion for a fleet
 * CUSTOMER session ({@code POST /auth/exchange}).
 *
 * <h2>Why this exists</h2>
 * The super app's customers sign in at the InnBucks middleware, not here, and
 * the middleware's own {@code accessToken} is something this fleet can neither
 * verify (no key) nor introspect (no endpoint — measured, see InnRewards V42).
 * Every buyer-side marketplace endpoint, and everything else gated on
 * {@code hasRole('CUSTOMER')}, needs a fleet JWT. So the middleware asserts the
 * identity in a form we CAN verify — a short-lived RS256 assertion whose
 * {@code sub} is the phone — and this service issues our own session from it.
 * Merchants and admins are untouched: they still log in here with a password
 * through the admin portal.
 *
 * <h2>What it guarantees</h2>
 * <ul>
 *   <li><b>Only ever a CUSTOMER — enforced twice, because the guard alone was
 *       not enough.</b> A phone belonging to an account with NO customer role is
 *       refused outright ({@code not_a_customer}): there is no customer identity
 *       there to issue. But a merchant admin may legitimately shop on the super
 *       app with the very number they run their shop on, so that account holds
 *       BOTH roles and passes the guard — and the mint used to hand back every
 *       role it found, including the staff one, with its merchant scope claim
 *       attached. Phone possession alone then reached every merchant surface in
 *       the fleet, never having passed the MFA challenge
 *       {@code MfaPolicy.required} demands of a system user on the password
 *       path. So the session is now SCOPED at the mint
 *       ({@link AuthService#issuePhoneProofToken}): roles are narrowed to
 *       {@code CUSTOMER} and the merchant/shop/organizer scope claims are
 *       withheld, whatever the account holds. The guard stays as the other half
 *       — scoping answers "how much authority", the guard answers "is there a
 *       customer here at all".</li>
 *   <li><b>One use per assertion.</b> The {@code jti} is burned in Redis for the
 *       assertion's remaining lifetime (plus skew) BEFORE any account work. A
 *       captured assertion is worth at most one login, and only until it
 *       expires. If the guard cannot be consulted the login is refused — a
 *       session that could not be replay-checked is not issued.</li>
 *   <li><b>The token is a login token</b> — the same shape, not a new one. It comes out of
 *       {@link AuthService#issuePhoneProofToken}, which runs the same
 *       {@code buildResponse} every password login and refresh goes through, so
 *       it carries the same claims (roles, userUuid, phoneNumber, tier,
 *       permissions) and the same refresh/revocation story. No consumer needs to
 *       learn a new format, and none can tell how the customer proved
 *       themselves. What differs is the CONTENT of the roles claim, not the
 *       shape of the token — this is emphatically not a second token type, and
 *       not the roles-empty, fleet-inert token loyalty issues for its OTP
 *       sessions.</li>
 *   <li><b>The assertion is a phone proof.</b> It stamps {@code phoneVerified}
 *       exactly as an OTP does, and tells loyalty, exactly as an OTP does
 *       ({@link OtpService#finalizeVerification}) — so the customer's loyalty
 *       projections activate on first sign-in without a second SMS.</li>
 *   <li><b>Every refusal is one opaque 401.</b> Which check failed is written to
 *       the audit log, never to the caller, once the assertion's signature has
 *       verified; junk before that (malformed, or signed by no configured key) is
 *       only counted ({@link UnauditedRefusals}).</li>
 * </ul>
 *
 * <h2>The account a first login creates</h2>
 * Shaped exactly like the tier-1 customer {@link OtpService} materialises from a
 * pending registration — CUSTOMER role, active, approved, placeholder name —
 * with one difference: there is no password, because the customer never chose
 * one. {@code users.password} is NOT NULL, so an unusable random hash is stored.
 * The account is passwordless in practice; the OTP-gated forgot-password flow
 * can set one later if the customer ever wants to log in here directly.
 */
@Service
@Slf4j
public class FederatedLoginService {

    static final String JTI_KEY_PREFIX = "auth:federation:jti:";
    /** Added to the jti's TTL so a replay just after {@code exp}, inside the
     *  verifier's 30s clock-skew allowance, is still caught. */
    static final Duration JTI_GRACE = Duration.ofSeconds(60);
    public static final String REJECTED_REASON = "Assertion rejected";

    private final boolean enabled;
    private final FederationAssertionVerifier verifier;
    private final StringRedisTemplate redis;
    private final UserRepository userRepository;
    private final CustomerProfileRepository customerProfileRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final LoyaltyServiceClient loyaltyServiceClient;
    private final AuditService auditService;
    private final CellAffinityChecker cellAffinityChecker;
    private final String deploymentCountry;
    private final SecureRandom random = new SecureRandom();

    public FederatedLoginService(
            @Value("${auth.federation.enabled:false}") boolean enabled,
            FederationAssertionVerifier verifier,
            StringRedisTemplate redis,
            UserRepository userRepository,
            CustomerProfileRepository customerProfileRepository,
            PasswordEncoder passwordEncoder,
            AuthService authService,
            LoyaltyServiceClient loyaltyServiceClient,
            AuditService auditService,
            CellAffinityChecker cellAffinityChecker,
            @Value("${innbucks.country:ZW}") String deploymentCountry) {
        this.enabled = enabled;
        this.verifier = verifier;
        this.redis = redis;
        this.userRepository = userRepository;
        this.customerProfileRepository = customerProfileRepository;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.loyaltyServiceClient = loyaltyServiceClient;
        this.auditService = auditService;
        this.cellAffinityChecker = cellAffinityChecker;
        this.deploymentCountry = deploymentCountry;
    }

    /**
     * The account work and the mint commit in a transaction of their own, and
     * loyalty is told after it — see {@link TransactionPhases}. A setter so the
     * plain-{@code new} unit tests keep their construction; Spring always calls
     * it, and with none set the phase runs inline.
     */
    private TransactionTemplate tx;

    @Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Takes a proven number back from a registration never approved (TIC-186).
     * A setter so the plain-{@code new} unit tests keep their construction; with
     * none set, a squatted number is refused as before.
     */
    private SquattedPhoneRelease squattedPhones;

    @Autowired(required = false)
    void setSquattedPhoneRelease(SquattedPhoneRelease squattedPhones) {
        this.squattedPhones = squattedPhones;
    }

    /**
     * Counts the refusals that are not audited (an assertion whose signature never
     * verified). A setter so the plain-{@code new} unit tests keep their
     * construction; with none set, nothing is counted.
     */
    private UnauditedRefusals unauditedRefusals;

    @Autowired(required = false)
    void setUnauditedRefusals(UnauditedRefusals unauditedRefusals) {
        this.unauditedRefusals = unauditedRefusals;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Not {@code @Transactional}, on purpose. The gates and the replay guard
     * touch no table; the account work, the success audit and the mint commit
     * together in ONE transaction ({@link #signIn}); and loyalty is told only
     * after that has committed — synchronously, before the response, because
     * the app's next call is to loyalty — so the loyalty round trip never holds
     * the customer's rows locked, and a sign-in that failed to commit promotes
     * nobody.
     */
    public AuthResponseDTO exchange(String assertion, String deviceId, AuditContext auditContext) {
        // Off = the endpoint does not exist, same posture as loyalty's partner
        // registration. A 404 tells a prober nothing about the feature.
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        }
        // Enabled but no key is the half-provisioned state: loud (503 + the boot
        // ERROR from FederationProvisioningCheck), never a stream of 401s that
        // reads like the middleware's bug.
        if (!verifier.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Federated login is not provisioned on this cell");
        }

        VerifiedAssertion verified;
        try {
            verified = verifier.verify(assertion);
        } catch (AssertionInvalidException e) {
            if (!e.signatureVerified()) {
                // Junk anyone can send (malformed, or no configured key verifies
                // it): counted, never written to the audit chain, whose one head
                // lock every audited write in the service queues on.
                if (unauditedRefusals != null) {
                    unauditedRefusals.count(UnauditedRefusals.Kind.EXCHANGE_BAD_ASSERTION);
                }
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, REJECTED_REASON);
            }
            log.warn("Federated login assertion rejected: {}", e.getMessage());
            throw reject("bad_assertion", null, auditContext);
        }

        // Canonicalise to E.164 so the row, the loyalty registration and the
        // JWT's phoneNumber claim all name one spelling — the same reason
        // OtpService keys everything off the normalised number.
        String phone = MsisdnValidator.normalizeToE164(verified.phoneNumber(), deploymentCountry).orElse(null);
        if (phone == null) {
            log.warn("Federated login assertion carried an unnormalisable subject");
            throw reject("unnormalisable_phone", null, auditContext);
        }
        // Wrong-cell numbers get the same redirecting refusal every other
        // customer entry point gives them.
        cellAffinityChecker.requireDomesticMsisdn(phone);

        // Replay guard BEFORE any account work, so a replayed assertion cannot
        // even touch the row.
        claimJtiOrReject(verified, phone, auditContext);

        AuthResponseDTO response = signIn(phone, deviceId, auditContext);

        // The assertion is a phone proof — tell loyalty, exactly as an OTP verify
        // does, and only now that the sign-in has committed. Best-effort: a
        // loyalty outage must not fail a login the customer legitimately
        // completed; their projections activate on the next call.
        if (loyaltyServiceClient != null) {
            loyaltyServiceClient.promoteUserByPhone(phone);
        }
        return response;
    }

    /**
     * Thrown out of the sign-in transaction when the customer's row could not
     * be created because a concurrent first login for the same phone created it
     * first. Escaping the callback is what rolls that transaction back.
     */
    private static final class CreateRaceLost extends RuntimeException {
        CreateRaceLost(DataIntegrityViolationException cause) {
            super(cause.getMessage(), cause);
        }

        DataIntegrityViolationException violation() {
            return (DataIntegrityViolationException) getCause();
        }
    }

    /**
     * Find or create the customer, audit the success and mint the session, in one
     * transaction. Losing the create race to a concurrent first login is retried
     * ONCE in a FRESH transaction, which finds the winner's committed row: on
     * Postgres a transaction that hit the unique violation is aborted, so the
     * re-read the old code made inside it could never have run.
     */
    private AuthResponseDTO signIn(String phone, String deviceId, AuditContext auditContext) {
        try {
            return TransactionPhases.inTransaction(tx, () -> signInOnce(phone, deviceId, auditContext));
        } catch (CreateRaceLost raced) {
            // Two first logins for the same new phone at once: the other one
            // won the unique index. Use its row rather than failing the customer
            // whose only mistake was a double tap.
            log.info("Federated login lost a create race for phone={} — using the existing row",
                    MsisdnMasking.mask(phone));
            try {
                return TransactionPhases.inTransaction(tx, () -> signInOnce(phone, deviceId, auditContext));
            } catch (CreateRaceLost again) {
                throw again.violation();
            }
        }
    }

    private AuthResponseDTO signInOnce(String phone, String deviceId, AuditContext auditContext) {
        FoundOrCreated account = findOrCreateCustomer(phone, auditContext);

        auditService.recordSuccess(
                AuditEventType.AUTH_FEDERATED_LOGIN_SUCCESS,
                phone, AuditService.ACTOR_TYPE_USER,
                phone, AuditService.TARGET_TYPE_USER,
                // The key only when it happened, so an ordinary sign-in's row is unchanged.
                account.customerRoleAdded()
                        ? Map.of("newAccount", account.created(), "customerRoleAdded", true)
                        : Map.of("newAccount", account.created()),
                auditContext);
        log.info("Federated login phone={} newAccount={} customerRoleAdded={}", MsisdnMasking.mask(phone),
                account.created(), account.customerRoleAdded());

        return authService.issuePhoneProofToken(account.user(), deviceId);
    }

    /**
     * One use per assertion. SETNX on a hash of the jti, expiring when the
     * assertion itself would (plus skew grace) — after that the verifier
     * refuses it on {@code exp} anyway, so the key need not outlive it.
     *
     * <p>Fails CLOSED: if Redis cannot answer, the login is refused with a
     * retryable 503 rather than issued unchecked. Redis is boot-required on
     * every cell, so this is an outage signal, not a routine path.
     */
    private void claimJtiOrReject(VerifiedAssertion verified, String phone, AuditContext auditContext) {
        Duration remaining = Duration.between(Instant.now(), verified.expiresAt());
        Duration ttl = (remaining.isNegative() ? Duration.ZERO : remaining).plus(JTI_GRACE);
        String key = JTI_KEY_PREFIX + sha256Hex(verified.jti());
        Boolean fresh;
        try {
            fresh = redis.opsForValue().setIfAbsent(key, "1", ttl);
        } catch (RuntimeException e) {
            log.error("Federated login replay guard unavailable — refusing login rather than issuing an "
                    + "unchecked session: {}", e.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Login is temporarily unavailable; please try again");
        }
        if (!Boolean.TRUE.equals(fresh)) {
            log.warn("Federated login assertion REPLAYED phone={}", MsisdnMasking.mask(phone));
            throw reject("replay", phone, auditContext);
        }
    }

    private record FoundOrCreated(User user, boolean created, boolean customerRoleAdded) {}

    /**
     * Who may gain the customer role at their first Super app sign-in: a
     * business OWNER (an organizer or merchant admin, approved), whose every role
     * is one of these. Their business account and their app account are then
     * one account, the shape the owner asked for on 2026-09-22 ("a merchant admin
     * CAN be a customer on the same number"), which nothing could create before:
     * registration gives the business role only, and this sign-in refused it
     * ({@code not_a_customer}). Not shop staff, and never a staff role. Staff accounts have no
     * sign-in phone, so they never reach here at all.
     */
    static final Set<String> MAY_ALSO_BE_CUSTOMER = Set.of(
            User.Role.EVENT_ORGANIZER.name(), User.Role.MERCHANT_ADMIN.name());

    static boolean mayAlsoBeCustomer(User user) {
        return user.isApproved()
                && user.getRoles() != null
                && !user.getRoles().isEmpty()
                && MAY_ALSO_BE_CUSTOMER.containsAll(user.getRoles());
    }

    private FoundOrCreated findOrCreateCustomer(String phone, AuditContext auditContext) {
        Optional<User> existing = userRepository.findByPhoneNumber(phone);
        // Proof wins (TIC-186): a registration never approved does not keep a
        // number its owner has just proved. It keeps its row, without the phone,
        // and the number is then a new customer's like any other.
        if (existing.isPresent() && squattedPhones != null
                && squattedPhones.releaseIfSquatted(existing.get(), phone,
                        SquattedPhoneRelease.VIA_EXCHANGE, auditContext)) {
            existing = Optional.empty();
        }
        if (existing.isPresent()) {
            User user = existing.get();
            // Half of "only ever a CUSTOMER"; the other half is the scoping in
            // issuePhoneProofToken. This one answers a different question: an
            // account with no customer role has no customer identity to sign
            // in AS, so scoping it down to CUSTOMER would invent one. A
            // DUAL-role account — the shopkeeper who also shops, on one number —
            // passes here on purpose and is narrowed at the mint instead. A
            // business owner with no customer role yet gains it here
            // (mayAlsoBeCustomer); every other account is still refused.
            boolean addCustomer = false;
            if (!user.hasRole(User.Role.CUSTOMER)) {
                if (!mayAlsoBeCustomer(user)) {
                    log.warn("Federated login refused: phone belongs to a non-customer account phone={}",
                            MsisdnMasking.mask(phone));
                    throw reject("not_a_customer", phone, auditContext);
                }
                addCustomer = true;
            }
            if (!user.isActive()) {
                throw reject("account_inactive", phone, auditContext);
            }
            Optional<CustomerProfile> existingProfile = customerProfileRepository.findByUserId(user.getId());
            if (addCustomer) {
                // CUSTOMER only, and the session minted below is scoped to it
                // (issuePhoneProofToken): the app never gets the business
                // authority, which still needs the password and 2FA.
                user.getRoles().add(User.Role.CUSTOMER.name());
                try {
                    userRepository.saveAndFlush(user);
                    if (existingProfile.isEmpty()) {
                        existingProfile = Optional.of(customerProfileRepository.saveAndFlush(newProfile(user)));
                    }
                } catch (DataIntegrityViolationException raced) {
                    // Two first sign-ins at once: the other one added the role
                    // (uk_user_roles) or the profile first. Retry and use its rows.
                    throw new CreateRaceLost(raced);
                }
                log.info("Customer role added to a business owner at Super app sign-in phone={} userId={}",
                        MsisdnMasking.mask(phone), user.getId());
            }
            CustomerProfile profile = existingProfile.orElseGet(() -> newProfile(user));
            // A01/A04: refresh the proof-of-ownership window on every login, as
            // OtpService does on every verify — the tier-upgrade gate reads it.
            profile.setPhoneVerifiedAt(LocalDateTime.now(ZoneOffset.UTC));
            if (!profile.isPhoneVerified()) {
                profile.setPhoneVerified(true);
            }
            customerProfileRepository.save(profile);
            return new FoundOrCreated(user, false, addCustomer);
        }
        try {
            return new FoundOrCreated(createCustomer(phone), true, false);
        } catch (DataIntegrityViolationException raced) {
            // Lost the create race: this transaction is now unusable (aborted on
            // Postgres), so leave it — signIn retries in a fresh one, where the
            // winner's row is found by the lookup above and goes through the
            // same customer / active checks as any returning customer.
            throw new CreateRaceLost(raced);
        }
    }

    /** Shaped exactly like OtpService.materializeOrRefreshLocalAccount, minus the chosen password. */
    private User createCustomer(String phone) {
        // This cell's country for an adopted country (CELLS_ADOPTED_COUNTRIES), else the prefix.
        String homeCountry = cellAffinityChecker.homeCountryFor(phone);
        User user = User.builder()
                .firstName("Customer")
                .lastName("Pending")
                .phoneNumber(phone)
                // NOT NULL column, no chosen password: an unusable random hash.
                // Nobody, including this service, ever learns the plaintext.
                .password(passwordEncoder.encode(unusableSecret()))
                .roles(User.roleNames(User.Role.CUSTOMER))
                .mfaEnabled(false)
                .active(true)
                // Customers self-onboard — no SUPER_ADMIN approval step — so they
                // are approved by definition (the same comment OtpService carries).
                .approved(true)
                .homeCountry(homeCountry)
                .build();
        userRepository.save(user);
        userRepository.flush();
        customerProfileRepository.save(newProfile(user));
        log.info("Customer account created by federated login phone={} userId={}",
                MsisdnMasking.mask(phone), user.getId());
        return user;
    }

    private static CustomerProfile newProfile(User user) {
        return CustomerProfile.builder()
                .user(user)
                .registrationTier(1)
                .verified(false)
                .phoneVerified(true)
                .phoneVerifiedAt(LocalDateTime.now(ZoneOffset.UTC))
                .build();
    }

    private ResponseStatusException reject(String reason, String phone, AuditContext auditContext) {
        auditService.recordFailure(
                AuditEventType.AUTH_FEDERATED_LOGIN_REJECTED,
                phone, AuditService.ACTOR_TYPE_USER,
                phone, AuditService.TARGET_TYPE_USER,
                reason, Map.of(), auditContext);
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, REJECTED_REASON);
    }

    private String unusableSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** The jti is caller-chosen and unbounded; hash it so the Redis key is fixed-width. */
    static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
