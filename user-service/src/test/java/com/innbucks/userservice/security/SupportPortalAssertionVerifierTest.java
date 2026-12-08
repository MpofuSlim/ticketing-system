package com.innbucks.userservice.security;

import com.innbucks.userservice.security.SupportPortalAssertionVerifier.AgentNote;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier.NoteInvalidException;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier.Role;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FC-61: the bank portal's signed agent note. */
class SupportPortalAssertionVerifierTest {

    static final String ISSUER = "bank-support-portal";

    static KeyPair bank;
    static KeyPair stranger;

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        bank = gen.generateKeyPair();
        stranger = gen.generateKeyPair();
    }

    static SupportPortalAssertionVerifier verifier() {
        SupportPortalAssertionVerifier v = new SupportPortalAssertionVerifier(
                FederationAssertionVerifierTest.pem(bank.getPublic()), "", ISSUER, 60);
        v.parseKeys();
        return v;
    }

    /** A valid note; {@code tweak} changes what the test is about. */
    static String note(PrivateKey key, Consumer<JwtBuilder> tweak) {
        Instant now = Instant.now();
        JwtBuilder b = Jwts.builder()
                .issuer(ISSUER)
                .audience().add(SupportPortalAssertionVerifier.AUDIENCE).and()
                .subject("AG-1042")
                .id("note-" + System.nanoTime())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(60)))
                .claims(Map.of("name", "Tariro Moyo", "role", "AGENT",
                        "email", "Tariro.Moyo@Bank.example", "phone", "0771234567"));
        tweak.accept(b);
        return b.signWith(key, Jwts.SIG.RS256).compact();
    }

    static String validNote() {
        return note(bank.getPrivate(), b -> { });
    }

    @Test
    @DisplayName("a valid note gives the agent, lower-cased id and email, and AGENT by default")
    void valid() {
        AgentNote n = verifier().verify(validNote());
        assertThat(n.agentId()).isEqualTo("ag-1042");
        assertThat(n.name()).isEqualTo("Tariro Moyo");
        assertThat(n.role()).isEqualTo(Role.AGENT);
        assertThat(n.fraudDesk()).isFalse();
        assertThat(n.email()).isEqualTo("tariro.moyo@bank.example");
        assertThat(n.phone()).isEqualTo("0771234567");
    }

    @Test
    @DisplayName("SUPERVISOR and the fraud-desk add-on are read")
    void supervisorAndFraudDesk() {
        AgentNote n = verifier().verify(note(bank.getPrivate(),
                b -> b.claim("role", "supervisor").claim("fraudDesk", true)));
        assertThat(n.role()).isEqualTo(Role.SUPERVISOR);
        assertThat(n.fraudDesk()).isTrue();
    }

    @Test
    @DisplayName("a note signed by anyone but the bank is refused")
    void wrongKey() {
        assertThatThrownBy(() -> verifier().verify(note(stranger.getPrivate(), b -> { })))
                .isInstanceOf(NoteInvalidException.class).hasMessage("signature");
    }

    @Test
    @DisplayName("a note living longer than 60 seconds is refused")
    void tooLong() {
        Instant now = Instant.now();
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(),
                b -> b.issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(61))))))
                .isInstanceOf(NoteInvalidException.class).hasMessage("ttl");
    }

    @Test
    @DisplayName("an expired note is refused")
    void expired() {
        Instant then = Instant.now().minusSeconds(600);
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(),
                b -> b.issuedAt(Date.from(then)).expiration(Date.from(then.plusSeconds(60))))))
                .isInstanceOf(NoteInvalidException.class);
    }

    @Test
    @DisplayName("another audience or issuer is refused")
    void audienceAndIssuer() {
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(),
                b -> b.audience().single("innbucks-foundry"))))
                .isInstanceOf(NoteInvalidException.class);
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.issuer("someone-else"))))
                .isInstanceOf(NoteInvalidException.class);
    }

    @Test
    @DisplayName("an unknown role, a missing name, an odd agent id or a non-boolean fraudDesk is refused")
    void badClaims() {
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.claim("role", "ADMIN"))))
                .hasMessage("bad_role");
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.claim("name", " "))))
                .hasMessage("bad_name");
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.subject("agent 1"))))
                .hasMessage("bad_sub");
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.claim("fraudDesk", "yes"))))
                .hasMessage("bad_fraud_desk");
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.claim("name", "Line\nBreak"))))
                .hasMessage("bad_name");
    }

    @Test
    @DisplayName("FC-85: a post-dated note (iat beyond the 30 s skew) is refused, though it lives only 60 s")
    void futureIssuedAt() {
        Instant later = Instant.now().plusSeconds(86_400);
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(),
                b -> b.issuedAt(Date.from(later)).expiration(Date.from(later.plusSeconds(60))))))
                .isInstanceOf(NoteInvalidException.class).hasMessage("iat_future");
        Instant beyondSkew = Instant.now().plusSeconds(45);
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(),
                b -> b.issuedAt(Date.from(beyondSkew)).expiration(Date.from(beyondSkew.plusSeconds(60))))))
                .hasMessage("iat_future");
    }

    @Test
    @DisplayName("FC-85: an iat a few seconds ahead (the bank's clock) is still accepted")
    void issuedAtWithinSkew() {
        Instant ahead = Instant.now().plusSeconds(10);
        AgentNote n = verifier().verify(note(bank.getPrivate(),
                b -> b.issuedAt(Date.from(ahead)).expiration(Date.from(ahead.plusSeconds(60)))));
        assertThat(n.agentId()).isEqualTo("ag-1042");
    }

    @Test
    @DisplayName("FC-85: the name loses its markup (entities decoded); one that is only markup is refused")
    void nameIsCleaned() {
        assertThat(verifier().verify(note(bank.getPrivate(),
                b -> b.claim("name", "<b>Tariro</b> <img src=x onerror=alert(1)>Moyo"))).name())
                .isEqualTo("Tariro Moyo");
        assertThat(verifier().verify(note(bank.getPrivate(), b -> b.claim("name", "Tom &amp; Jerry"))).name())
                .isEqualTo("Tom & Jerry");
        // An entity that decodes to a bidi override never reaches the name.
        assertThat(verifier().verify(note(bank.getPrivate(), b -> b.claim("name", "Tariro &#x202E;Moyo"))).name())
                .isEqualTo("Tariro Moyo");
        assertThatThrownBy(() -> verifier().verify(note(bank.getPrivate(), b -> b.claim("name", "<script></script>"))))
                .hasMessage("bad_name");
    }

    @Test
    @DisplayName("no key configured refuses everything")
    void unconfigured() {
        SupportPortalAssertionVerifier v = new SupportPortalAssertionVerifier("", "", ISSUER, 60);
        v.parseKeys();
        assertThat(v.isConfigured()).isFalse();
        assertThatThrownBy(() -> v.verify(validNote())).hasMessage("no_key");
    }

    @Test
    @DisplayName("a malformed public key fails the boot")
    void malformedKeyFailsBoot() {
        SupportPortalAssertionVerifier v = new SupportPortalAssertionVerifier("not-a-key", "", ISSUER, 60);
        assertThatThrownBy(v::parseKeys).isInstanceOf(IllegalStateException.class);
    }
}
