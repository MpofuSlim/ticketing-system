package com.innbucks.userservice.security;

import com.innbucks.userservice.util.MsisdnCountryResolver;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Header;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.Locator;
import io.jsonwebtoken.ProtectedHeader;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
public class JwtUtil {

    /** FC-90: set (true) only on a session proved by a phone alone. */
    public static final String PHONE_PROOF_CLAIM = "phoneProof";

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expiration}")
    private long expiration;

    @Value("${jwt.refresh-expiration}")
    private long refreshExpiration;

    // --- OWASP A02 stage-1 RS256/JWKS migration (dual-verify) --------------
    // Optional RSA key material. When unset, this service both signs AND
    // verifies with the shared HS256 secret exactly as before (zero behaviour
    // change). When set, verification accepts BOTH HS256 and RS256 (selected by
    // the token's own `alg` header via keyLocator), and — only when
    // jwt.signing-algorithm=RS256 — minting switches to RS256 with the private
    // key. This is the safe rollout order: deploy dual-verify everywhere first,
    // then flip THIS service's mint to RS256, then retire HS256. No FE impact
    // (the JWT wire format/claims are unchanged; only the signature alg differs).
    @Value("${jwt.public-key:}")
    private String publicKeyPem;

    @Value("${jwt.private-key:}")
    private String privateKeyPem;

    /** HS256 (default) or RS256. RS256 requires jwt.private-key + jwt.public-key. */
    @Value("${jwt.signing-algorithm:HS256}")
    private String signingAlgorithm;

    /** Optional `kid` JWS header, stamped on minted tokens so future key
     *  rotation / JWKS lookup can select the right key. Omitted when blank. */
    @Value("${jwt.key-id:}")
    private String keyId;

    private PublicKey rsaPublicKey;
    private PrivateKey rsaPrivateKey;
    private boolean signRs256;
    private Locator<Key> keyLocator;
    private volatile boolean keysReady;

    // @PostConstruct runs under Spring so RS256 misconfiguration fails fast at
    // boot; ensureKeyMaterial() also runs lazily on first use so plain unit
    // tests that `new JwtUtil()` + set fields via reflection (no Spring
    // lifecycle) still work. Idempotent either way.
    @PostConstruct
    void initKeyMaterial() {
        ensureKeyMaterial();
    }

    private void ensureKeyMaterial() {
        if (keysReady) {
            return;
        }
        synchronized (this) {
            if (keysReady) {
                return;
            }
            SecretKey hmacKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
            if (publicKeyPem != null && !publicKeyPem.isBlank()) {
                this.rsaPublicKey = parseRsaPublicKey(publicKeyPem);
            }
            if (privateKeyPem != null && !privateKeyPem.isBlank()) {
                this.rsaPrivateKey = parseRsaPrivateKey(privateKeyPem);
            }
            this.signRs256 = "RS256".equalsIgnoreCase(signingAlgorithm == null ? "" : signingAlgorithm.trim());
            if (signRs256 && rsaPrivateKey == null) {
                throw new IllegalStateException(
                        "jwt.signing-algorithm=RS256 but jwt.private-key is not configured");
            }
            if (signRs256 && rsaPublicKey == null) {
                // user-service verifies its own freshly-minted tokens (e.g. /auth/refresh),
                // so it must hold the public half too.
                throw new IllegalStateException(
                        "jwt.signing-algorithm=RS256 requires jwt.public-key for self-verification");
            }
            // Route each incoming token to the right verification key by its own
            // `alg` header: RS* -> the RSA public key (must be configured), else
            // the shared HMAC secret. This is what makes verification accept
            // both while the fleet is mid-migration.
            this.keyLocator = (Header header) -> {
                if (header instanceof ProtectedHeader ph) {
                    String alg = ph.getAlgorithm();
                    if ("RS256".equals(alg) || "RS384".equals(alg) || "RS512".equals(alg)) {
                        if (rsaPublicKey == null) {
                            throw new io.jsonwebtoken.security.SignatureException(
                                    "RS-signed token presented but no jwt.public-key is configured");
                        }
                        return rsaPublicKey;
                    }
                }
                return hmacKey;
            };
            this.keysReady = true;
        }
    }

    private static PublicKey parseRsaPublicKey(String pem) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(pem));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("Invalid jwt.public-key (expected PKCS#8/X.509 PEM)", e);
        }
    }

    private static PrivateKey parseRsaPrivateKey(String pem) {
        try {
            byte[] der = Base64.getDecoder().decode(stripPem(pem));
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("Invalid jwt.private-key (expected PKCS#8 PEM)", e);
        }
    }

    /**
     * Strip PEM armour + whitespace, leaving the base64 body. A PEM kept on one
     * line in an env file or a k8s Secret carries its line breaks as literal
     * two-character "\n" escapes; a backslash is not Base64, so they are dropped
     * first rather than failing the boot.
     */
    private static String stripPem(String pem) {
        return pem.replace("\\n", "").replace("\\r", "")
                .replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s", "");
    }

    /**
     * Applies the configured signature to a builder. HS256 by default (identical
     * token to before); RS256 only when jwt.signing-algorithm=RS256. Stamps the
     * optional `kid` header on either path when configured.
     */
    private JwtBuilder applySignature(JwtBuilder builder) {
        ensureKeyMaterial();
        if (keyId != null && !keyId.isBlank()) {
            builder.header().keyId(keyId).and();
        }
        if (signRs256) {
            return builder.signWith(rsaPrivateKey, Jwts.SIG.RS256);
        }
        return builder.signWith(getSigningKey(), Jwts.SIG.HS256);
    }

    /** Token type marker. Access tokens omit the claim (treated as access);
     *  refresh tokens carry {@code type=refresh} and are accepted only by
     *  {@code /auth/refresh}. */
    public static final String TOKEN_TYPE_REFRESH = "refresh";

    /** Fixed JWT issuer (iss). Every token this fleet mints carries it and
     *  every verifying service requires it, so a token minted with the shared
     *  HS256 secret for a different purpose/system is rejected. */
    public static final String TOKEN_ISSUER = "innbucks-ticketing";

    /** Fixed JWT audience (aud). Same rationale as {@link #TOKEN_ISSUER} —
     *  binds the token to this application so it can't be replayed against a
     *  different audience that happens to share the secret. */
    public static final String TOKEN_AUDIENCE = "innbucks-app";

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Mints a refresh token. Carries only the subject (email or phone) and a
     * {@code type=refresh} claim — no roles/tier/etc., because those are
     * re-read from the database when the refresh token is exchanged for a
     * fresh access token.
     */
    public String generateRefreshToken(String subject) {
        // A random jti guarantees the JWT (and therefore its SHA-256 hash) is
        // unique even for two refresh tokens minted in the same second for
        // the same subject — critical for the unique index on token_hash.
        return applySignature(Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(subject)
                .claim("type", TOKEN_TYPE_REFRESH)
                .issuer(TOKEN_ISSUER)
                .audience().add(TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + refreshExpiration)))
                .compact();
    }

    /**
     * Mints the phone-scoped session token a customer earns by proving, via
     * OTP, that they hold a number. Policy (who gets one, what scope, how long)
     * lives in {@link LoyaltySessionTokenIssuer}; this method owns only the
     * signing, so the HS256→RS256 migration carries it along with every other
     * token instead of leaving a second signer behind.
     *
     * <p>Deliberately mints <b>no {@code roles} claim at all</b>. Every service
     * that gates customer endpoints on {@code hasRole('CUSTOMER')} therefore
     * rejects it; only loyalty, which recognises the {@code services} scope,
     * grants a role for it. See {@link LoyaltySessionTokenIssuer} for why that
     * asymmetry is the entire safety argument.
     *
     * <p>Takes an explicit TTL rather than reusing {@code jwt.expiration}: this
     * token carries no {@code userId}, so the fleet's tokenVersion revocation
     * cannot reach it and its lifetime IS its revocation story.
     */
    public String generateScopedPhoneToken(String phoneNumber, String scope, long ttlMillis) {
        return applySignature(Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(phoneNumber)
                .claim("roles", List.of())
                .claim("services", List.of(scope))
                .claim("phoneNumber", phoneNumber)
                .issuer(TOKEN_ISSUER)
                .audience().add(TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + ttlMillis)))
                .compact();
    }

    /** Lifetime of an access token in milliseconds ({@code jwt.expiration}). */
    public long accessTokenTtlMillis() {
        return expiration;
    }

    public String extractType(String token) {
        return getClaims(token).get("type", String.class);
    }

    public boolean isRefreshToken(String token) {
        return TOKEN_TYPE_REFRESH.equals(extractType(token));
    }

    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid,
                                boolean mustChangePassword) {
        return generateToken(email, roles, List.of(), defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country,
                userUuid, organizerUuid, mustChangePassword);
    }

    /**
     * The canonical mint, carrying the {@code perms} claim added in V35.
     *
     * <p>Permissions are resolved from the holder's roles at mint time
     * ({@code PermissionResolver}) rather than looked up per request, so every
     * service can authorize from the token alone — the same trade-off the
     * {@code roles} claim has always made. A permission change therefore reaches
     * a live token only on re-mint (next login or {@code POST /auth/refresh}),
     * and {@code tokenVersion} is the lever for forcing that immediately.
     *
     * <p>The overload without permissions delegates here with an empty set. It is
     * kept for the test helpers and the shorter delegating overloads: a token
     * with no {@code perms} claim authorizes exactly as it did before V35, via
     * {@code hasRole}, so nothing that mints one breaks.
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> permissions,
                                Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid,
                                boolean mustChangePassword) {
        return generateToken(email, roles, permissions, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country,
                userUuid, organizerUuid, mustChangePassword, null);
    }

    /**
     * The canonical mint, carrying the organization claims added in V39.
     *
     * <p>{@code org} adds three keys and changes none: {@code orgId} (the one
     * organization the session acts for), {@code orgRole} (the caller's role in
     * it) and {@code products} (its ACTIVE products). Null — no organization
     * chosen, or a phone-proof session — emits none of them, which is byte for
     * byte the token every overload above produces.
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> permissions,
                                Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid,
                                boolean mustChangePassword, OrgScope org) {
        return generateToken(email, roles, permissions, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country,
                userUuid, organizerUuid, mustChangePassword, org, null);
    }

    /**
     * The canonical mint. {@code homeCountry} is the account's stored home cell
     * ({@code users.home_country}) and, when present, is the {@code homeCountry}
     * claim. Only when it is absent is the claim derived from the phone's dialling
     * prefix, which is what the overloads above do.
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> permissions,
                                Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid,
                                boolean mustChangePassword, OrgScope org, String homeCountry) {
        return generateToken(email, roles, permissions, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country,
                userUuid, organizerUuid, mustChangePassword, org, homeCountry, false);
    }

    /**
     * The canonical mint. {@code phoneProof} (FC-90) marks a session proved by
     * a phone alone (the Super app's {@code /auth/exchange}, a gate sign-in):
     * the {@value #PHONE_PROOF_CLAIM} claim is set to true, and omitted
     * otherwise, so every other token is byte for byte what it was.
     * {@link JwtFilter} refuses such a session on the business surfaces
     * ({@link PhoneProofSession#isBusinessPath}).
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> permissions,
                                Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid,
                                boolean mustChangePassword, OrgScope org, String homeCountry,
                                boolean phoneProof) {
        List<String> roleList = roles == null ? List.of()
                : roles.stream().filter(r -> r != null && !r.isBlank()).collect(Collectors.toList());
        List<String> serviceList = defaultServices == null ? List.of()
                : defaultServices.stream().filter(s -> s != null && !s.isBlank()).collect(Collectors.toList());
        List<String> permissionList = permissions == null ? List.of()
                : permissions.stream().filter(p -> p != null && !p.isBlank()).collect(Collectors.toList());

        JwtBuilder builder = Jwts.builder()
                .subject(email)
                .claim("roles", roleList)
                .claim("perms", permissionList)
                .claim("services", serviceList)
                .claim("tier", tier)
                .claim("verified", verified)
                // Per-user session epoch. JwtFilter rejects tokens whose
                // value is stale relative to users.token_version — that's
                // how a new login revokes the previous device's session
                // without a per-token denylist entry.
                .claim("tokenVersion", tokenVersion);
        // Stable cross-service identifier — every downstream service uses
        // this to refer to the caller instead of the JWT subject (email),
        // which is mutable when the user edits their profile. Emitted as
        // string for JSON portability (jackson encodes UUIDs as quoted
        // strings; java.util.UUID#toString is the canonical hyphenated
        // form). Omitted for legacy callers that haven't been migrated to
        // pass a UUID yet, but every production mint path supplies it.
        if (userUuid != null) {
            builder.claim("userUuid", userUuid.toString());
        }
        // The organizer-scoping claim. For an EVENT_ORGANIZER this is their
        // own userUuid; nobody else carries it.
        // Booking-service reads this to authorize ticket scans —
        // events.tenant_user_uuid must equal the JWT's organizerUuid for
        // the scanner to be allowed to redeem a ticket on that event.
        // Same omit-when-null rule as above.
        if (organizerUuid != null) {
            builder.claim("organizerUuid", organizerUuid.toString());
        }
        // Defence-in-depth gate for the temp-password handoff. When true, every
        // service's JwtFilter (except /auth/** in user-service, which is needed
        // to actually rotate the password) returns 403 password_change_required
        // — so a leaked / intercepted temp password can't be used to call any
        // other endpoint. AuthService bumps token_version on successful
        // password rotation, so the JWT carrying this claim becomes invalid
        // immediately afterward; the user re-logs in with the new password to
        // get a fresh JWT with mustChangePassword=false. Omitted from the wire
        // (claim NOT set) when false to keep the token slim.
        if (mustChangePassword) {
            builder.claim("mustChangePassword", true);
        }
        if (phoneProof) {
            builder.claim(PHONE_PROOF_CLAIM, true);
        }
        if (country != null && !country.isBlank()) {
            builder.claim("country", country);
        }
        if (phoneNumber != null && !phoneNumber.isBlank()) {
            builder.claim("phoneNumber", phoneNumber);
        }
        // homeCountry: ISO 3166-1 alpha-2 routing key for the per-country
        // cell architecture — completely separate from the legacy `country`
        // claim above (which is free-text account metadata from
        // users.country, often blank for customers). Every service answers
        // 409 wrong_cell to a token whose homeCountry is not its own cell.
        //
        // It is the account's STORED home cell when the caller supplies one.
        // That is where the account was created: a customer's from their
        // number, while staff and shop staff are stamped with
        // this cell however foreign their phone is. Deriving it from the phone
        // alone turned a till operator with a South African number into a
        // "ZA" token that every loyalty call refused, though the account
        // lives here. With no stored value (legacy callers), the prefix
        // decides, and an unknown prefix omits the claim rather than guess.
        String routedHome = homeCountry != null && !homeCountry.isBlank()
                ? homeCountry.trim().toUpperCase(java.util.Locale.ROOT)
                : MsisdnCountryResolver.resolve(phoneNumber).orElse(null);
        if (routedHome != null) {
            builder.claim("homeCountry", routedHome);
        }
        if (merchantId != null) {
            builder.claim("merchantId", merchantId.toString());
        }
        if (shopId != null) {
            builder.claim("shopId", shopId.toString());
        }
        // Organization scope (V39). Singular on purpose: a consumer treats orgId
        // as authoritative ownership, so a session speaks for exactly one
        // business, chosen by the person (see OrganizationService).
        if (org != null && org.orgId() != null) {
            builder.claim("orgId", org.orgId().toString());
            builder.claim("orgRole", org.orgRole());
            builder.claim("products", org.products());
        }
        // Display-name claims (firstName / middleName / lastName) — emitted on:
        //   CUSTOMER       : the original use case (the FE shows the signed-in
        //                    customer's name on their own dashboard).
        //   EVENT_ORGANIZER: organizers can scan their own events directly
        //                    (small-event case); their name is what the
        //                    "already scanned by" answer shows, rather than a
        //                    login email. They also see their own name in the
        //                    FE organizer header.
        //   (Gate scanners are super-app CUSTOMER sessions; booking-service
        //   records the name their organizer typed. TEAM_MEMBER, retired by
        //   V55, used to be on this list.)
        // Other staff (MERCHANT_ADMIN, SHOP_ADMIN, SHOP_USER, SUPER_ADMIN) stay
        // omitted — their tokens don't surface a display name anywhere today,
        // and we'd rather keep them slim + less PII-exposed by default.
        // AuthService further gates this to tier >= 2 for customers (tier 1
        // names are placeholders like "Customer Pending"); JwtUtil enforces
        // the role check independently as a backstop.
        boolean emitDisplayName = roleList.contains("CUSTOMER")
                || roleList.contains("EVENT_ORGANIZER");
        if (emitDisplayName && firstName != null && !firstName.isBlank()) {
            builder.claim("firstName", firstName);
        }
        if (emitDisplayName && middleName != null && !middleName.isBlank()) {
            builder.claim("middleName", middleName);
        }
        if (emitDisplayName && lastName != null && !lastName.isBlank()) {
            builder.claim("lastName", lastName);
        }
        return applySignature(builder
                .issuer(TOKEN_ISSUER)
                .audience().add(TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expiration)))
                .compact();
    }

    /**
     * Legacy overload — preserved for callers (mainly tests) that don't supply
     * userUuid/organizerUuid/mustChangePassword. Defaults the must-change flag
     * to false so legacy tokens behave the same as before.
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country,
                                UUID userUuid, UUID organizerUuid) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country,
                userUuid, organizerUuid, false);
    }

    /**
     * Legacy overload — same shape as the original 13-arg method, preserved
     * for callers (mainly tests) that don't supply userUuid/organizerUuid.
     * Production paths call the full version above and emit both UUID claims.
     */
    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion, String country) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, country, null, null);
    }

    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId,
                                String firstName, String middleName, String lastName,
                                long tokenVersion) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, firstName, middleName, lastName, tokenVersion, null);
    }

    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber,
                                UUID merchantId, UUID shopId) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber,
                merchantId, shopId, null, null, null, 0L, null);
    }

    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber, UUID merchantId) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber, merchantId, null);
    }

    public String generateToken(String email, Collection<String> roles, Collection<String> defaultServices,
                                int tier, boolean verified, String phoneNumber) {
        return generateToken(email, roles, defaultServices, tier, verified, phoneNumber, null, null);
    }

    // Convenience overload for single-role callers (kept for tests).
    public String generateToken(String email, String role, int tier, boolean verified, String phoneNumber) {
        return generateToken(email, role == null ? List.of() : List.of(role), List.of(), tier, verified, phoneNumber, null, null);
    }

    public String generateToken(String email, String role, int tier, boolean verified) {
        return generateToken(email, role, tier, verified, null);
    }

    // --- Readers ------------------------------------------------------------
    // The claims JwtFilter reads exist twice: once over an already-verified
    // Claims (the filter verifies the access token ONCE per request through
    // parseClaims and reads every claim from that one result), and once over a
    // raw token (verifies again — for the flows that hold a token outside the
    // filter: refresh, logout, change-password, mfa/disable). The String form
    // delegates to the Claims form, so the two can never disagree.

    public String extractEmail(String token) {
        return extractEmail(getClaims(token));
    }

    public String extractEmail(Claims claims) {
        return claims.getSubject();
    }

    public List<String> extractRoles(String token) {
        return extractRoles(getClaims(token));
    }

    public List<String> extractRoles(Claims claims) {
        return stringList(claims.get("roles"));
    }

    private static List<String> stringList(Object raw) {
        if (raw instanceof Collection<?> c) {
            List<String> out = new ArrayList<>();
            for (Object o : c) {
                if (o != null) out.add(o.toString());
            }
            return out;
        }
        return Collections.emptyList();
    }

    /**
     * The {@code perms} claim (V35), or an empty list for a token minted before
     * it existed.
     *
     * <p>Empty is the safe default: such a token authorizes through
     * {@code hasRole} exactly as it did before, so tokens already in flight
     * during a rolling deploy keep working and simply pick up permissions on
     * their next refresh.
     */
    public List<String> extractPermissions(String token) {
        return extractPermissions(getClaims(token));
    }

    public List<String> extractPermissions(Claims claims) {
        return stringList(claims.get("perms"));
    }

    public List<String> extractServices(String token) {
        return extractServices(getClaims(token));
    }

    public List<String> extractServices(Claims claims) {
        return stringList(claims.get("services"));
    }

    public Integer extractTier(String token) {
        return extractTier(getClaims(token));
    }

    public Integer extractTier(Claims claims) {
        return claims.get("tier", Integer.class);
    }

    /**
     * Per-user session epoch. JwtFilter compares this against
     * {@code users.token_version} on each authenticated request; a stale
     * value means a newer login has invalidated this token.
     *
     * <p>Returns {@code 0L} when the claim is missing or unparseable —
     * matches the column default so a token minted before the migration
     * landed (or by a test helper using a shorter generateToken overload)
     * still passes the check on the first request after deploy. The next
     * login bumps the user's column to 1 and any stale tokens are
     * invalidated from then on.
     */
    public long extractTokenVersion(String token) {
        return extractTokenVersion(getClaims(token));
    }

    public long extractTokenVersion(Claims claims) {
        Object raw = claims.get("tokenVersion");
        if (raw instanceof Number n) return n.longValue();
        if (raw == null) return 0L;
        try {
            return Long.parseLong(raw.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** Optional display-name claim. Emitted for CUSTOMER and
     *  EVENT_ORGANIZER tokens (see {@code generateToken} doc); {@code null}
     *  for other staff tokens or tier-1 customers with placeholder names. */
    public String extractFirstName(String token) {
        return getClaims(token).get("firstName", String.class);
    }

    public String extractMiddleName(String token) {
        return getClaims(token).get("middleName", String.class);
    }

    public String extractLastName(String token) {
        return getClaims(token).get("lastName", String.class);
    }

    public Boolean extractVerified(String token) {
        return extractVerified(getClaims(token));
    }

    public Boolean extractVerified(Claims claims) {
        return claims.get("verified", Boolean.class);
    }

    public String extractPhoneNumber(String token) {
        return getClaims(token).get("phoneNumber", String.class);
    }

    public String extractCountry(String token) {
        return getClaims(token).get("country", String.class);
    }

    /**
     * ISO 3166-1 alpha-2 country code derived from the MSISDN at mint
     * time (e.g. {@code ZW}, {@code KE}). Routing key for the multi-cell
     * deployment model — every service can read it from the verified
     * token without a database lookup. Returns {@code null} for tokens
     * minted before this claim landed, for users with no phone number
     * (staff tokens), or for MSISDNs whose prefix isn't an InnBucks
     * target market. Callers must treat null as "country unknown" —
     * never as a fallback to a default cell.
     */
    public String extractHomeCountry(String token) {
        return extractHomeCountry(getClaims(token));
    }

    public String extractHomeCountry(Claims claims) {
        return claims.get("homeCountry", String.class);
    }

    public UUID extractMerchantId(String token) {
        return extractUuidClaim(token, "merchantId");
    }

    public UUID extractShopId(String token) {
        return extractUuidClaim(token, "shopId");
    }

    /** Stable cross-service identifier for the caller. Null on tokens minted before V20. */
    public UUID extractUserUuid(String token) {
        return extractUuidClaim(token, "userUuid");
    }

    public UUID extractUserUuid(Claims claims) {
        return uuidClaim(claims, "userUuid");
    }

    /**
     * True when the JWT carries the {@code mustChangePassword} claim. Every
     * service's JwtFilter enforces this: tokens with the flag set may not call
     * anything beyond the password-rotation endpoints (in user-service,
     * {@code /auth/**} is excluded from the filter so /auth/change-password
     * and /auth/logout still work). Returns false when the claim is absent
     * or unparseable — pre-claim tokens behave as if the flag is off.
     */
    public boolean extractMustChangePassword(String token) {
        try {
            return extractMustChangePassword(getClaims(token));
        } catch (Exception e) {
            return false;
        }
    }

    /** FC-90: true only for a session proved by a phone alone; see {@link #PHONE_PROOF_CLAIM}. */
    public boolean extractPhoneProof(Claims claims) {
        return Boolean.TRUE.equals(claims.get(PHONE_PROOF_CLAIM, Boolean.class));
    }

    public boolean extractMustChangePassword(Claims claims) {
        try {
            Boolean v = claims.get("mustChangePassword", Boolean.class);
            return Boolean.TRUE.equals(v);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Organizer-scoping identifier. Equal to {@link #extractUserUuid(String)}
     * for an EVENT_ORGANIZER. Null on tokens minted before V20 and for every
     * other role (CUSTOMER, MERCHANT_ADMIN, etc.).
     */
    public UUID extractOrganizerUuid(String token) {
        return extractUuidClaim(token, "organizerUuid");
    }

    public UUID extractOrganizerUuid(Claims claims) {
        return uuidClaim(claims, "organizerUuid");
    }

    /** The {@code orgId} claim (V39): the organization the session acts for. */
    public UUID extractOrganizationId(String token) {
        return extractUuidClaim(token, "orgId");
    }

    public UUID extractOrganizationId(Claims claims) {
        return uuidClaim(claims, "orgId");
    }

    private UUID extractUuidClaim(String token, String name) {
        return uuidClaim(getClaims(token), name);
    }

    private static UUID uuidClaim(Claims claims, String name) {
        String raw = claims.get(name, String.class);
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public Date extractExpiration(String token) {
        return getClaims(token).getExpiration();
    }

    public boolean isTokenValid(String token) {
        try {
            getClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            // A null or empty token is jjwt's IllegalArgumentException, not a
            // JwtException: it is just as invalid (fleet-contracts/jwt-verification.json).
            return false;
        }
    }

    /**
     * FC-94: user-service marks a refresh token with {@code type=refresh} and
     * signs it with the same key, issuer and audience as an access token. It
     * is never an access token: it carries no {@code userUuid}, so the
     * token-version revocation never reaches it, and it lives for days.
     * Every JwtFilter refuses it.
     */
    public static boolean isRefreshToken(Claims claims) {
        return claims != null && TOKEN_TYPE_REFRESH.equals(claims.get("type"));
    }

    /**
     * At most this many characters (fleet-contracts/jwt-verification.json,
     * version 2). The fleet's largest token, a SUPER_ADMIN's with every
     * permission spelled out and an RS256 signature, is a few kilobytes.
     */
    static final int MAX_TOKEN_LENGTH = 8192;
    private static final java.util.regex.Pattern COMPACT_JWS =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
    private static final String BASE64URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    /**
     * One token, one spelling (2026-12-17, fleet-contracts/jwt-verification.json
     * version 2): exactly three base64url segments, at most
     * {@value #MAX_TOKEN_LENGTH} characters, each segment canonical (the unused
     * low bits of its last character zero, and never a length jjwt would have
     * to guess at). jjwt accepted a token with {@code ~}, {@code =}, {@code +/}
     * appended or its last character spelled differently, so one token had any
     * number of spellings: a separate logout-denylist hash and a separate
     * limiter bucket for each. Checked before anything is parsed, and answered
     * as the same "invalid token" as any other malformed one.
     */
    static boolean hasOneSpelling(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH || !COMPACT_JWS.matcher(token).matches()) {
            return false;
        }
        int start = 0;
        while (true) {
            int dot = token.indexOf('.', start);
            int end = dot < 0 ? token.length() : dot;
            if (!canonicalSegment(token, start, end)) return false;
            if (dot < 0) return true;
            start = dot + 1;
        }
    }

    private static boolean canonicalSegment(String token, int from, int to) {
        int length = to - from;
        if (length == 0) return true; // only the third: an unsigned token, which the parser refuses
        switch (length % 4) {
            case 0:
                return true;
            case 1:
                return false; // no whole byte in the last character: not base64url at all
            case 2:
                return (BASE64URL.indexOf(token.charAt(to - 1)) & 0x0F) == 0;
            default:
                return (BASE64URL.indexOf(token.charAt(to - 1)) & 0x03) == 0;
        }
    }

    /**
     * Verifies the token — signature under the key its own {@code alg} header
     * selects ({@link #keyLocator}: RS* → the configured public key, else the
     * HS256 secret), {@code iss}, {@code aud} and expiry — and returns its
     * claims. Throws {@link JwtException} (or {@link IllegalArgumentException}
     * for a blank token) when any of that fails.
     *
     * <p>This is the ONE place a token is parsed. {@link JwtFilter} calls it
     * once per request and reads every claim from the result; the String
     * readers call it each time they are used, so they are for tokens held
     * outside the filter only. {@code JwtFilterParseOnceTest} counts calls here
     * to pin "exactly once per request".
     */
    public Claims parseClaims(String token) {
        if (token != null && !token.isEmpty() && !hasOneSpelling(token)) {
            throw new io.jsonwebtoken.MalformedJwtException("not a compact JWS in its one spelling");
        }
        ensureKeyMaterial();
        return Jwts.parser()
                .keyLocator(keyLocator)
                .requireIssuer(TOKEN_ISSUER)
                .requireAudience(TOKEN_AUDIENCE)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private Claims getClaims(String token) {
        return parseClaims(token);
    }
}
