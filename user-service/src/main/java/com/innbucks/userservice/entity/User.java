package com.innbucks.userservice.entity;

import com.innbucks.userservice.security.MfaSecretConverter;
import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/*
 * @DynamicUpdate: an entity save writes only the columns that changed. Without
 * it Hibernate rewrote EVERY column from the snapshot the entity was loaded
 * with, so any writer holding a stale copy (loaded before a concurrent change
 * committed) silently put the old values back — a password reset or an admin
 * edit racing a deactivation wrote active = true straight back, reviving the
 * account the deactivation had just switched off. token_version is protected
 * separately (updatable = false, below); this closes the same hole for every
 * other column.
 */
@Entity
@Table(name = "users")
@org.hibernate.annotations.DynamicUpdate
@EntityListeners(AuditingEntityListener.class)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Stable, unguessable cross-service identifier for this user. Distinct
     * from {@link #id}, which is the local Postgres PK and used by every
     * internal FK in user-service. {@code user_uuid} is what we expose over
     * the wire — JWT claims, cross-service FKs (events.tenant_user_uuid,
     * booking_items.redeemed_by_user_uuid), and any FE-facing identifier.
     * Auto-generated at INSERT by the DB default ({@code gen_random_uuid()})
     * if the application doesn't pre-populate it; backfilled for legacy rows
     * in the V20 migration.
     */
    @Column(name = "user_uuid", nullable = false, unique = true, updatable = false)
    private UUID userUuid;

    @Column(nullable = false)
    private String firstName;

    private String middleName;

    @Column(nullable = false)
    private String lastName;

    // No `unique = true` here as of step 4 — the actual constraint is
    // composite (phone_number, home_country); see V18 migration. JPA's
    // unique=true is a schema-generation hint only (ignored under
    // ddl-auto: validate), so the change is cosmetic / honest, not
    // load-bearing.
    //
    // NULLABLE since V44: a staff account (staff_profiles) has NO sign-in
    // phone — a phone on a staff account is a takeover path, because whoever
    // holds the number could reset its password. Their contact number lives on
    // staff_profiles.contact_phone. Every reader must cope with null; Postgres
    // treats NULLs as distinct in uk_users_phone_country, so staff rows never
    // collide on it.
    @Column
    private String phoneNumber;

    @Column(unique = true)
    private String email;

    /** Free-text registered country (e.g. "Zimbabwe"). Account metadata,
     *  carried into the legacy `country` JWT claim. Distinct from
     *  {@link #homeCountry} below, which is the ISO routing key. */
    private String country;

    /**
     * ISO 3166-1 alpha-2 routing key (e.g. {@code ZW}). The customer's
     * home cell — for customer rows it's derived from the MSISDN prefix at
     * registration; for system-user rows it's the deployment's
     * {@code INNBUCKS_COUNTRY}. Defaulted to "ZW" in the builder so test
     * fixtures don't break, but production paths always set it explicitly.
     * Part of the composite {@code uk_users_phone_country} constraint.
     */
    @Column(name = "home_country", nullable = false, length = 2)
    @Builder.Default
    private String homeCountry = "ZW";

    @Column(nullable = false)
    private String password;

    /**
     * The account's role NAMES, referencing {@code roles.name} (V35).
     *
     * <p>Held as strings rather than the {@link Role} enum so an operator-created
     * role is assignable without a redeploy — the point of making roles data.
     * The column was already {@code VARCHAR(255)} with no CHECK constraint (V3,
     * and V22 dropped a stray one that staging had grown), so this is a mapping
     * change only: no migration, and existing rows are already valid.
     *
     * <p>There is no database foreign key to {@code roles} here. Adding one would
     * mean a role deleted out from under a user takes the user row with it (or
     * blocks the delete on a table Hibernate manages as a collection). Instead
     * {@code RoleAdminService} refuses to delete a role anyone still holds, and
     * {@code PermissionResolver} degrades an unresolvable name to "grants
     * nothing" and logs it.
     *
     * <p>{@link Role} survives as a constants holder for the built-ins so
     * code can keep saying {@code Role.SUPER_ADMIN} instead of a bare literal —
     * see {@link #hasRole(Role)}.
     *
     * <p><b>EAGER on purpose, with a {@code @BatchSize}.</b> Nearly every path
     * that loads an account reads its roles, and many do it with no transaction
     * open (open-in-view is off): the admin listings map them in the controller,
     * {@code OrganizationController} hands the caller to
     * {@code OrganizationService.isPlatformOwner}, and {@code JwtFilter}'s
     * perms-less path passes the account to {@code StaffMintFilter.apply} — where
     * a {@code LazyInitializationException} would be swallowed by the filter's
     * catch-all and answered as a bare {@code 401 INVALID_TOKEN}. LAZY would buy
     * nothing on those paths (the set is read anyway) and turn every missed one
     * into an authorization failure. What EAGER did cost was one query per
     * account on every LIST (Hibernate initialises an eager collection of a
     * query result with a select per owner); the batch size makes that one
     * {@code IN} query per 100 accounts. {@code UserAssociationFetchCountIT} pins
     * the counts.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @org.hibernate.annotations.BatchSize(size = 100)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "role", nullable = false)
    @Builder.Default
    private Set<String> roles = new LinkedHashSet<>();

    /**
     * The service bundle names ({@code ticketing}, {@code loyalty}, …) — the
     * token's {@code services} claim and {@code UserResponseDTO.defaultServices}.
     *
     * <p>EAGER with a {@code @BatchSize}, for the reasons {@link #roles} gives:
     * the token mint and every admin listing read it, the listings outside a
     * transaction. The batch size bounds a list to one query per 100 accounts.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @org.hibernate.annotations.BatchSize(size = 100)
    @CollectionTable(name = "user_default_services", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "service", nullable = false)
    @Builder.Default
    private Set<String> defaultServices = new HashSet<>();

    private boolean mfaEnabled = false;

    /**
     * Base32 TOTP shared secret. Stored AES-GCM-encrypted at rest via
     * {@link MfaSecretConverter}; callers see the plaintext.
     */
    @Convert(converter = MfaSecretConverter.class)
    @Column(name = "mfa_secret", columnDefinition = "TEXT")
    private String mfaSecret;

    @Column(nullable = false)
    private boolean active = false;

    // Business-account flag, set at registration. When true the account has a
    // TenantProfile carrying businessName / businessAddress / bpoNumber.
    @Column(name = "is_business", nullable = false)
    private boolean business;

    // Approval gate. Registration creates the account unapproved with an
    // unusable placeholder password; the first SUPER_ADMIN activation approves
    // it and assigns the default password. Guards a later activation toggle
    // from overwriting a password the user has since changed.
    @Column(nullable = false)
    private boolean approved;

    // Forces a password change on next login — set when the default password is
    // assigned at approval, cleared by /auth/change-password.
    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword;

    // Set by CredentialDeliveryListener as soon as ANY channel (email / SMS /
    // WhatsApp) confirms delivery of the temp password. NULL means nothing
    // reached the user — UserAdminService.setActive treats a retried activation
    // on that row as a real retry (re-publishes the event with a fresh temp
    // password) instead of an idempotent no-op. UserResponseDTO exposes this
    // so the admin UI can flag "credentials not delivered, click resend".
    @Column(name = "credential_delivered_at")
    private LocalDateTime credentialDeliveredAt;

    /**
     * When this account's email address was PROVEN (V44) — today only by
     * redeeming a staff invite, which is the one flow that sends a secret to the
     * mailbox and requires it back. NULL means never proven, which is every
     * account created before V44 and every self-registered one. Staff
     * eligibility ({@code StaffEligibility}) requires it, so a role with platform
     * authority never lands on an address nobody has shown they read.
     */
    @Column(name = "email_verified_at")
    private LocalDateTime emailVerifiedAt;

    /**
     * When a session was last ISSUED to this account (V44): a password login
     * that returned tokens, a 2FA verify, or enrolment-complete — not the
     * password step before the second factor, and not a refresh. Written by a
     * targeted UPDATE ({@code UserRepository.stampLastSignIn}), never a
     * load-modify-save, so a sign-in cannot write a stale snapshot back.
     */
    @Column(name = "last_sign_in_at")
    private LocalDateTime lastSignInAt;

    /**
     * When this account's phone was taken back by its proven owner (V60,
     * TIC-186): a Super app or gate sign-in proved the number while it sat on
     * this registration, which was never approved. Written only by
     * {@code UserRepository.releasePhoneOfUnapprovedRegistration}; read by the
     * reviewer, who sees why the registration has no phone.
     */
    @Column(name = "phone_released_at", insertable = false, updatable = false)
    private LocalDateTime phoneReleasedAt;

    // Loyalty scope for shop staff. SHOP_ADMIN and SHOP_USER tokens carry these
    // as JWT claims so loyalty-service can scope shop-level operations without
    // a per-request lookup. Null for non-shop users.
    @Column(name = "loyalty_shop_id")
    private UUID loyaltyShopId;

    @Column(name = "loyalty_merchant_id")
    private UUID loyaltyMerchantId;

    // @Builder.Default is load-bearing: without it Lombok's builder ignores the
    // initializer, and every account created through the builder (all of them:
    // registration, app sign-in, staff create, the seeded admin) was stored
    // with created_at NULL, so the console's "Registered" column was blank on
    // every row. Pinned by UserCreationTimeTest.
    @Column(updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now(ZoneOffset.UTC);

    private LocalDateTime updatedAt;

    /** Acting principal's user_uuid (or JWT email fallback) that created this
     *  account — auto-stamped by JPA auditing (see JpaAuditingConfig). Null for
     *  self-registration / system writes with no authenticated principal. */
    @CreatedBy
    @Column(name = "created_by", updatable = false, length = 255)
    private String createdBy;

    /** Acting principal on the last update (e.g. the admin who activated / reset
     *  this account); null when the update came from an unauthenticated flow. */
    @LastModifiedBy
    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    // Monotonically increasing per-user counter ("session epoch"). Every
    // access JWT carries the value at mint time; JwtFilter rejects tokens
    // whose claim is stale relative to the DB. /auth/login bumps this in
    // the same transaction that revokes all prior refresh-token families,
    // so a second login on any device immediately invalidates the first
    // device's tokens inside user-service (and within 15 min everywhere
    // else, once the access token's natural TTL elapses).
    //
    // updatable = false, deliberately: the column is ONLY ever advanced by the
    // atomic `UPDATE ... SET token_version = token_version + 1 ... RETURNING`
    // statements in UserRepository, issued through
    // com.innbucks.userservice.service.TokenVersionBumper. The old
    // read-modify-write (setTokenVersion(v + 1) then save) lost bumps when two
    // writers raced, and a stale save wrote the pre-deactivation version
    // straight back, reviving the sessions the deactivation had just ended.
    // With the column excluded from entity UPDATEs, no save can move it at all.
    // TokenVersionBumpSitesTest fails on any other writer in src/main.
    @Column(name = "token_version", nullable = false, updatable = false)
    @Builder.Default
    private long tokenVersion = 0;

    /**
     * True on exactly one row at most: the SEEDED platform owner (V52), the
     * SUPER_ADMIN that {@code DataInitializer} seeded or adopted at
     * {@code BOOTSTRAP_ADMIN_EMAIL}. Only the owner may promote an account to
     * SUPER_ADMIN or demote one ({@code PlatformOwnerGuard}); a deputy SUPER_ADMIN
     * holds the same role and wildcard but not this flag. Nobody can act on the
     * owner's account through the admin API.
     *
     * <p>Neither insertable nor updatable, and no setter: an entity save can
     * never move ownership, stale or not. The ONE writer is
     * {@code UserRepository.markPlatformOwner}, called only by
     * {@code DataInitializer} (pinned by {@code PlatformOwnerWriterSitesTest}).
     * The database backs it with {@code uq_users_platform_owner}, a partial
     * unique index that admits a single TRUE row. Unit tests build an owner with
     * the builder; a builder value is never persisted.
     */
    @Column(name = "platform_owner", nullable = false, insertable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private boolean platformOwner;

    /**
     * Running count of consecutive wrong-password attempts. Bumped on
     * every failed /auth/login against this account; reset to 0 on a
     * successful login or when an expired {@link #lockedUntil} window
     * elapses. Once it reaches the configured threshold
     * ({@code innbucks.account-lockout.max-attempts}) the row is locked
     * by stamping {@link #lockedUntil}.
     */
    @Column(name = "failed_login_attempts", nullable = false)
    @Builder.Default
    private int failedLoginAttempts = 0;

    /**
     * Account lockout deadline. {@code null} means not locked; a
     * timestamp in the future means locked until then (returns 423 on
     * every /auth/login). A timestamp in the past means the lockout
     * has elapsed — the next attempt auto-resets both this and
     * {@link #failedLoginAttempts} as part of the same write.
     */
    @Column(name = "locked_until")
    private Instant lockedUntil;

    /**
     * Running count of consecutive wrong TOTP / backup codes at the MFA login
     * step (POST /auth/login/mfa). Kept SEPARATE from
     * {@link #failedLoginAttempts} (OWASP A04/A07, see V31): the password step
     * resets that counter on success, so sharing it would let a
     * password-holding attacker clear their MFA strikes by re-authenticating.
     * Bumped only by the MFA verification path; reset to 0 on a correct code or
     * once an expired {@link #mfaLockedUntil} window elapses.
     */
    @Column(name = "mfa_failed_attempts", nullable = false)
    @Builder.Default
    private int mfaFailedAttempts = 0;

    /**
     * MFA-step lockout deadline. {@code null} means not locked; a timestamp in
     * the future means /auth/login/mfa returns 423 until then (independent of a
     * freshly minted mfaToken). Cleared on a successful code or auto-reset once
     * the window elapses.
     */
    @Column(name = "mfa_locked_until")
    private Instant mfaLockedUntil;

    /**
     * History only: the user_uuid of the EVENT_ORGANIZER that created this
     * account as a team member. Team members were retired by V55 (gate staff
     * are super-app scanners), so nothing writes it any more and it decides
     * nothing; the column stays because rows that once held it still exist.
     *
     * <p>FK to {@link #userUuid} with {@code ON DELETE RESTRICT}, which is why
     * {@code RegistrationRejectionService} still refuses to delete an organizer
     * that a row here names.
     */
    @Column(name = "created_by_organizer_uuid")
    private UUID createdByOrganizerUuid;

    /**
     * Convenience overload for the built-in roles, so call sites keep
     * reading {@code hasRole(Role.SUPER_ADMIN)} rather than a bare string
     * literal — a typo in an enum constant fails to compile, a typo in a literal
     * silently never matches.
     */
    public boolean hasRole(Role role) {
        return role != null && hasRole(role.name());
    }

    /**
     * Whether this row is the seeded platform owner (V52) — Lombok's getter for
     * {@link #platformOwner}, spelled out because callers read it as a question
     * about the account, not a column.
     */
    public boolean isPlatformOwner() {
        return platformOwner;
    }

    /** Whether the account holds this role name — built-in or operator-created. */
    public boolean hasRole(String roleName) {
        return roles != null && roleName != null && roles.contains(roleName);
    }

    /**
     * A MUTABLE role-name set from built-in constants, for the {@code .roles(…)}
     * builder calls that seed an account with a known role.
     *
     * <p>Mutable on purpose: the result is handed to Hibernate as the entity's
     * {@code @ElementCollection} instance, and later code (role grants in
     * {@code ServiceRequestService}, {@code UserAdminService.setRoles}) mutates
     * that collection in place rather than replacing the reference. An immutable
     * {@code Set.of(…)} here would compile and then throw at the first grant.
     */
    public static Set<String> roleNames(Role... roles) {
        Set<String> names = new LinkedHashSet<>();
        for (Role role : roles) {
            if (role != null) names.add(role.name());
        }
        return names;
    }

    /**
     * Assigns a fresh {@link #userUuid} when the row is first persisted, so
     * the column is populated whether the caller built the entity through
     * the builder, the no-args constructor, or any other path. The DB has a
     * matching {@code DEFAULT gen_random_uuid()} (V20) as a backstop for
     * direct-SQL inserts (test fixtures, Flyway data migrations), but the
     * application-side assignment lets the calling code read the value back
     * immediately without a refetch.
     */
    @PrePersist
    void assignUserUuidIfMissing() {
        if (userUuid == null) {
            userUuid = UUID.randomUUID();
        }
    }

    @PreUpdate
    void stampUpdatedAt() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    /**
     * The BUILT-IN roles: the nine V35 seeded, plus the three call-center and
     * fraud-desk roles V43 seeded.
     *
     * <p>Since V35 this is no longer the closed set of roles the platform can
     * have — roles live in the {@code roles} table and an operator creates more
     * through {@code POST /admin/roles}. What this enum still is: the names that
     * <em>code</em> references directly, so they can be written as constants
     * instead of literals and a typo fails the build. Every constant here has a
     * matching {@code builtin = true} row seeded by a migration (V35 or V43;
     * {@code BuiltInRoleSeedTest} pins it), and
     * {@code RoleAdminService} refuses to delete or rename those rows precisely
     * because this enum (and {@code Services.BUNDLE_ROLES}, and
     * {@code DataInitializer}) still names them.
     *
     * <p>Do NOT add a constant here for a new operator-facing role — create it
     * through the API. Add one only when this service's own code needs to name
     * the role, which in practice means a {@code @PreAuthorize} or a seed does.
     */
    public enum Role {
        SUPER_ADMIN,
        // Internal platform staff. Unlike the roles below, these are NOT scoped
        // to a tenant, merchant, shop or organizer — they are platform-side
        // people, so they carry no scoping claim and nothing derives a service
        // bundle from them (see Services.BUNDLE_ROLES).
        //
        // Both are treated as system users everywhere that distinction is drawn
        // from "not CUSTOMER" — most importantly MfaPolicy, so a holder is
        // subject to the same MFA enrolment/challenge rules as any other staff
        // account, and UserRepository's system-user projection, so they show up
        // in the SUPER_ADMIN user list rather than the customer list.
        //
        // They are assigned via PUT /admin/users/{id}/roles. Neither grants
        // access to any endpoint on its own yet: no @PreAuthorize names them, so
        // a holder authenticates and is authorized for exactly what a
        // role-less account is. Add them to the specific @PreAuthorize lists
        // when their remit is decided, rather than pre-emptively here.
        PRODUCT_OFFICER,
        PRODUCT_MANAGER,
        EVENT_ORGANIZER,
        // TEAM_MEMBER (an organizer's gate-staff account) was retired by V55:
        // gate staff are super-app scanners in event-service. Don't re-add it.
        MERCHANT_ADMIN,
        // Shop-level staff. SHOP_ADMINs are created by a MERCHANT_ADMIN and
        // manage staff at a specific shop. SHOP_USERs are created by a
        // SHOP_ADMIN and operate the POS at that shop.
        SHOP_ADMIN,
        SHOP_USER,
        CUSTOMER,
        // Customer support (V43). Platform staff like PRODUCT_*: not scoped to a
        // business, MFA-required (any non-CUSTOMER role makes a system user),
        // and NAMED staff roles (StaffRoles.NAMED), so assigning one needs the
        // caller to hold it or the wildcard. Constants because StaffRoles names
        // them. Their V43 grants are the device-security permissions — the only
        // support permissions enforced so far; the support console adds more.
        //
        // Deliberately NOT in booking/event's PLATFORM_STAFF_ROLES, and never to
        // be named in a hasRole(): an agent reaches customer data only through
        // user-service endpoints that check a permission.
        CALL_CENTER_AGENT,
        // Same grants as the agent today; diverges as supervisor-only support
        // actions (refunds, reversals, dispute decisions) land.
        CALL_CENTER_SUPERVISOR,
        // An ADD-ON role, held together with an agent or supervisor role: bans,
        // fraud holds and lifting them (device-security:fraud).
        FRAUD_DESK,
        // Sells tickets for an organizer (V56). Grants NO permission and no
        // authority of its own: what an agent may sell is decided live by
        // event-service's team membership on every sale. It exists so MfaPolicy
        // treats a Foundry-portal agent as a system user (forced 2FA), while the
        // InnBucks app's phone-proof session stays CUSTOMER-scoped. A business
        // built-in (StaffRoles.BUSINESS_BUILT_INS), so a PLATFORM code can never
        // be added to it. Added only by the sales-agent invite accept
        // (SalesAgentInviteService), always beside CUSTOMER.
        SALES_AGENT
    }
}
