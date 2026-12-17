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
import java.util.Set;

/**
 * Verifies a federated-login assertion: a short-lived, phone-scoped token signed
 * by the InnBucks middleware saying "the owner of this number just authenticated
 * with me". It is the proof {@code POST /auth/exchange} trades for a fleet
 * CUSTOMER session.
 *
 * <p>This is the loyalty service's {@code RegistrationAssertionVerifier}
 * contract, carried into user-service unchanged so the middleware signs ONE
 * assertion shape for the whole fleet. Keep the two in lock-step.
 *
 * <p>This service holds only the PUBLIC key. That is the point of choosing a
 * signature over a shared key — there is no credential here that, if this
 * service or its config leaked, would let anyone mint a customer session. The
 * corresponding private key never leaves the middleware.
 *
 * <p>Every check below exists to stop a specific attack:
 * <ul>
 *   <li><b>Asymmetric algorithms only.</b> The locator returns a
 *       {@link PublicKey} and the algorithm is allow-listed to the RSA and
 *       ECDSA families. jjwt refuses to verify an HMAC token against a
 *       PublicKey, which kills the classic alg-confusion attack (re-sign with
 *       HS256 using the public key bytes as the secret); the allow-list also
 *       rejects {@code alg: none}.</li>
 *   <li><b>Issuer and audience are required.</b> A token minted for some other
 *       relying party — the loyalty registration assertion included, which
 *       carries a different audience on purpose — must not double as a login.</li>
 *   <li><b>Bounded lifetime.</b> {@code exp - iat} may not exceed
 *       {@code max-ttl-seconds}. Without it the middleware could mint a
 *       ten-year assertion, and a single capture would be a permanent login.</li>
 *   <li><b>{@code jti} and {@code iat} are required</b> so
 *       {@code FederatedLoginService} can hold every assertion to its
 *       one-use replay guard.</li>
 *   <li><b>{@code iat} may not be in the future</b> beyond the
 *       {@link #CLOCK_SKEW_SECONDS} skew (FC-85, 2026-12-08). jjwt checks only
 *       {@code exp} and {@code nbf}, so an assertion dated a year ahead with a
 *       five-minute life was accepted and stayed usable until then. Loyalty's
 *       {@code RegistrationAssertionVerifier} (InnRewards) is this contract's
 *       twin and needs the same check.</li>
 * </ul>
 *
 * <p>A second, "previous" public key can be configured so a key rotation has an
 * overlap window instead of a cliff: both are tried, current first. Only a
 * SIGNATURE mismatch moves on to the previous key. A token the current key
 * signed but whose claims fail (expired, wrong audience) is refused outright,
 * and so is one neither key signed. The assertion carries no {@code kid}, so
 * trying each key is the only way to tell which one signed it.
 */
@Component
public class FederationAssertionVerifier {

    /** The clock skew allowed on {@code exp} and on a future {@code iat}. */
    public static final long CLOCK_SKEW_SECONDS = 30;

    /** Signature algorithms we accept. Asymmetric only — see the class javadoc. */
    private static final Set<String> ALLOWED_ALGS = Set.of("RS256", "RS384", "RS512", "ES256", "ES384", "ES512");

    private final String publicKeyPem;
    private final String previousPublicKeyPem;
    private final String issuer;
    private final String audience;
    private final long maxTtlSeconds;

    private PublicKey currentKey;
    private PublicKey previousKey;

    public FederationAssertionVerifier(
            @Value("${auth.federation.public-key:}") String publicKeyPem,
            @Value("${auth.federation.previous-public-key:}") String previousPublicKeyPem,
            @Value("${auth.federation.issuer:innbucks-middleware}") String issuer,
            @Value("${auth.federation.audience:innbucks-foundry}") String audience,
            @Value("${auth.federation.max-ttl-seconds:300}") long maxTtlSeconds) {
        this.publicKeyPem = publicKeyPem;
        this.previousPublicKeyPem = previousPublicKeyPem;
        this.issuer = issuer;
        this.audience = audience;
        this.maxTtlSeconds = maxTtlSeconds;
    }

    /**
     * Parses the configured keys at boot so an unusable key fails fast, rather
     * than at the first real login. Also callable directly so plain-{@code new}
     * unit tests work without a Spring lifecycle. Idempotent.
     */
    @PostConstruct
    public void parseKeys() {
        this.currentKey = parseIfPresent(publicKeyPem, "auth.federation.public-key");
        this.previousKey = parseIfPresent(previousPublicKeyPem, "auth.federation.previous-public-key");
    }

    /** True when at least one usable verification key is configured. */
    public boolean isConfigured() {
        return currentKey != null || previousKey != null;
    }

    /** The lifetime ceiling, so the replay guard can size its own window to it. */
    public long maxTtlSeconds() {
        return maxTtlSeconds;
    }

