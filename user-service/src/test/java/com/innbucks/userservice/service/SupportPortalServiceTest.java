package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.exception.SupportPortalException;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.FederationAssertionVerifierTest;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.PermissionResolver;
import com.innbucks.userservice.security.SupportPortalAssertionVerifier;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FC-61: the bank support portal's token exchange. */
class SupportPortalServiceTest {

    static final String KEY = "ibsp_k3Zr9QxT0b1LmN8pWcVd2eFgHh4iJj5k";
    static final String IP = "203.0.113.7";
    static KeyPair bank;

    UserRepository users = mock(UserRepository.class);
    PasswordEncoder encoder = mock(PasswordEncoder.class);
    PermissionResolver permissions = mock(PermissionResolver.class);
    JwtUtil jwt = mock(JwtUtil.class);
    TokenVersionBumper bumper = mock(TokenVersionBumper.class);
    AuditService audit = mock(AuditService.class);
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    ValueOperations<String, String> values = mock(ValueOperations.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    TransactionTemplate tx = mock(TransactionTemplate.class);
    SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        bank = gen.generateKeyPair();
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L);
        when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<Object>) inv.getArgument(0)).doInTransaction(null));
        when(encoder.encode(anyString())).thenReturn("{argon2}unusable");
        when(permissions.resolve(any())).thenReturn(Set.of("support-console:read", "loyalty-support:read"));
        when(jwt.generateToken(anyString(), any(), any(), any(), anyInt(), anyBoolean(), any(), any(), any(),
                any(), any(), any(), anyLong(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn("tok");
        when(jwt.accessTokenTtlMillis()).thenReturn(900_000L);
        when(users.saveAndFlush(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            if (u.getId() == null) u.setId(77L);
            if (u.getUserUuid() == null) u.setUserUuid(UUID.randomUUID());
            return u;
        });
    }

    SupportPortalService service(boolean enabled, String allowedIps, String publicKeyPem) {
        SupportPortalAssertionVerifier v = new SupportPortalAssertionVerifier(publicKeyPem, "",
                "bank-support-portal", 60);
        v.parseKeys();
        SupportPortalService s = new SupportPortalService(v, users, encoder, permissions, jwt, bumper, audit,
                redis, jdbc, tx, meters, enabled, "bank", SupportPortalService.sha256Hex(KEY), allowedIps, 3, "ZW");
        s.checkProvisioning();
        return s;
    }

    SupportPortalService service() {
        return service(true, "203.0.113.0/24", FederationAssertionVerifierTest.pem(bank.getPublic()));
    }

    static String note(Consumer<io.jsonwebtoken.JwtBuilder> tweak) {
        Instant now = Instant.now();
        var b = Jwts.builder()
                .issuer("bank-support-portal")
                .audience().add(SupportPortalAssertionVerifier.AUDIENCE).and()
                .subject("ag-1042").id("n-" + System.nanoTime())
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(60)))
                .claims(Map.of("name", "Tariro Moyo", "role", "AGENT", "phone", "0771234567"));
        tweak.accept(b);
        return b.signWith(bank.getPrivate(), Jwts.SIG.RS256).compact();
    }

    static String note() {
        return note(b -> { });
    }

    String errorCode(Runnable call) {
        try {
            call.run();
        } catch (SupportPortalException e) {
            return e.getStatus().value() + " " + e.getErrorCode();
        }
        return "no refusal";
    }

    @Test
    @DisplayName("switched off: 404, whatever is sent")
    void off() {
        SupportPortalService s = service(false, "203.0.113.0/24", FederationAssertionVerifierTest.pem(bank.getPublic()));
        assertThat(errorCode(() -> s.exchange(KEY, note(), IP))).isEqualTo("404 not_found");
    }

    @Test
    @DisplayName("on without an address list or a public key: 503 unconfigured, never open to any address")
    void halfProvisioned() {
        assertThat(errorCode(() -> service(true, "", FederationAssertionVerifierTest.pem(bank.getPublic()))
                .exchange(KEY, note(), IP))).isEqualTo("503 support_portal_unconfigured");
        assertThat(errorCode(() -> service(true, "203.0.113.0/24", "").exchange(KEY, note(), IP)))
                .isEqualTo("503 support_portal_unconfigured");
    }

    @Test
    @DisplayName("a wrong key or an address outside the list is one opaque 401, never audited")
    void keyAndAddress() {
        SupportPortalService s = service();
        assertThat(errorCode(() -> s.exchange("ibsp_wrong", note(), IP))).isEqualTo("401 support_portal_rejected");
        assertThat(errorCode(() -> s.exchange(null, note(), IP))).isEqualTo("401 support_portal_rejected");
        assertThat(errorCode(() -> s.exchange(KEY, note(), "198.51.100.9"))).isEqualTo("401 support_portal_rejected");
        assertThat(errorCode(() -> s.exchange(KEY, note(), null))).isEqualTo("401 support_portal_rejected");
        verify(audit, never()).recordFailure(any(), any(), any(), any(), any(), any(), any(), any());
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a bad note is 401 and audited; a replayed note is 401")
    void badAndReplayedNote() {
        SupportPortalService s = service();
        assertThat(errorCode(() -> s.exchange(KEY, note(b -> b.claim("role", "ADMIN")), IP)))
                .isEqualTo("401 support_portal_rejected");
        verify(audit).recordFailure(eq(AuditEventType.SUPPORT_PORTAL_TOKEN_REJECTED), any(), any(), any(), any(),
                eq("note_bad_role"), any(), any());

        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        assertThat(errorCode(() -> s.exchange(KEY, note(), IP))).isEqualTo("401 support_portal_rejected");
    }

    @Test
    @DisplayName("Redis unable to answer: 503, no token (fails closed)")
    void redisDown() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("connection refused"));
        assertThat(errorCode(() -> service().exchange(KEY, note(), IP))).isEqualTo("503 support_portal_unavailable");
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("past the portal's daily ceiling: 429")
    void dailyLimit() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(4L);
        assertThat(errorCode(() -> service().exchange(KEY, note(), IP))).isEqualTo("429 support_portal_daily_limit");
    }

    @Test
    @DisplayName("a new agent gets an account with only support roles, a synthetic .invalid email, and a token")
    void newAgent() {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of());
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());

        SupportPortalService.TokenResponse r = service().exchange(KEY, note(b -> b.claim("fraudDesk", true)), IP);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        User u = saved.getValue();
        assertThat(u.getEmail()).isEqualTo("ag-1042@bank.support-portal.invalid");
        assertThat(u.getRoles()).containsExactlyInAnyOrder("CALL_CENTER_AGENT", "FRAUD_DESK");
        assertThat(u.isActive()).isTrue();
        assertThat(u.getPhoneNumber()).isNull();
        assertThat(u.getPassword()).isEqualTo("{argon2}unusable");
        // The agent's real phone is kept on the agent row, in E.164.
        verify(jdbc).update(anyString(), eq(77L), eq("bank"), eq("ag-1042"), eq("Tariro Moyo"), any(),
                eq("+263771234567"), eq("AGENT"), eq(true));
        assertThat(r.token()).isEqualTo("tok");
        assertThat(r.expiresIn()).isEqualTo(900);
        assertThat(r.agent().roles()).containsExactly("CALL_CENTER_AGENT", "FRAUD_DESK");
        verify(audit).record(eq(AuditEventType.SUPPORT_PORTAL_AGENT_CREATED), any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    @DisplayName("an agent InnBucks switched off is refused; the portal cannot switch them back on")
    void deactivatedAgent() {
        User off = User.builder().id(77L).email("ag-1042@bank.support-portal.invalid").active(false)
                .roles(new java.util.HashSet<>(Set.of("CALL_CENTER_AGENT"))).firstName("Tariro").lastName("Moyo")
                .build();
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of(77L));
        when(users.findById(77L)).thenReturn(Optional.of(off));
        assertThat(errorCode(() -> service().exchange(KEY, note(), IP))).isEqualTo("401 support_portal_rejected");
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a role change (supervisor demoted) bumps the token version, so old tokens die at once")
    void roleChangeBumps() {
        User sup = User.builder().id(77L).userUuid(UUID.randomUUID())
                .email("ag-1042@bank.support-portal.invalid").active(true)
                .roles(new java.util.HashSet<>(Set.of("CALL_CENTER_SUPERVISOR"))).firstName("Tariro").lastName("Moyo")
                .build();
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of(77L));
        when(users.findById(77L)).thenReturn(Optional.of(sup));
        when(bumper.bump(sup)).thenReturn(5L);

        service().exchange(KEY, note(), IP);

        assertThat(sup.getRoles()).containsExactly("CALL_CENTER_AGENT");
        verify(bumper).bump(sup);
        verify(jwt).generateToken(eq("ag-1042@bank.support-portal.invalid"), any(), any(), any(), anyInt(),
                anyBoolean(), any(), any(), any(), any(), any(), any(), eq(5L), any(), any(), any(), anyBoolean(),
                any(), any());
    }

    @Test
    @DisplayName("an unchanged agent is not bumped and not audited")
    void unchangedAgent() {
        User a = User.builder().id(77L).userUuid(UUID.randomUUID())
                .email("ag-1042@bank.support-portal.invalid").active(true)
                .roles(new java.util.HashSet<>(Set.of("CALL_CENTER_AGENT"))).firstName("Tariro").lastName("Moyo")
                .build();
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of(77L));
        when(users.findById(77L)).thenReturn(Optional.of(a));

        service().exchange(KEY, note(), IP);

        verify(bumper, never()).bump(any());
        verify(users, never()).saveAndFlush(any());
        verify(audit, never()).record(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("FC-85: a note refused after the key and address passed still counts against the daily ceiling")
    void rejectedNotesCount() {
        SupportPortalService s = service();
        assertThat(errorCode(() -> s.exchange(KEY, note(b -> b.claim("role", "ADMIN")), IP)))
                .isEqualTo("401 support_portal_rejected");
        verify(redis).execute(any(RedisScript.class), anyList(), any());

        // Past the ceiling, a stolen key spraying bad notes is stopped by the ceiling too.
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(4L);
        assertThat(errorCode(() -> s.exchange(KEY, "not-even-a-jwt", IP))).isEqualTo("429 support_portal_daily_limit");
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("a wrong key or address never reaches the counter (the ceiling is the key's, not the internet's)")
    void keylessCallersDoNotCount() {
        SupportPortalService s = service();
        assertThat(errorCode(() -> s.exchange("ibsp_wrong", note(), IP))).isEqualTo("401 support_portal_rejected");
        assertThat(errorCode(() -> s.exchange(KEY, note(), "198.51.100.9"))).isEqualTo("401 support_portal_rejected");
        verify(redis, never()).execute(any(RedisScript.class), anyList(), any());
    }

    @Test
    @DisplayName("FC-85: a phone on the note that is not a readable number refuses the note, nothing is created")
    void unreadablePhone() {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of());
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());
        for (String phone : List.of("12345", "not-a-phone", "+1")) {
            assertThat(errorCode(() -> service().exchange(KEY, note(b -> b.claim("phone", phone)), IP)))
                    .isEqualTo("401 support_portal_rejected");
        }
        verify(audit, org.mockito.Mockito.times(3)).recordFailure(eq(AuditEventType.SUPPORT_PORTAL_TOKEN_REJECTED),
                any(), any(), any(), any(), eq("note_bad_phone"), any(), any());
        verify(users, never()).saveAndFlush(any());
        // Refused before it is claimed: the bank may sign a corrected note.
        verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("FC-85: a note with no phone is accepted (the claim is optional) and stores no phone")
    void noPhone() {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(), any())).thenReturn(List.of());
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());

        Map<String, Object> claims = new java.util.HashMap<>(Map.of("name", "Tariro Moyo", "role", "AGENT"));
        Instant now = Instant.now();
        String noPhone = Jwts.builder()
                .issuer("bank-support-portal")
                .audience().add(SupportPortalAssertionVerifier.AUDIENCE).and()
                .subject("ag-1042").id("n-" + System.nanoTime())
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(60)))
                .claims(claims)
                .signWith(bank.getPrivate(), Jwts.SIG.RS256).compact();

        assertThat(service().exchange(KEY, noPhone, IP).token()).isEqualTo("tok");
        verify(jdbc).update(anyString(), eq(77L), eq("bank"), eq("ag-1042"), eq("Tariro Moyo"), any(),
                org.mockito.ArgumentMatchers.isNull(), eq("AGENT"), eq(false));
    }

    @Test
    @DisplayName("names split into first and last; a single name keeps a placeholder surname")
    void names() {
        assertThat(SupportPortalService.splitName("Tariro  Moyo Chikwanha"))
                .containsExactly("Tariro", "Moyo Chikwanha");
        assertThat(SupportPortalService.splitName("Tariro")).containsExactly("Tariro", "(support)");
    }
}
