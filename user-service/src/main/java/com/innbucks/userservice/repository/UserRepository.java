package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    List<User> findByUserUuidIn(Collection<UUID> userUuids);
    Optional<User> findByPhoneNumber(String phoneNumber);
    boolean existsByEmail(String email);
    /**
     * Case-insensitive email existence check. Registration uses this so a
     * case-variant of an already-registered address ({@code John@Example.com}
     * vs {@code john@example.com}) is rejected as a duplicate — the
     * {@code uk_users_email} constraint (V1) is case-sensitive, so the exact
     * {@link #existsByEmail(String)} alone would let the variant through.
     */
    boolean existsByEmailIgnoreCase(String email);

    /**
     * Every account whose email matches case-insensitively. A LIST, because
     * {@code uk_users_email} is case-sensitive and accounts created before the
     * case-insensitive registration check may genuinely share a spelling
     * variant — a single-result finder would throw on exactly those rows.
     */
    List<User> findAllByEmailIgnoreCase(String email);
    boolean existsByPhoneNumber(String phoneNumber);
    /**
     * Composite uniqueness check matching the {@code uk_users_phone_country}
     * constraint (V18). Use this from new-user paths so the existence check
     * and the DB constraint agree on the identity tuple; the older
     * {@link #existsByPhoneNumber(String)} stays for paths that legitimately
     * want "is this phone in use anywhere in this cell" (in practice that's
     * the same thing today, since one cell == one country, but the right
     * tuple keeps reading honest).
     */
    boolean existsByPhoneNumberAndHomeCountry(String phoneNumber, String homeCountry);
    List<User> findByActive(boolean active);
    List<User> findByLoyaltyShopId(UUID loyaltyShopId);
    List<User> findByLoyaltyMerchantId(UUID loyaltyMerchantId);

    Optional<User> findByUserUuid(UUID userUuid);

    /**
     * Whether any account names this one as its organizer — a team member it
     * created before V55 retired them. {@code created_by_organizer_uuid} is
     * {@code ON DELETE RESTRICT} (V20), so
     * such an account can never be deleted, and rejecting its registration is
     * refused up front instead of failing on the constraint.
     */
    boolean existsByCreatedByOrganizerUuid(UUID organizerUuid);

    /**
     * "System users" projection — every row except those whose ONLY role is
     * the supplied one. Used by the SUPER_ADMIN portal to list administrators /
     * staff while keeping the (much larger) customer-only population off the
     * page.
     *
     * <p>ONLY, not "holds": it used to drop every account holding the role at
     * all, so a merchant admin or organizer who also shops in the super app
     * (and so holds CUSTOMER) vanished from the console. An account with no
     * roles at all is still listed — it is broken, and an admin needs to see it.
     *
     * <p>Takes a role NAME rather than the {@code User.Role} enum as of V35:
     * {@code u.roles} is a {@code Set<String>} now, so an enum parameter would
     * compile and then fail to match anything at runtime.
     */
    @Query("SELECT u FROM User u WHERE NOT (SIZE(u.roles) = 1 AND :role MEMBER OF u.roles)")
    List<User> findAllExceptOnlyRole(@Param("role") String role);

    @Query("SELECT u FROM User u WHERE u.active = :active AND NOT (SIZE(u.roles) = 1 AND :role MEMBER OF u.roles)")
    List<User> findByActiveExceptOnlyRole(@Param("active") boolean active, @Param("role") String role);

    /**
     * Users carrying ANY of the supplied roles. Backs the SUPER_ADMIN
     * {@code GET /admin/users/merchants} listing (MERCHANT_ADMIN +
     * EVENT_ORGANIZER) and is generic enough to extend to other
     * role-scoped admin views. Joins the {@code roles}
     * {@link jakarta.persistence.ElementCollection} and matches with
     * {@code IN} — the JPA-standard way to test membership without
     * dropping to native SQL. {@code DISTINCT} collapses the duplicate
     * rows a user with more than one of the requested roles would
     * otherwise produce.
     */
    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE r IN :roles")
    List<User> findByAnyRole(@Param("roles") Collection<String> roles);

    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE u.active = :active AND r IN :roles")
    List<User> findByActiveAndAnyRole(@Param("active") boolean active, @Param("roles") Collection<String> roles);

    /**
     * Project-only lookup of {@code (token_version, active)} for a token
     * subject. JwtFilter calls this on every authenticated request to validate
     * the JWT's session epoch against the current DB value AND to refuse a
     * deactivated account at once — not merely once its access token expires.
     * Selecting the two columns directly avoids loading the whole {@link User}
     * entity (with its eager {@code roles} and {@code defaultServices}
     * collections) just to read them. Empty when the subject doesn't resolve,
     * which JwtFilter treats the same as a stale token.
     */
    @Query("SELECT new com.innbucks.userservice.repository.UserTokenState(u.tokenVersion, u.active) "
            + "FROM User u WHERE u.email = :subject OR u.phoneNumber = :subject")
    Optional<UserTokenState> findTokenStateBySubject(@Param("subject") String subject);

    /** The same projection by primary key — the mfaToken's subject is the user id. */
    @Query("SELECT new com.innbucks.userservice.repository.UserTokenState(u.tokenVersion, u.active) "
            + "FROM User u WHERE u.id = :id")
    Optional<UserTokenState> findTokenStateById(@Param("id") Long id);

    // ------------------------------------------------------------------
    // token_version writers. The ONLY statements in the codebase that move
    // users.token_version (the entity column is updatable = false). Each is a
    // single atomic `UPDATE ... RETURNING`, so two concurrent writers can never
    // both read v and both write v+1: Postgres serialises them on the row lock
    // and the second re-evaluates its WHERE against the first one's committed
    // row. Call them through TokenVersionBumper, never directly — it keeps the
    // in-memory entity in step and publishes the new value after commit.
    //
    // Not @Modifying: a native UPDATE ... RETURNING yields a result set, so it
    // is executed as a single-result query. Each returns null when no row
    // matched (unknown id, or the guard in the WHERE clause failed).
    // ------------------------------------------------------------------

    /** Unconditional bump. */
    @Query(value = "UPDATE users SET token_version = token_version + 1 WHERE id = :id "
            + "RETURNING token_version", nativeQuery = true)
    Long incrementTokenVersion(@Param("id") Long id);

    /**
     * Bump only while the account is still active. The password step of a
     * login uses this, so a login that races a deactivation either commits its
     * bump FIRST (and the deactivation then bumps past it) or finds the
     * committed {@code active = false} and matches nothing.
     */
    @Query(value = "UPDATE users SET token_version = token_version + 1 WHERE id = :id AND active = TRUE "
            + "RETURNING token_version", nativeQuery = true)
    Long incrementTokenVersionIfActive(@Param("id") Long id);

    /**
     * Compare-and-set bump: only when the version is still {@code expected} and
     * the account still active. This is what SPENDS an mfaToken — of two
     * concurrent verifies presenting the same token, exactly one matches.
     */
    @Query(value = "UPDATE users SET token_version = token_version + 1 "
            + "WHERE id = :id AND token_version = :expected AND active = TRUE "
            + "RETURNING token_version", nativeQuery = true)
    Long incrementTokenVersionIfCurrent(@Param("id") Long id, @Param("expected") long expected);

    /**
     * Bump EVERY holder of a role in one statement — a role losing a PLATFORM
     * permission ({@code RoleAdminService.setPermissions}). One {@code UPDATE}
     * rather than a loop of per-user bumps, so the whole population moves
     * atomically with the permission edit. Returns one {@code [user_uuid,
     * token_version]} row per account bumped (possibly none).
     *
     * <p>{@code user_roles} has no foreign key to {@code roles}, so this matches
     * on the string: an account holding the name is a holder whether or not the
     * row predates the role.
     */
    @Query(value = "UPDATE users SET token_version = token_version + 1 "
            + "WHERE id IN (SELECT ur.user_id FROM user_roles ur WHERE ur.role = :role) "
            + "RETURNING user_uuid, token_version", nativeQuery = true)
    List<Object[]> incrementTokenVersionForRoleHolders(@Param("role") String role);

    /**
     * Ends the sessions of every account working at these loyalty merchants
     * (shop staff, by {@code loyalty_merchant_id}) in ONE statement: a loyalty
     * suspension (V53). One {@code [user_uuid, token_version]} row per account.
     * Called only by {@link com.innbucks.userservice.service.TokenVersionBumper}.
     */
    @Query(value = "UPDATE users SET token_version = token_version + 1 "
            + "WHERE loyalty_merchant_id IN (:merchants) "
            + "RETURNING user_uuid, token_version", nativeQuery = true)
    List<Object[]> incrementTokenVersionForMerchantStaff(@Param("merchants") java.util.Collection<UUID> merchants);

    /** Deactivate and bump in one statement — AccountSessionRevoker's first step. */
    @Query(value = "UPDATE users SET active = FALSE, token_version = token_version + 1 WHERE id = :id "
            + "RETURNING token_version", nativeQuery = true)
    Long deactivateAndIncrementTokenVersion(@Param("id") Long id);

    /**
     * The ONE writer of {@code users.platform_owner} (V52): stamps the seeded
     * owner, and only when no OTHER row holds the flag already — the guard and
     * the write are one statement, so it can never move ownership from one row
     * to another, and {@code uq_users_platform_owner} backs it in the database.
     * Never clears the flag anywhere. Called only by {@code DataInitializer}
     * ({@code PlatformOwnerWriterSitesTest}).
     *
     * @return 1 when the row is (now) the owner, 0 when another row already is
     *         (or the id is unknown)
     */
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE users SET platform_owner = TRUE WHERE id = :id "
            + "AND NOT EXISTS (SELECT 1 FROM users o WHERE o.platform_owner AND o.id <> :id)", nativeQuery = true)
    int markPlatformOwner(@Param("id") Long id);

    /** The seeded platform owner's row (V52), if one has been stamped. */
    Optional<User> findByPlatformOwnerTrue();

    /**
     * Stamp {@code credential_delivered_at} and nothing else.
     *
     * <p>Deliberately a targeted UPDATE rather than a
     * {@code findById} → setter → {@code save} round-trip. That round-trip is a
     * read-modify-write: before {@link User} gained {@code @DynamicUpdate} the
     * {@code save} emitted a full-column UPDATE built from whatever the entity
     * was loaded with — {@code password}, {@code roles}, {@code active} and all —
     * and even now a stale snapshot of any column the round-trip touches would
     * be written back.
     * Its only caller is {@code CredentialDeliveryListener}, which is
     * {@code @Async} + {@code AFTER_COMMIT}: it reads on a background thread
     * some time after the activation transaction committed, so any write to
     * that user in between (a password change, an admin edit) is silently
     * reverted when the stale snapshot lands. One column in, one column out,
     * and there is nothing to lose.
     *
     * @return rows updated — 0 means the user vanished between publish and callback
     */
    @Modifying
    @Query("UPDATE User u SET u.credentialDeliveredAt = :at WHERE u.id = :id")
    int markCredentialDelivered(@Param("id") Long id, @Param("at") LocalDateTime at);

    /**
     * Stamp {@code last_sign_in_at} (V44) and nothing else — a targeted UPDATE for
     * the same reason as {@link #markCredentialDelivered}: the sign-in path must
     * never write a stale snapshot of any other column back.
     */
    /**
     * {@code SELECT … FOR UPDATE} on one account (V44). The staff lifecycle —
     * resend/adopt, deactivate, reactivate — and invite acceptance take it FIRST,
     * before any other read or write, so they serialise on the account in one
     * order (users, then staff_invites): two concurrent resends cannot leave two
     * live links, and an accept racing a deactivation cannot deadlock.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> lockById(@Param("id") Long id);

    @Modifying
    @Query("UPDATE User u SET u.lastSignInAt = :at WHERE u.id = :id")
    int stampLastSignIn(@Param("id") Long id, @Param("at") LocalDateTime at);

    /**
     * Candidate rows for the staff directory ({@code GET /admin/staff}): every
     * account holding one of {@code staffRoles}, or with a {@code staff_profiles}
     * row. The staff population is small (tens to hundreds of accounts), so the
     * directory filters, sorts and pages this in memory — one query, and a filter
     * can never be bound as an untyped null.
     */
    @Query("SELECT DISTINCT u FROM User u LEFT JOIN u.roles r WHERE r IN :staffRoles "
            + "OR u.id IN (SELECT p.userId FROM StaffProfile p)")
    List<User> findStaffCandidates(@Param("staffRoles") Collection<String> staffRoles);

    /**
     * Takes {@code phone} off account {@code id} only while it still holds it and
     * was never approved (TIC-186). One guarded statement, so an approval that
     * commits first wins (0 rows) and nothing is written back by a stale entity.
     * The persistence context is cleared: callers must not use the entity again.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE User u SET u.phoneNumber = NULL, u.phoneReleasedAt = :now "
            + "WHERE u.id = :id AND u.phoneNumber = :phone AND u.approved = false")
    int releasePhoneOfUnapprovedRegistration(@Param("id") Long id, @Param("phone") String phone,
                                             @Param("now") LocalDateTime now);

    /**
     * Registrations never approved, oldest first, first seen before
     * {@code cutoff} (TIC-186's 30-day expiry). A row with neither time is
     * never chosen: its age is unknown.
     */
    @Query("SELECT u.id FROM User u WHERE u.approved = false "
            + "AND COALESCE(u.createdAt, u.updatedAt) < :cutoff "
            + "ORDER BY COALESCE(u.createdAt, u.updatedAt), u.id")
    List<Long> findUnapprovedRegistrationsBefore(@Param("cutoff") LocalDateTime cutoff,
                                                 org.springframework.data.domain.Pageable page);
}