    /**
     * Verifies the assertion and returns what it proves.
     *
     * @throws AssertionInvalidException on ANY failure. The caller turns every
     *         one into the same opaque 401 — telling an attacker which check
     *         failed is free help.
     */
    public VerifiedAssertion verify(String compactJws) {
        if (compactJws == null || compactJws.isBlank()) {
            throw new AssertionInvalidException("empty assertion");
        }
        if (!isConfigured()) {
            throw new AssertionInvalidException("no verification key configured");
        }
        Claims claims = null;
        Exception refusal = null;
        for (PublicKey key : keysCurrentFirst()) {
            try {
                claims = parse(compactJws, key);
                break;
            } catch (SignatureException e) {
                // Not this key's signature (or not an allowed algorithm): try the next one.
                refusal = e;
            } catch (Exception e) {
                // Not a signature refusal: the claims failed (this key verified the
                // signature, and another key cannot change that), or the token was
                // malformed before any signature was looked at. Only jjwt's claim
                // refusals come after the signature check.
                throw new AssertionInvalidException("signature or claims rejected: " + e.getClass().getSimpleName(),
                        e instanceof io.jsonwebtoken.ClaimJwtException);
            }
        }
        if (claims == null) {
            throw new AssertionInvalidException("signature or claims rejected: "
                    + (refusal == null ? "no key" : refusal.getClass().getSimpleName()));
        }

        String subject = claims.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new AssertionInvalidException("no subject", true);
        }
        String jti = claims.getId();
        if (jti == null || jti.isBlank()) {
            throw new AssertionInvalidException("no jti", true);
        }
        if (claims.getIssuedAt() == null || claims.getExpiration() == null) {
            throw new AssertionInvalidException("iat and exp are both required", true);
        }
        Instant issuedAt = claims.getIssuedAt().toInstant();
        Instant expiresAt = claims.getExpiration().toInstant();
        long ttl = expiresAt.getEpochSecond() - issuedAt.getEpochSecond();
        // exp at or before iat is no lifetime at all; the support-portal verifier
        // refused it already, this one accepted it (fleet-contracts/assertion-verifier.json).
        if (ttl <= 0) {
            throw new AssertionInvalidException("exp is not after iat", true);
        }
        if (ttl > maxTtlSeconds) {
            throw new AssertionInvalidException("lifetime " + ttl + "s exceeds the permitted " + maxTtlSeconds + "s",
                    true);
        }
        // jjwt never looks at iat: a post-dated assertion would otherwise be
        // accepted with any lifetime of its choosing, measured from a future iat.
        if (issuedAt.isAfter(Instant.now().plusSeconds(CLOCK_SKEW_SECONDS))) {
            throw new AssertionInvalidException("iat is in the future", true);
        }
        return new VerifiedAssertion(subject, issuedAt, expiresAt, jti);
    }

    /**
     * What a valid assertion proves: this phone, asserted at this instant, good
     * until this instant, under this token id. Nothing else from the token is
     * trusted or carried forward — in particular no name, role or account id
     * the middleware might also have stamped.
     */
    public record VerifiedAssertion(String phoneNumber, Instant assertedAt, Instant expiresAt, String jti) {}

    /**
     * Any reason an assertion was not accepted. Never shown to the caller.
     *
     * <p>{@link #signatureVerified()} says whether the refusal came AFTER one of
     * the configured keys verified the signature (a claim refused: expired, wrong
     * issuer or audience, a lifetime too long, no jti). Only those are evidence the
     * middleware signed it; a malformed token or a signature no key verifies is
     * junk anyone can send, which the caller counts rather than audits.
     */
    public static class AssertionInvalidException extends RuntimeException {
        private final boolean signatureVerified;

        public AssertionInvalidException(String message) {
            this(message, false);
        }

        public AssertionInvalidException(String message, boolean signatureVerified) {
            super(message);
            this.signatureVerified = signatureVerified;
        }

        public boolean signatureVerified() {
            return signatureVerified;
        }
    }

    private Claims parse(String compactJws, PublicKey key) {
        return Jwts.parser()
                .keyLocator(allowListedKeyLocator(key))
                .requireIssuer(issuer)
                .requireAudience(audience)
                .clockSkewSeconds(CLOCK_SKEW_SECONDS)
                .build()
                .parseSignedClaims(compactJws)
                .getPayload();
    }

    /** The configured keys, current first. Never empty once {@link #isConfigured()} holds. */
    private List<PublicKey> keysCurrentFirst() {
        List<PublicKey> keys = new ArrayList<>(2);
        if (currentKey != null) keys.add(currentKey);
        if (previousKey != null) keys.add(previousKey);
        return keys;
    }

    /**
     * Returns the verification key only for an allow-listed asymmetric
     * algorithm. Same lambda shape as {@code JwtUtil}'s locator.
     *
     * <p>Refusing here, rather than letting jjwt select a key and fail later,
     * means a symmetric or unsigned token never reaches a comparison against key
     * material at all.
     */
    private static Locator<Key> allowListedKeyLocator(PublicKey key) {
        return (Header header) -> {
            if (!(header instanceof ProtectedHeader ph)) {
                throw new SignatureException("unsigned assertion");
            }
            String alg = ph.getAlgorithm();
            if (alg == null || !ALLOWED_ALGS.contains(alg)) {
                throw new SignatureException("unsupported assertion algorithm: " + alg);
            }
            return key;
        };
    }

    private static PublicKey parseIfPresent(String pem, String propertyName) {
        if (pem == null || pem.isBlank()) {
            return null;
        }
        try {
            // A PEM kept on one line in an env file or a k8s Secret carries its line
            // breaks as literal two-character "\n" escapes. A backslash is not Base64, so
            // left in, it failed the boot; drop the escapes before the armour and whitespace.
            byte[] der = Base64.getDecoder().decode(
                    pem.replace("\\n", "").replace("\\r", "")
                            .replaceAll("-----BEGIN [^-]+-----", "")
                            .replaceAll("-----END [^-]+-----", "")
                            .replaceAll("\\s", ""));
            // Mirrors JwtUtil.parseRsaPublicKey. RSA covers the RS* algorithms;
            // an EC key would need a KeyFactory for "EC" — add it the day the
            // middleware actually signs ES*, rather than guessing now.
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            // Fail the boot. A key that cannot be parsed would otherwise present
            // as "every login is invalid", which reads like the middleware's
            // fault and is not.
            throw new IllegalStateException("Invalid " + propertyName + " (expected an X.509 / SubjectPublicKeyInfo PEM)", e);
        }
    }
}
