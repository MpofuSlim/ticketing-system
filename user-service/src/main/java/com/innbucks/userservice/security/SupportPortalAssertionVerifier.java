package com.innbucks.userservice.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Header;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.Locator;
import io.jsonwebtoken.ProtectedHeader;
import io.jsonwebtoken.security.SignatureException;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.Key;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Verifies the agent note the bank's support portal signs for every token
 * exchange (FC-61): a compact RS256/RS384/RS512 JWS, signed with the bank's
 * private key, of which InnBucks holds only the public half.
 *
 * <p>Claims: {@code iss} (configured), {@code aud} = {@code innbucks-support},
 * {@code sub} = the agent's id in the bank's own system, {@code jti}, {@code iat},
 * {@code exp} (lifetime at most {@code support.portal.assertion.max-ttl-seconds},
 * 60), {@code name}, {@code role} ({@code AGENT} or {@code SUPERVISOR}), optional
 * {@code fraudDesk} (boolean), {@code email} and {@code phone} (the agent's own,
 * for the support self-action rule).
 *
 * <p>Shaped like {@link FederationAssertionVerifier}: algorithm allow-list,
 * current and previous key for rotation, 30 s skew, a malformed key fails the
 * boot. Single use ({@code jti}) is the caller's job, in Redis.
 *
 * <p>FC-85 (2026-12-08): an {@code iat} more than the skew in the future is
 * refused ({@code iat_future}). jjwt checks only {@code exp} and {@code nbf}, so a
 * note dated a year ahead with a 60-second life was accepted, and stayed usable
 * (once) until then: a note captured or pre-signed today would sign an agent in
 * months later. The {@code name} is cleaned like an admin note
 * ({@link com.innbucks.userservice.service.MfaService#cleanNote}: markup
 * stripped, entities decoded and re-checked for control and bidi characters),
 * because it becomes the account's display name in the console and the audit.
 */
@Component
public class SupportPortalAssertionVerifier {

    public static final String AUDIENCE = "innbucks-support";
    private static final Set<String> ALLOWED_ALGS = Set.of("RS256", "RS384", "RS512");
    private static final Pattern AGENT_ID = Pattern.compile("^[a-z0-9._-]{1,64}$");
    private static final int MAX_NAME = 100;
    private static final int MAX_EMAIL = 254;
    private static final int MAX_PHONE = 20;
    /** The clock skew allowed on {@code exp} and on {@code iat}, the same 30 s as the federation verifier. */
    static final long CLOCK_SKEW_SECONDS = FederationAssertionVerifier.CLOCK_SKEW_SECONDS;

    private final String publicKeyPem;
    private final String previousPublicKeyPem;
    private final String issuer;
    private final long maxTtlSeconds;

    private PublicKey currentKey;
    private PublicKey previousKey;

    public SupportPortalAssertionVerifier(
            @Value("${support.portal.assertion.public-key:}") String publicKeyPem,
            @Value("${support.portal.assertion.previous-public-key:}") String previousPublicKeyPem,
            @Value("${support.portal.assertion.issuer:bank-support-portal}") String issuer,
            @Value("${support.portal.assertion.max-ttl-seconds:60}") long maxTtlSeconds) {
        this.publicKeyPem = publicKeyPem;
        this.previousPublicKeyPem = previousPublicKeyPem;
        this.issuer = issuer;
        this.maxTtlSeconds = maxTtlSeconds;
    }

    @PostConstruct
    public void parseKeys() {
        this.currentKey = parseIfPresent(publicKeyPem, "support.portal.assertion.public-key");
        this.previousKey = parseIfPresent(previousPublicKeyPem, "support.portal.assertion.previous-public-key");
    }

    public boolean isConfigured() {
        return currentKey != null || previousKey != null;
    }

    /** An agent's role as the bank asserts it. */
    public enum Role { AGENT, SUPERVISOR }

    /**
     * What the note says, checked. {@code agentId} is lower-cased; {@code email}
     * and {@code phone} are trimmed and may be null.
     */
    public record AgentNote(String agentId, String name, Role role, boolean fraudDesk,
                            String email, String phone, String jti, Instant expiresAt) {}

    public static class NoteInvalidException extends RuntimeException {
        public NoteInvalidException(String reason) {
            super(reason);
        }
    }

    public AgentNote verify(String compactJws) {
        if (compactJws == null || compactJws.isBlank()) {
            throw new NoteInvalidException("empty");
        }
        if (compactJws.length() > 8192) {
            throw new NoteInvalidException("too_long");
        }
        if (!isConfigured()) {
            throw new NoteInvalidException("no_key");
        }
        Claims claims = null;
        for (PublicKey key : keysCurrentFirst()) {
            try {
                claims = parse(compactJws.trim(), key);
                break;
            } catch (SignatureException e) {
                // Not this key's signature, or a refused algorithm: try the next key.
            } catch (Exception e) {
                // This key verified the signature, so the claims are what failed.
                throw new NoteInvalidException("claims_" + e.getClass().getSimpleName());
            }
        }
        if (claims == null) {
            throw new NoteInvalidException("signature");
        }

        String sub = claims.getSubject();
        if (sub == null) throw new NoteInvalidException("no_sub");
        String agentId = sub.trim().toLowerCase(Locale.ROOT);
        if (!AGENT_ID.matcher(agentId).matches()) throw new NoteInvalidException("bad_sub");

        String jti = claims.getId();
        if (jti == null || jti.isBlank() || jti.length() > 200) throw new NoteInvalidException("no_jti");

        if (claims.getIssuedAt() == null || claims.getExpiration() == null) {
            throw new NoteInvalidException("no_iat_exp");
        }
        Instant issuedAt = claims.getIssuedAt().toInstant();
        Instant expiresAt = claims.getExpiration().toInstant();
        long ttl = expiresAt.getEpochSecond() - issuedAt.getEpochSecond();
        if (ttl <= 0 || ttl > maxTtlSeconds) throw new NoteInvalidException("ttl");
        // A post-dated note: jjwt never looks at iat. Within the skew is a clock
        // a few seconds ahead of ours; beyond it is a note signed for later.
        if (issuedAt.isAfter(Instant.now().plusSeconds(CLOCK_SKEW_SECONDS))) {
            throw new NoteInvalidException("iat_future");
        }

        String rawName = text(claims.get("name"));
        String name = rawName == null ? null : com.innbucks.userservice.service.MfaService.cleanNote(rawName);
        if (name == null || name.length() > MAX_NAME) throw new NoteInvalidException("bad_name");

        Role role;
        try {
            String r = text(claims.get("role"));
            role = Role.valueOf(r == null ? "" : r.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new NoteInvalidException("bad_role");
        }

        Object fraud = claims.get("fraudDesk");
        if (fraud != null && !(fraud instanceof Boolean)) throw new NoteInvalidException("bad_fraud_desk");
        boolean fraudDesk = Boolean.TRUE.equals(fraud);

        String email = text(claims.get("email"));
        if (email != null && (email.length() > MAX_EMAIL || !email.contains("@"))) {
            throw new NoteInvalidException("bad_email");
        }
        String phone = text(claims.get("phone"));
        if (phone != null && phone.length() > MAX_PHONE) throw new NoteInvalidException("bad_phone");

        return new AgentNote(agentId, name, role, fraudDesk,
                email == null ? null : email.toLowerCase(Locale.ROOT), phone, jti, expiresAt);
    }

    /** A claim as trimmed, single-line text; null when absent, blank or not a string. */
    private static String text(Object value) {
        if (!(value instanceof String s)) return null;
        String t = s.strip();
        if (t.isEmpty()) return null;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) {
                return null;
            }
        }
        return t;
    }

    private Claims parse(String compactJws, PublicKey key) {
        return Jwts.parser()
                .keyLocator(allowListedKeyLocator(key))
                .requireIssuer(issuer)
                .requireAudience(AUDIENCE)
                .clockSkewSeconds(CLOCK_SKEW_SECONDS)
                .build()
                .parseSignedClaims(compactJws)
                .getPayload();
    }

    private List<PublicKey> keysCurrentFirst() {
        List<PublicKey> keys = new ArrayList<>(2);
        if (currentKey != null) keys.add(currentKey);
        if (previousKey != null) keys.add(previousKey);
        return keys;
    }

    private static Locator<Key> allowListedKeyLocator(PublicKey key) {
        return (Header header) -> {
            if (!(header instanceof ProtectedHeader ph)) {
                throw new SignatureException("unsigned note");
            }
            String alg = ph.getAlgorithm();
            if (alg == null || !ALLOWED_ALGS.contains(alg)) {
                throw new SignatureException("unsupported algorithm: " + alg);
            }
            return key;
        };
    }

    private static PublicKey parseIfPresent(String pem, String propertyName) {
        if (pem == null || pem.isBlank()) return null;
        try {
            // One-line PEMs in env files carry their breaks as literal "\n"
            // escapes; drop them before Base64 (the federation key's lesson).
            byte[] der = Base64.getDecoder().decode(
                    pem.replace("\\n", "").replace("\\r", "")
                            .replaceAll("-----BEGIN [^-]+-----", "")
                            .replaceAll("-----END [^-]+-----", "")
                            .replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("Invalid " + propertyName
                    + " (expected an X.509 / SubjectPublicKeyInfo RSA PEM)", e);
        }
    }
}
