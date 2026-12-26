package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.RefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Refresh-token rows.
 *
 * <h2>Rotations and revocations take the account row (2026-12-16)</h2>
 * A revocation (sign-out, password change or reset, deactivation, a login's
 * "last login wins", reuse detection) is one bulk {@code UPDATE … WHERE
 * revoked_at IS NULL}. A rotation reads the presented row, mints a successor and
 * marks the row used. Without a lock between them, a revocation whose UPDATE
 * started before a rotation committed never saw that rotation's successor (its
 * snapshot predates the INSERT), and the successor stayed live: the session
 * outlived the sign-out. A client refreshing in a loop sits in that window most
 * of the time.
 *
 * <p>So both take the {@code users} row of the account first:
 * <ul>
 *   <li>every revocation {@code FOR NO KEY UPDATE}
 *       ({@link #lockAccountForRevocation}), through {@link #revokeAllForUser} and
 *       {@link #revokeFamily}, which every revoker in the service calls;</li>
 *   <li>every rotation {@code FOR SHARE} ({@link #lockAccountForRotation}), before
 *       it reads the row it rotates.</li>
 * </ul>
 * The two conflict, so a revocation waits for the rotations in flight and its
 * UPDATE (a new statement, a new snapshot) then sees their successors; a
 * rotation that starts after a revocation reads its row already revoked.
 * {@code FOR SHARE} does not conflict with itself, so overlapping rotations of
 * one account still run side by side, exactly as before. Neither lock blocks the
 * {@code FOR KEY SHARE} that every {@code refresh_tokens} INSERT takes on
 * {@code users} through its foreign key, and both are taken BEFORE any
 * {@code refresh_tokens} row is locked, so the order is always users, then
 * refresh_tokens.
 *
 * <p>Inside a rotation that already holds {@code FOR SHARE}, revoke through the
 * {@code …Unlocked} variants: asking for {@code FOR NO KEY UPDATE} on top of a
 * shared lock that another rotation also holds is a lock upgrade, and two of
 * them deadlock.
 */
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * The row's revocation time as the database holds it NOW, never the copy in
     * the persistence context. Read after the account lock.
     */
    @Query("select r.revokedAt from RefreshToken r where r.id = :id")
    Optional<Instant> findRevokedAtById(@Param("id") UUID id);

    /** The account a family belongs to (every row of a family has the same one). */
    @Query("select min(r.userId) from RefreshToken r where r.familyId = :familyId")
    Long findUserIdOfFamily(@Param("familyId") UUID familyId);

    /** Whether any token of the family can still be renewed: not used, not revoked, not expired. */
    @Query("select count(r) > 0 from RefreshToken r where r.familyId = :familyId "
            + "and r.revokedAt is null and r.expiresAt > :now")
    boolean isFamilyLive(@Param("familyId") UUID familyId, @Param("now") Instant now);

    /**
     * Whether the account has a live family (see {@link #isFamilyLive}) that already
     * existed before {@code startedBefore}: one of its rows, live or not, was written
     * by then.
     */
    @Query("select count(r) > 0 from RefreshToken r where r.userId = :userId "
            + "and r.revokedAt is null and r.expiresAt > :now "
            + "and exists (select 1 from RefreshToken e where e.familyId = r.familyId and e.createdAt < :startedBefore)")
    boolean hasLiveFamilyStartedBefore(@Param("userId") Long userId,
                                       @Param("startedBefore") Instant startedBefore,
                                       @Param("now") Instant now);

    /** A rotation's lock: see the class doc. Held until the transaction ends. */
    @Query(value = "SELECT 1 FROM users WHERE id = :userId FOR SHARE", nativeQuery = true)
    List<Integer> lockAccountForRotation(@Param("userId") Long userId);

    /** A revocation's lock: see the class doc. Held until the transaction ends. */
    @Query(value = "SELECT 1 FROM users WHERE id = :userId FOR NO KEY UPDATE", nativeQuery = true)
    List<Integer> lockAccountForRevocation(@Param("userId") Long userId);

    /**
     * Revokes every still-live row of a family, after taking the account lock.
     * Every revoker calls this (or {@link #revokeAllForUser}); a rotation holding
     * its shared lock calls {@link #revokeFamilyUnlocked}.
     */
    default int revokeFamily(UUID familyId, Instant now) {
        Long userId = findUserIdOfFamily(familyId);
        if (userId != null) {
            lockAccountForRevocation(userId);
        }
        return revokeFamilyUnlocked(familyId, now);
    }

    @Modifying
    @Query("update RefreshToken r set r.revokedAt = :now where r.familyId = :familyId and r.revokedAt is null")
    int revokeFamilyUnlocked(@Param("familyId") UUID familyId, @Param("now") Instant now);

    /**
     * Bulk-revoke every still-live refresh-token row for a user, after taking the
     * account lock. Called by AuthService at /auth/login so the previous device's
     * refresh flow can't extend its session, and by every sign-out, password
     * change, reset and deactivation. Combined with the {@code token_version}
     * bump on the user row, this gives single-active-session semantics.
     */
    default int revokeAllForUser(Long userId, Instant now) {
        lockAccountForRevocation(userId);
        return revokeAllForUserUnlocked(userId, now);
    }

    @Modifying
    @Query("update RefreshToken r set r.revokedAt = :now where r.userId = :userId and r.revokedAt is null")
    int revokeAllForUserUnlocked(@Param("userId") Long userId, @Param("now") Instant now);

    /**
     * Marks a rotated row used and chains it to its successor: two columns, never
     * a save of the whole row read earlier. Unconditional on purpose: an
     * overlapping rotation of the same token (both hold the shared lock) keeps
     * today's behaviour, and no revocation can land in between (it needs the
     * account lock this rotation holds).
     */
    @Modifying
    @Query("update RefreshToken r set r.revokedAt = :now, r.replacedById = :successorId where r.id = :id")
    int markRotated(@Param("id") UUID id, @Param("now") Instant now, @Param("successorId") UUID successorId);

    @Modifying
    @Query("delete from RefreshToken r where r.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);

    /**
     * Every refresh-token row of an account that is being DELETED (a rejected
     * registration). {@code refresh_tokens.user_id} has no cascade (V8). A
     * registration pending approval cannot sign in, so there are normally none.
     */
    @Modifying
    @Query("delete from RefreshToken r where r.userId = :userId")
    int deleteAllForUser(@Param("userId") Long userId);
}
