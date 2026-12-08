package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.exception.SupportPortalException;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.PermissionResolver;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier.AgentNote;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier.NoteInvalidException;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier.Role;
import com.innbucks.userservice.util.MsisdnValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The bank's support portal signs its agents in (FC-61, owner's go 2026-12-08).
 *
 * <p>The portal is the only support screen, and anyone the bank lets into it
 * does support, so its agents hold no InnBucks staff account, invite or InnBucks
 * 2FA. Each call still names the person: the portal presents ONE key
 * ({@code X-Api-Key}, from an allow-listed address) plus a short note it signs
 * for the agent at the screen ({@link SupportPortalAssertionVerifier}), and gets
 * a 15-minute token for THAT agent.
 *
 * <p>The agent is materialised as a service-managed account the first time it is
 * seen: a {@code users} row with a synthetic {@code .invalid} email, an unusable
 * password and only support roles, plus a {@code support_portal_agents} row with
 * the agent's real name and contact details. Everything downstream then works
 * unchanged: {@code JwtFilter}'s per-request (token version, active) read, the
 * support access log, the per-agent limit, the audit chain, InnRewards' and
 * Marketplace's permission checks.
 *
 * <p>Rules that must hold:
 * <ul>
 *   <li>Roles are only ever {@code CALL_CENTER_AGENT}, {@code CALL_CENTER_SUPERVISOR}
 *       and the {@code FRAUD_DESK} add-on, and only on accounts this class created.</li>
 *   <li>An account InnBucks switched off ({@code PUT /admin/users/{id}/active false})
 *       is refused; the portal cannot switch it back on.</li>
 *   <li>A role change bumps the account's token version, so a demoted agent's
 *       live tokens die at once.</li>
 *   <li>Every refusal of the key, the address or the note is one opaque
 *       {@code 401 support_portal_rejected}.</li>
 *   <li>The note is single-use (Redis SETNX), and the whole portal has a daily
 *       ceiling of exchanges; both fail CLOSED when Redis cannot answer. Every
 *       exchange that gets past the key and the address counts against the
 *       ceiling, a refused note included (FC-85): a stolen key spraying bad notes
 *       must use the ceiling up, not slip under it.</li>
 *   <li>A phone on the note must be a number this cell can read, else the note
 *       is refused ({@code note_bad_phone}, FC-85): kept as null it would switch
 *       the self-action rule off for that agent. A note with no phone is
 *       accepted (the claim is optional), and {@code SupportAgentResolver} then
 *       keeps that agent away from every support write.</li>
 *   <li>These accounts sign in ONLY here: forgot-password, reset-password, the
 *       password login and the mint refuse them ({@link
 *       com.innbucks.userservice.security.SupportPortalAgents}).</li>
 * </ul>
 */
@Service
@Slf4j
public class SupportPortalService {

    static final String METRIC = "user.support_portal.exchange";
    static final String JTI_KEY_PREFIX = "auth:support-portal:jti:";
    static final String DAILY_KEY_PREFIX = "auth:support-portal:daily:";
    /** The agent account's synthetic address ends in this; reserved everywhere else (FC-85). */
    static final String EMAIL_DOMAIN_SUFFIX = "." + com.innbucks.userservice.security.SupportPortalAgents.RESERVED_DOMAIN;
    private static final Duration JTI_GRACE = Duration.ofSeconds(60);
    private static final Duration DAILY_TTL = Duration.ofDays(2);
    private static final Pattern PORTAL_NAME = Pattern.compile("^[a-z0-9-]{2,20}$");
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");
    private static final int MAX_KEY_LENGTH = 256;

