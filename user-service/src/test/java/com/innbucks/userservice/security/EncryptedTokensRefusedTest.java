package com.innbucks.userservice.security;

import com.innbucks.userservice.config.MfaProperties;
import com.innbucks.userservice.devicesecurity.DeviceSecurityProperties;
import com.innbucks.userservice.devicesecurity.LoginTicketSigner;
import com.innbucks.userservice.repository.UserRepository;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.io.CompressionAlgorithm;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * An ENCRYPTED token (a JWE, five parts) is refused by every token this service
 * reads: its own sessions, the app's sign-in assertion, the support portal's
 * note, the login ticket and the 2FA token. {@link JwtUtil} refuses it before
 * jjwt sees it; the other four hold no key to decrypt with, so nothing in it is
 * ever unpacked, even when it was made for the key they verify with.
 *
 * <p>{@code osv-scanner.toml} and {@code .trivyignore} waive CVE-2026-142242
 * (jjwt unpacks an encrypted token's payload with no size limit; no release
 * fixes it yet) because nothing here ever accepts such a token. This is the test
 * they name: if it has to change, the waivers go first.
 */
class EncryptedTokensRefusedTest {

    private static final String SECRET = "test-test-test-test-test-test-test-test";
    private static final int UNPACKED = 1_000_000;

    private final KeyPair keys = Jwts.SIG.RS256.keyPair().build();
    private final String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());

    /** Made for {@link #keys}: short on the wire, and whoever holds the private key reads it in full. */
    private String encrypted(CompressionAlgorithm zip, String issuer, String audience) {
        String token = Jwts.builder()
                .id("0123456789abcdef")
                .subject("+263771234567")
                .issuer(issuer)
                .audience().add(audience).and()
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("padding", "0".repeat(UNPACKED))
                .compressWith(zip)
                .encryptWith(keys.getPublic(), Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A256GCM)
                .compact();
        assertTrue(token.length() < 8192, "refused for its shape, not its length");
        assertEquals(UNPACKED, Jwts.parser().decryptWith(keys.getPrivate()).build()
                .parseEncryptedClaims(token).getPayload().get("padding", String.class).length());
        return token;
    }

    @Test
    void asASessionToken_isRefused_beforeTheLibrarySeesIt() {
        JwtUtil verifier = new JwtUtil();
        ReflectionTestUtils.setField(verifier, "secret", SECRET);
        ReflectionTestUtils.setField(verifier, "publicKeyPem", publicKey);
        verifier.initKeyMaterial();

        for (CompressionAlgorithm zip : List.of(Jwts.ZIP.DEF, Jwts.ZIP.GZIP)) {
            String token = encrypted(zip, JwtUtil.TOKEN_ISSUER, JwtUtil.TOKEN_AUDIENCE);
            assertFalse(verifier.isTokenValid(token), zip.getId());
            assertEquals("not a compact JWS in its one spelling",
                    assertThrows(MalformedJwtException.class, () -> verifier.parseClaims(token)).getMessage());
        }
    }

    @Test
    void asAPartnersAssertion_isRefused() {
        FederationAssertionVerifier app = new FederationAssertionVerifier(publicKey, "", "partner", "innbucks-foundry", 300);
        app.parseKeys();
        SupportPortalAssertionVerifier portal = new SupportPortalAssertionVerifier(publicKey, "", "portal", 60);
        portal.parseKeys();

        for (CompressionAlgorithm zip : List.of(Jwts.ZIP.DEF, Jwts.ZIP.GZIP)) {
            assertThrows(FederationAssertionVerifier.AssertionInvalidException.class,
                    () -> app.verify(encrypted(zip, "partner", "innbucks-foundry")));
            assertThrows(SupportPortalAssertionVerifier.NoteInvalidException.class,
                    () -> portal.verify(encrypted(zip, "portal", SupportPortalAssertionVerifier.AUDIENCE)));
        }
    }

    @Test
    void asALoginTicket_isRefused_thoughTheSignerHoldsThePrivateKey() {
        DeviceSecurityProperties.Ticket config = new DeviceSecurityProperties.Ticket();
        config.setPrivateKey(Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
        LoginTicketSigner signer = new LoginTicketSigner(config, Clock.systemUTC());

        for (CompressionAlgorithm zip : List.of(Jwts.ZIP.DEF, Jwts.ZIP.GZIP)) {
            String token = encrypted(zip, config.getIssuer(), config.getAudience());
            assertEquals("ticket rejected: UnsupportedJwtException",
                    assertThrows(IllegalArgumentException.class, () -> signer.verifyTicket(token)).getMessage());
        }
    }

    @Test
    void asA2faToken_isRefused() {
        UserRepository users = mock(UserRepository.class);
        MfaTokenService mfa = new MfaTokenService(SECRET, new MfaProperties(), users);

        for (CompressionAlgorithm zip : List.of(Jwts.ZIP.DEF, Jwts.ZIP.GZIP)) {
            assertThrows(MfaTokenService.InvalidMfaTokenException.class,
                    () -> mfa.verify(encrypted(zip, "x", "y"), MfaTokenService.Purpose.LOGIN_MFA));
        }
        verifyNoInteractions(users);
    }
}
