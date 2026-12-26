package com.innbucks.bookingservice.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.io.CompressionAlgorithm;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An ENCRYPTED token (a JWE, five parts) is refused before jjwt sees it, even
 * one made for this service's own public key.
 *
 * <p>{@code osv-scanner.toml} and {@code .trivyignore} waive CVE-2026-142242
 * (jjwt unpacks an encrypted token's payload with no size limit; no release
 * fixes it yet) because nothing here ever accepts such a token. This is the test
 * they name: if it has to change, the waivers go first.
 */
class EncryptedTokensRefusedTest {

    private static final int UNPACKED = 1_000_000;

    @Test
    void aPackedEncryptedToken_isRefused_beforeTheLibrarySeesIt() {
        KeyPair keys = Jwts.SIG.RS256.keyPair().build();
        JwtUtil verifier = new JwtUtil();
        ReflectionTestUtils.setField(verifier, "secret", "test-test-test-test-test-test-test-test");
        ReflectionTestUtils.setField(verifier, "publicKeyPem",
                Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()));
        verifier.initKeyMaterial();

        for (CompressionAlgorithm zip : List.of(Jwts.ZIP.DEF, Jwts.ZIP.GZIP)) {
            String token = Jwts.builder()
                    .subject("someone@example.com")
                    .issuer(JwtUtil.TOKEN_ISSUER)
                    .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                    .expiration(Date.from(Instant.now().plusSeconds(60)))
                    .claim("padding", "0".repeat(UNPACKED))
                    .compressWith(zip)
                    .encryptWith(keys.getPublic(), Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A256GCM)
                    .compact();

            // A real one: short on the wire, and whoever holds the private key reads it in full.
            assertTrue(token.length() < 8192, "refused for its shape, not its length");
            assertEquals(UNPACKED, Jwts.parser().decryptWith(keys.getPrivate()).build()
                    .parseEncryptedClaims(token).getPayload().get("padding", String.class).length());

            assertFalse(verifier.isTokenValid(token), zip.getId());
            assertEquals("not a compact JWS in its one spelling",
                    assertThrows(MalformedJwtException.class, () -> verifier.parseClaims(token)).getMessage());
        }
    }
}