    /** INCR with the TTL set in the same script, so a counter can never be left without one. */
    private static final DefaultRedisScript<Long> COUNT_TODAY = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]) "
                    + "if redis.call('PTTL', KEYS[1]) < 0 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "return n", Long.class);

    private final SupportPortalAssertionVerifier verifier;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PermissionResolver permissionResolver;
    private final JwtUtil jwtUtil;
    private final TokenVersionBumper tokenVersionBumper;
    private final AuditService auditService;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final MeterRegistry meters;

    private final boolean enabled;
    private final String portal;
    private final String apiKeySha256;
    private final String allowedIpsRaw;
    private final long dailyLimit;
    private final String deploymentCountry;
    private final SecureRandom random = new SecureRandom();

    private PosIpAllowList allowList;
    private boolean provisioned;

    public SupportPortalService(SupportPortalAssertionVerifier verifier,
                                UserRepository users,
                                PasswordEncoder passwordEncoder,
                                PermissionResolver permissionResolver,
                                JwtUtil jwtUtil,
                                TokenVersionBumper tokenVersionBumper,
                                AuditService auditService,
                                StringRedisTemplate redis,
                                JdbcTemplate jdbc,
                                TransactionTemplate tx,
                                MeterRegistry meters,
                                @Value("${support.portal.enabled:false}") boolean enabled,
                                @Value("${support.portal.name:bank}") String portal,
                                @Value("${support.portal.api-key-sha256:}") String apiKeySha256,
                                @Value("${support.portal.allowed-ips:}") String allowedIps,
                                @Value("${support.portal.daily-token-limit:5000}") long dailyLimit,
                                @Value("${innbucks.country:ZW}") String deploymentCountry) {
        this.verifier = verifier;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.permissionResolver = permissionResolver;
        this.jwtUtil = jwtUtil;
        this.tokenVersionBumper = tokenVersionBumper;
        this.auditService = auditService;
        this.redis = redis;
        this.jdbc = jdbc;
        this.tx = tx;
        this.meters = meters;
        this.enabled = enabled;
        this.portal = portal == null ? "" : portal.trim().toLowerCase(Locale.ROOT);
        this.apiKeySha256 = apiKeySha256 == null ? "" : apiKeySha256.trim().toLowerCase(Locale.ROOT);
        this.allowedIpsRaw = allowedIps == null ? "" : allowedIps.trim();
        this.dailyLimit = dailyLimit > 0 ? dailyLimit : 5000;
        this.deploymentCountry = deploymentCountry == null ? "ZW" : deploymentCountry.trim().toUpperCase(Locale.ROOT);
    }

    @PostConstruct
    void checkProvisioning() {
        // Parsed even when off, so a malformed list fails the boot early.
        this.allowList = PosIpAllowList.fromColumn(allowedIpsRaw);
        for (String outcome : List.of("issued", "rejected")) {
            meters.counter(METRIC, "outcome", outcome, "reason", "none");
        }
        if (!enabled) {
            provisioned = false;
            return;
        }
        List<String> missing = new ArrayList<>();
        if (!PORTAL_NAME.matcher(portal).matches()) missing.add("SUPPORT_PORTAL_NAME (2-20 of a-z 0-9 -)");
        if (!SHA256_HEX.matcher(apiKeySha256).matches()) missing.add("SUPPORT_PORTAL_API_KEY_SHA256 (64 hex)");
        if (allowList.allowsAny()) missing.add("SUPPORT_PORTAL_ALLOWED_IPS");
        if (!verifier.isConfigured()) missing.add("SUPPORT_PORTAL_ASSERTION_PUBLIC_KEY");
        provisioned = missing.isEmpty();
        if (provisioned) {
            log.info("Support portal sign-in is ON for portal={} daily limit={}", portal, dailyLimit);
        } else {
            log.error("Support portal sign-in is HALF-PROVISIONED: enabled but missing {} — every exchange "
                    + "answers 503 support_portal_unconfigured", missing);
        }
    }

    /** What the exchange returns. */
    public record TokenResponse(String token, String tokenType, long expiresIn, AgentView agent) {}

    public record AgentView(String agentId, String name, List<String> roles, List<String> permissions) {}

    /** The account a successful exchange acts as, read inside the transaction. */
    private record Minted(String email, UUID userUuid, String firstName, String lastName,
                          long tokenVersion, Set<String> roles, boolean created, boolean rolesChanged) {}

    public TokenResponse exchange(String rawKey, String note, String clientIp) {
        if (!enabled) throw SupportPortalException.notFound();
        if (!provisioned) throw SupportPortalException.unconfigured();

        if (rawKey == null || rawKey.isBlank() || rawKey.length() > MAX_KEY_LENGTH
                || !MessageDigest.isEqual(sha256Hex(rawKey.trim()).getBytes(StandardCharsets.US_ASCII),
                apiKeySha256.getBytes(StandardCharsets.US_ASCII))) {
            throw rejectedUnaudited("key");
        }
        if (!allowList.allows(clientIp)) {
            throw rejectedUnaudited("ip_not_allowed");
        }
        // Counted BEFORE the note is read (FC-85): the ceiling bounds what the key
        // can do, and a refused note is the key being used too.
        countToday();
        AgentNote agent;
        try {
            agent = verifier.verify(note);
        } catch (NoteInvalidException e) {
            throw rejected("note_" + e.getMessage(), null);
        }
        String contactPhone = null;
        if (agent.phone() != null) {
            contactPhone = MsisdnValidator.normalizeToE164(agent.phone(), deploymentCountry).orElse(null);
            if (contactPhone == null) {
                throw rejected("note_bad_phone", agent.agentId());
            }
        }
        claimNoteOnce(agent);

        final String phone = contactPhone;
        Minted m = tx.execute(status -> materialise(agent, phone));
        if (m == null) throw SupportPortalException.unavailable();

        List<String> roles = List.copyOf(m.roles());
        List<String> permissions = List.copyOf(new TreeSet<>(permissionResolver.resolve(roles)));
        String token = jwtUtil.generateToken(m.email(), roles, permissions, List.of(),
                0, false, null, null, null, m.firstName(), null, m.lastName(),
                m.tokenVersion(), null, m.userUuid(), null, false, null, deploymentCountry);

        if (m.created() || m.rolesChanged()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("portal", portal);
            meta.put("agentId", agent.agentId());
            meta.put("roles", roles);
            auditService.record(m.created() ? AuditEventType.SUPPORT_PORTAL_AGENT_CREATED
                            : AuditEventType.SUPPORT_PORTAL_AGENT_ROLES_CHANGED,
                    AuditService.OUTCOME_SUCCESS, "support-portal:" + portal, AuditService.ACTOR_TYPE_USER,
                    m.userUuid().toString(), AuditService.TARGET_TYPE_USER, null, meta, null);
        }
        meters.counter(METRIC, "outcome", "issued", "reason", "none").increment();
        return new TokenResponse(token, "Bearer", jwtUtil.accessTokenTtlMillis() / 1000,
                new AgentView(agent.agentId(), agent.name(), roles, permissions));
    }

    // ------------------------------------------------------------------

    /**
     * Finds or creates the agent's account, under a per-agent lock. Runs in one transaction.
     * {@code contactPhone} is the note's phone in E.164, or null when the note named none.
     */
    private Minted materialise(AgentNote agent, String contactPhone) {
        // Two first exchanges for one agent must not both create an account.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> null,
                "support-portal:" + portal + ":" + agent.agentId());

        Set<String> roles = rolesFor(agent);
        String[] names = splitName(agent.name());

        List<Long> existing = jdbc.queryForList(
                "SELECT user_id FROM support_portal_agents WHERE portal = ? AND external_id = ?",
                Long.class, portal, agent.agentId());

        if (existing.isEmpty()) {
            String email = agent.agentId() + "@" + portal + EMAIL_DOMAIN_SUFFIX;
            if (users.findByEmail(email).isPresent()) {
                // Only this class writes that domain; a row without its agent row is
                // an operator's leftover. Refuse rather than adopt an unknown account.
                log.error("Support portal agent email already held by an unlinked account portal={} agent={}",
                        portal, agent.agentId());
                throw SupportPortalException.unavailable();
            }
            User user = User.builder()
                    .firstName(names[0])
                    .lastName(names[1])
                    .email(email)
                    // NOT NULL column, never a password anyone knows: an unusable random hash.
                    .password(passwordEncoder.encode(unusableSecret()))
                    .roles(roles)
                    .mfaEnabled(false)
                    .active(true)
                    .approved(true)
                    .homeCountry(deploymentCountry)
                    .build();
            users.saveAndFlush(user);
            jdbc.update("INSERT INTO support_portal_agents (user_id, portal, external_id, display_name, "
                            + "contact_email, contact_phone, role, fraud_desk, last_token_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())",
                    user.getId(), portal, agent.agentId(), agent.name(), agent.email(), contactPhone,
                    agent.role().name(), agent.fraudDesk());
            return new Minted(email, user.getUserUuid(), user.getFirstName(), user.getLastName(),
                    user.getTokenVersion(), roles, true, false);
        }

        User user = users.findById(existing.get(0)).orElseThrow(SupportPortalException::unavailable);
        if (!user.isActive()) {
            // InnBucks switched this agent off. The portal cannot switch them back on.
            throw rejected("agent_deactivated", agent.agentId());
        }
        jdbc.update("UPDATE support_portal_agents SET display_name = ?, contact_email = ?, contact_phone = ?, "
                        + "role = ?, fraud_desk = ?, last_token_at = now() WHERE user_id = ?",
                agent.name(), agent.email(), contactPhone, agent.role().name(), agent.fraudDesk(), user.getId());

        boolean rolesChanged = !Set.copyOf(user.getRoles()).equals(roles);
        boolean namesChanged = !names[0].equals(user.getFirstName()) || !names[1].equals(user.getLastName());
        if (rolesChanged) {
            user.setRoles(new java.util.HashSet<>(roles));
        }
        if (namesChanged) {
            user.setFirstName(names[0]);
            user.setLastName(names[1]);
        }
        if (rolesChanged || namesChanged) {
            users.saveAndFlush(user);
        }
        long version = user.getTokenVersion();
        if (rolesChanged) {
            // A demotion must end the tokens minted under the old role at once.
            version = tokenVersionBumper.bump(user);
        }
        return new Minted(user.getEmail(), user.getUserUuid(), user.getFirstName(), user.getLastName(),
                version, roles, false, rolesChanged);
    }

    static Set<String> rolesFor(AgentNote agent) {
        Set<String> roles = new TreeSet<>();
        roles.add(agent.role() == Role.SUPERVISOR
                ? User.Role.CALL_CENTER_SUPERVISOR.name()
                : User.Role.CALL_CENTER_AGENT.name());
        if (agent.fraudDesk()) roles.add(User.Role.FRAUD_DESK.name());
        return roles;
    }

    static String[] splitName(String name) {
        String n = name.strip().replaceAll("\\s+", " ");
        int space = n.indexOf(' ');
        if (space < 0) return new String[] {n, "(support)"};
        return new String[] {n.substring(0, space), n.substring(space + 1)};
    }

    /** One use per note. Fails CLOSED: no Redis, no token. */
    private void claimNoteOnce(AgentNote agent) {
        Duration remaining = Duration.between(Instant.now(), agent.expiresAt());
        Duration ttl = (remaining.isNegative() ? Duration.ZERO : remaining).plus(JTI_GRACE);
        Boolean fresh;
        try {
            fresh = redis.opsForValue().setIfAbsent(JTI_KEY_PREFIX + sha256Hex(agent.jti()), "1", ttl);
        } catch (RuntimeException e) {
            log.error("Support portal replay guard unavailable — refusing rather than issuing unchecked: {}",
                    e.toString());
            throw SupportPortalException.unavailable();
        }
        if (!Boolean.TRUE.equals(fresh)) {
            throw rejected("note_replayed", agent.agentId());
        }
    }

    /** The portal-wide daily ceiling. Fails CLOSED too. */
    private void countToday() {
        String day = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);
        long n;
        try {
            // Unboxed inside the try: a null answer is "could not count", refused like an outage.
            n = redis.execute(COUNT_TODAY, List.of(DAILY_KEY_PREFIX + portal + ":" + day),
                    String.valueOf(DAILY_TTL.toMillis()));
        } catch (RuntimeException e) {
            log.error("Support portal daily counter unavailable — refusing: {}", e.toString());
            throw SupportPortalException.unavailable();
        }
        if (n > dailyLimit) {
            meters.counter(METRIC, "outcome", "rejected", "reason", "daily_limit").increment();
            log.warn("Support portal daily limit reached portal={} count={} limit={}", portal, n, dailyLimit);
            throw SupportPortalException.dailyLimit();
        }
    }

    /** A wrong key or address: counted and logged, never audited (no chain writes for the keyless). */
    private SupportPortalException rejectedUnaudited(String reason) {
        meters.counter(METRIC, "outcome", "rejected", "reason", reason).increment();
        log.warn("Support portal exchange rejected portal={} reason={}", portal, reason);
        return SupportPortalException.rejected();
    }

    /** A refusal after the key and address were accepted: counted, logged and audited. */
    private SupportPortalException rejected(String reason, String agentId) {
        Counter c = meters.counter(METRIC, "outcome", "rejected", "reason", reason);
        c.increment();
        log.warn("Support portal exchange rejected portal={} reason={} agent={}", portal, reason,
                agentId == null ? "-" : agentId);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("portal", portal);
        if (agentId != null) meta.put("agentId", agentId);
        auditService.recordFailure(AuditEventType.SUPPORT_PORTAL_TOKEN_REJECTED,
                "support-portal:" + portal, AuditService.ACTOR_TYPE_USER,
                agentId == null ? "support-portal:" + portal : agentId, AuditService.TARGET_TYPE_USER,
                reason, meta, null);
        return SupportPortalException.rejected();
    }

    private String unusableSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
