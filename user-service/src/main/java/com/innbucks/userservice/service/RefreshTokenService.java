package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.RefreshToken;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.entity.StaffProfile;
import com.innbucks.userservice.exception.AccountInactiveException;
import com.innbucks.userservice.exception.StaffInvitePendingException;
import com.innbucks.userservice.repository.StaffProfileRepository;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Refresh-token rotation with reuse detection.
 *
 * <p>Each call to {@link #rotate(String)} consumes the supplied refresh token,
 * marks it revoked, and issues a fresh one linked to the same family. If the
 * caller presents a token that has already been rotated (revoked_at is set),
 * we treat that as a token-theft signal and revoke every refresh token in
 * that family — both the legitimate client and the attacker are forced to
 * re-authenticate.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenService {

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;
    private final JwtUtil jwtUtil;
    /** Staff profiles (V44) — optional so plain unit tests can build this service without one. */
    private StaffProfileRepository staffProfiles;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStaffProfiles(StaffProfileRepository staffProfiles) {
        this.staffProfiles = staffProfiles;
    }

    public static class ReuseDetectedException extends RuntimeException {
        public ReuseDetectedException(String msg) { super(msg); }
    }

    /**
     * Result of a rotation: the new refresh token (raw JWT), the user it belongs
     * to, and whether the family was born from a phone proof.
     *
     * <p>The caller needs that last flag because it re-derives the access token's
     * claims from the LIVE user, and a phone-proof family must stay scoped to
     * CUSTOMER however many roles that user has since acquired.
     */
    public record Rotation(User user, String refreshToken, boolean phoneProof, UUID organizationId,
                           boolean gateOnly) {
        /** A rotation of an ordinary family: not a gate sign-in (V57). */
        public Rotation(User user, String refreshToken, boolean phoneProof, UUID organizationId) {
            this(user, refreshToken, phoneProof, organizationId, false);
        }

        /** A rotation that carries no organization — pre-V39 shape, kept for callers that don't need one. */
        public Rotation(User user, String refreshToken, boolean phoneProof) {
            this(user, refreshToken, phoneProof, null, false);
        }
    }

    /**
     * Organizations (V39). Field-injected so the plain {@code RefreshTokenServiceTest}
     * construction doesn't widen; null there means sessions carry no
     * organization, exactly as before V39.
     *
     * <p>The organization a session acts for is decided HERE, inside the
     * rotation transaction and before the successor is minted, for two reasons:
     * every rotation re-checks membership without any caller having to remember
     * to, and a refused switch throws before the presented token is consumed,
     * so the client keeps a working session.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrganizationService organizationService;

    /**
     * Mints the first refresh token of a new family for {@code user}. Called on login.
     * The {@code deviceId} is the raw {@code X-Device-Id} header from the
     * FE — it's hashed before storage so a database leak doesn't expose
     * device identifiers in plaintext. Pass {@code null} when the caller
     * didn't send the header (legacy FE during rollout); the row stores
     * a null device_id_hash and the future {@link #rotate} won't enforce
     * device binding on it.
     */
    @Transactional
    public String issueNewFamily(User user, String deviceId) {
        return issueNewFamily(user, deviceId, false);
    }

    /**
     * As above, but records whether this family was born from a PHONE PROOF
     * ({@code POST /auth/exchange}) rather than a password login.
     *
     * <p>A phone-proof family is scoped to CUSTOMER on every mint, refresh
     * included — see {@link com.innbucks.userservice.entity.RefreshToken#isPhoneProof()}.
     * The flag is stamped here and only here: nothing re-derives it from the
     * user, because the user's roles are exactly what it exists to ignore.
     */
    @Transactional
    public String issueNewFamily(User user, String deviceId, boolean phoneProof) {
        UUID familyId = UUID.randomUUID();
        // A new session starts in the person's only organization when they have
        // exactly one; with several it starts in none and they choose. Never on
        // a phone proof, which proves a phone and not business authority.
        UUID organizationId = phoneProof || organizationService == null
                ? null : organizationService.defaultOrganizationFor(user);
        return mint(user, familyId, null, hashOrNull(deviceId), phoneProof, organizationId, false);
    }

    /**
     * Mints the first refresh token of a GATE family (V57): the Organizer app's
     * phone sign-in. Every mint in it carries only the {@code GATE_SCANNER} role,
     * and it is phone-proof too, so it never acts for an organization and the
     * refresh MFA guard treats it like any phone proof.
     */
    @Transactional
    public String issueGateFamily(User user, String deviceId) {
        return mint(user, UUID.randomUUID(), null, hashOrNull(deviceId), true, null, true);
    }

    /**
     * Validates the supplied refresh token, rotates it, and returns the user
     * along with a freshly-minted refresh token. The supplied token is marked
     * revoked and cannot be reused.
     *
     * <p>If the stored row carries a {@code device_id_hash} (i.e. the
     * issuing login sent {@code X-Device-Id}), the rotate request MUST
     * present the same device id — mismatch is treated as token theft
     * and fires the same family-revoke side effect as a replayed token.
     * Rows without a stored hash (legacy sessions from before the
     * rollout) skip the check and rotate without device enforcement.
     *
     * @throws ReuseDetectedException if the token has already been
     *         rotated OR the device-id doesn't match. Family revoked
     *         in both cases.
     */
    // noRollbackFor: ReuseDetectedException is part of the security contract —
    // when we detect token replay we WANT the side-effect (revokeFamily) to
    // commit. Without this, Spring would roll back the family-revocation
    // UPDATE and an attacker could keep replaying the stolen token. Same for
    // AccountInactiveException: the revocation it performs must survive the throw.
    @Transactional(noRollbackFor = {ReuseDetectedException.class, AccountInactiveException.class,
            StaffInvitePendingException.class})
    public Rotation rotate(String rawToken, String deviceId) {
        return rotate(rawToken, deviceId, null, false);
    }

    /**
     * Rotates like {@link #rotate(String, String)}, and moves the session into
     * {@code organizationId}. The person must belong to it and it must be
     * ACTIVE; that is checked before the successor is minted, so a refusal
     * throws with the presented token still valid. A phone-proof session can
     * never be moved into an organization.
     */
    @Transactional(noRollbackFor = {ReuseDetectedException.class, AccountInactiveException.class,
            StaffInvitePendingException.class})
    public Rotation rotateInto(String rawToken, String deviceId, UUID organizationId) {
        return rotate(rawToken, deviceId, organizationId, true);
    }

    private Rotation rotate(String rawToken, String deviceId, UUID switchTo, boolean switching) {
        if (rawToken == null || rawToken.isBlank() || !jwtUtil.isTokenValid(rawToken)) {
            throw new RuntimeException("Invalid or expired refresh token");
        }
        if (!jwtUtil.isRefreshToken(rawToken)) {
            throw new RuntimeException("Not a refresh token");
        }

        String hash = sha256(rawToken);
        RefreshToken row = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new RuntimeException("Refresh token not recognised"));

        // Take the account row before deciding anything (2026-12-16; see
        // RefreshTokenRepository's class doc). A presentation that will revoke a
        // family (a replay, a device mismatch) takes it FOR NO KEY UPDATE, like
        // every other revoker, so it waits for the rotations in flight and its
        // revocation reaches their successors. An ordinary rotation takes it FOR
        // SHARE: it waits for any revocation in flight, and still runs side by
        // side with other rotations. The row read above chose the mode; its
        // device hash, family, expiry and scope never change, so only its
        // revocation is read again under the lock.
        boolean deviceMismatch = row.getDeviceIdHash() != null
                && !row.getDeviceIdHash().equals(hashOrNull(deviceId));
        boolean revokesAFamily = row.getRevokedAt() != null || deviceMismatch;
        if (revokesAFamily) {
            refreshTokenRepository.lockAccountForRevocation(row.getUserId());
        } else {
            refreshTokenRepository.lockAccountForRotation(row.getUserId());
        }
        // Revocation only ever moves one way, so the row is revoked if either
        // read says so. The live value matters: a revocation that committed while
        // this rotation waited for the lock left the copy above stale.
        boolean revoked = row.getRevokedAt() != null
                || refreshTokenRepository.findRevokedAtById(row.getId()).isPresent();

        // Loaded after the lock, so a deactivation that committed while this
        // rotation waited is seen.
        User user = userRepository.findById(row.getUserId())
                .orElseThrow(() -> new RuntimeException("User not found"));

        // From here on this rotation holds the account lock it chose above, so it
        // revokes through the Unlocked variants: asking for the revocation lock
        // on top of a shared one is an upgrade, and two upgrades deadlock. Under
        // the shared lock that is safe for the two paths that can reach it: a
        // deactivation or pending invite refuses every rotation of the account
        // anyway, and a row found revoked only after the wait was revoked by a
        // revoker that has already committed.

        // A deactivated account never continues a session — checked FIRST, ahead
        // of replay detection. Deactivation revokes every family, so a check
        // placed after the replay branch would answer every deactivated user's
        // next refresh with "reuse detected": the wrong message, a false theft
        // signal in the audit log and the token-reuse alert, and a 400 where the
        // client needs a 401. Revokes whatever the account still holds (a
        // pre-1a deactivation left families live) and commits despite the throw.
        if (!user.isActive()) {
            int killed = refreshTokenRepository.revokeAllForUserUnlocked(user.getId(), Instant.now());
            log.warn("Refresh refused — account deactivated userId={} familyId={} rowsRevoked={}",
                    user.getId(), row.getFamilyId(), killed);
            throw new AccountInactiveException();
        }
        // Same for an INVITED staff account (V44), for the same reason: adoption
        // and reactivation revoke every family, so behind the replay branch the
        // holder of an adopted account's old session would read as a token thief
        // (400) instead of being told to redeem the invite (401).
        if (staffProfiles != null && staffProfiles.findById(user.getId())
                .map(StaffProfile::isInvitePending).orElse(false)) {
            int killed = refreshTokenRepository.revokeAllForUserUnlocked(user.getId(), Instant.now());
            log.warn("Refresh refused — staff invite pending userId={} familyId={} rowsRevoked={}",
                    user.getId(), row.getFamilyId(), killed);
            throw new StaffInvitePendingException();
        }

        if (revoked) {
            // Replay of an already-rotated (or revoked) token — treat as theft.
            int killed = refreshTokenRepository.revokeFamilyUnlocked(row.getFamilyId(), Instant.now());
            log.warn("Refresh-token reuse detected familyId={} rowsRevoked={}", row.getFamilyId(), killed);
            throw new ReuseDetectedException("Refresh token reuse detected; family revoked");
        }
        // Device-binding check. Skipped only when the row was minted
        // before the rollout (NULL stored hash). Once a row carries a
        // hash, the request MUST present a matching X-Device-Id — same
        // family-revoke side effect as replay detection above.
        if (deviceMismatch) {
            int killed = refreshTokenRepository.revokeFamilyUnlocked(row.getFamilyId(), Instant.now());
            log.warn("Refresh-token device mismatch familyId={} rowsRevoked={} hasHeader={}",
                    row.getFamilyId(), killed, deviceId != null && !deviceId.isBlank());
            throw new ReuseDetectedException("Refresh token reuse detected; family revoked");
        }
        if (row.getExpiresAt().isBefore(Instant.now())) {
            throw new RuntimeException("Refresh token expired");
        }

        // Preserve the device binding through the rotation chain. A
        // family stays bound to whatever device its first token was
        // minted for — a customer can't sneak their session onto a new
        // device just by refreshing.
        //
        // The phone-proof flag rides along for the same reason, and it is
        // load-bearing rather than tidy: the caller re-derives the access
        // token's claims from the LIVE user, so dropping it here would let a
        // scoped session silently regain every role on its first refresh.
        //
        // The organization is decided before anything is consumed. On a plain
        // rotation it is re-validated against the live memberships; on a switch
        // the target must be one the person belongs to.
        UUID organizationId = nextOrganization(user, row, switchTo, switching);
        String newToken = mint(user, row.getFamilyId(), row.getId(),
                row.getDeviceIdHash(), row.isPhoneProof(), organizationId, row.isGateOnly());

        // Mark the consumed token as revoked and chained to its replacement:
        // two columns, never a save of the row read before the lock.
        RefreshToken successor = refreshTokenRepository.findByTokenHash(sha256(newToken))
                .orElseThrow(() -> new IllegalStateException("Successor row not found"));
        refreshTokenRepository.markRotated(row.getId(), Instant.now(), successor.getId());

        return new Rotation(user, newToken, row.isPhoneProof(), organizationId, row.isGateOnly());
    }

    private UUID nextOrganization(User user, RefreshToken row, UUID switchTo, boolean switching) {
        if (switching) {
            if (row.isPhoneProof()) {
                throw new com.innbucks.userservice.exception.OrganizationException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "organization_context_not_allowed",
                        "This session can't act for a business. Sign in with your password to do that.");
            }
            if (organizationService == null) {
                throw com.innbucks.userservice.exception.OrganizationException.notFound();
            }
            return organizationService.requireSelectable(user, switchTo);
        }
        if (row.isPhoneProof() || organizationService == null) {
            return null;
        }
        return organizationService.revalidate(user, row.getOrganizationId());
    }

    /** Revokes every active refresh token in the family that owns {@code rawToken}. */
    @Transactional
    public void revokeFamilyOf(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        refreshTokenRepository.findByTokenHash(sha256(rawToken))
                .ifPresent(row -> refreshTokenRepository.revokeFamily(row.getFamilyId(), Instant.now()));
    }

    @Scheduled(fixedDelayString = "PT6H")
    @Transactional
    public void purgeExpired() {
        int removed = refreshTokenRepository.deleteExpired(Instant.now());
        if (removed > 0) {
            log.info("Purged {} expired refresh-token rows", removed);
        }
    }

    private String mint(User user, UUID familyId, UUID parentId, String deviceIdHash,
                        boolean phoneProof, UUID organizationId, boolean gateOnly) {
        String subject = user.getEmail() != null ? user.getEmail() : user.getPhoneNumber();
        String raw = jwtUtil.generateRefreshToken(subject);
        RefreshToken row = RefreshToken.builder()
                .id(UUID.randomUUID())
                .userId(user.getId())
                .tokenHash(sha256(raw))
                .familyId(familyId)
                .parentId(parentId)
                .deviceIdHash(deviceIdHash)
                .phoneProof(phoneProof)
                .gateOnly(gateOnly)
                .organizationId(organizationId)
                .expiresAt(jwtUtil.extractExpiration(raw).toInstant())
                .createdAt(Instant.now())
                .build();
        refreshTokenRepository.save(row);
        return raw;
    }

    private static String hashOrNull(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return null;
        return sha256(deviceId);
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
