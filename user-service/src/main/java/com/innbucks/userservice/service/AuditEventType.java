package com.innbucks.userservice.service;

/**
 * Enumeration of event types written to {@code audit_events}.
 *
 * <p>Adding a new value here is the right way to surface a new
 * sensitive action — the underlying column is {@code VARCHAR(64)}
 * to keep this flexible without an enum-table join.
 *
 * <p>Naming convention: {@code <DOMAIN>_<ACTION>_<RESULT?>} where
 * the suffix is omitted when there's no SUCCESS / FAILURE polarity
 * worth distinguishing in the type itself (the {@code outcome}
 * column carries that).
 */
public enum AuditEventType {
    /** Successful /auth/login. */
    AUTH_LOGIN_SUCCESS,
    /**
     * Failed /auth/login. The {@code failure_reason} narrows it:
     * {@code unknown_identifier}, {@code wrong_password},
     * {@code account_inactive}.
     */
    AUTH_LOGIN_FAILURE,
    /**
     * Locked-account /auth/login attempt — fired when the user
     * tries to authenticate against a row whose {@code locked_until}
     * is still in the future. Separate from AUTH_LOGIN_FAILURE so
     * dashboards can break out "locked account being probed" from
     * "wrong-password volume".
     */
    AUTH_LOGIN_REJECTED_LOCKED,
    /**
     * Lockout threshold crossed on this attempt — i.e. the 7th
     * consecutive wrong-pw landed and {@code locked_until} just
     * got stamped. Pairs with the AUTH_LOGIN_FAILURE that fired on
     * the same request.
     */
    AUTH_ACCOUNT_LOCKED,
    /** Successful /auth/refresh — token family rotated. */
    AUTH_REFRESH_SUCCESS,
    /**
     * /auth/refresh fired with a token that was already rotated
     * (replay) — the entire family is revoked as a side effect.
     */
    AUTH_REFRESH_REUSE_DETECTED,
    /**
     * /auth/refresh from a device id that doesn't match the one
     * the family was bound to at login — family revoked.
     */
    AUTH_REFRESH_DEVICE_MISMATCH,
    /**
     * /auth/refresh refused because the account's CURRENT role set mandates
     * 2FA but nothing is enrolled — the roles were widened (or the secret was
     * admin-reset) while the session was live. Not theft: the refresh token is
     * genuine, so the family is NOT revoked; the user simply has to log in
     * again and enrol. Worth a row because it is the audit trail of an account
     * that gained privilege without ever passing a second factor.
     */
    AUTH_REFRESH_MFA_REQUIRED,
    /**
     * /auth/refresh or /auth/organization-context refused because the account
     * has been DEACTIVATED. Every refresh family the account still held is
     * revoked as a side effect. Not theft — the token is genuine — so it is
     * recorded here rather than as {@link #AUTH_REFRESH_REUSE_DETECTED}, which
     * would page the token-reuse alert for every deactivated user.
     */
    AUTH_REFRESH_ACCOUNT_INACTIVE,
    /** /auth/logout — explicit user-initiated session termination. */
    AUTH_LOGOUT,
    /** /auth/change-password completed. */
    AUTH_PASSWORD_CHANGED,
    /**
     * /auth/change-password refused: the current password was wrong. Whoever sent it
     * holds the account's session but not its password, which is what a stolen
     * session looks like. {@code metadata} carries {@code attempts} and
     * {@code locked}; at most the lockout threshold of rows per lock, because a
     * locked change is refused without a row.
     */
    AUTH_PASSWORD_CHANGE_FAILURE,
    /** Rate-limit threshold exceeded on /auth/login or /auth/refresh. */
    AUTH_RATE_LIMITED,
    /**
     * Successful /auth/exchange — a middleware-signed assertion was traded
     * for a CUSTOMER session. Metadata {@code newAccount} says whether the
     * customer row was created on this call.
     */
    AUTH_FEDERATED_LOGIN_SUCCESS,
    /**
     * /auth/exchange refused. The {@code failure_reason} narrows it:
     * {@code bad_assertion} (signature/claims), {@code replay} (jti already
     * spent), {@code not_a_customer} (the phone belongs to a staff account),
     * {@code account_inactive}, {@code unnormalisable_phone}. The client
     * always sees the same opaque 401.
     */
    AUTH_FEDERATED_LOGIN_REJECTED,
    /**
     * Successful {@code POST /auth/gate/sign-in} (V57): an SMS code was traded
     * for a GATE_SCANNER-only session in the Organizer app. Metadata
     * {@code newAccount} says whether a customer account was created for the
     * number on this call.
     */
    AUTH_GATE_SIGN_IN_SUCCESS,
    /**
     * {@code POST /auth/gate/sign-in} refused. {@code failure_reason}:
     * {@code wrong_code} (wrong, expired or never sent: a number on no team is
     * never sent one), {@code account_inactive}. The caller sees the same 401
     * for both.
     */
    AUTH_GATE_SIGN_IN_REJECTED,

    /**
     * SUPER_ADMIN approved a system user's first activation — combines the
     * activation itself with the assignment of a one-time temporary password
     * (randomly generated per user, force-changed on first login). Fires at
     * most once per user (the {@code approved} flag makes the path one-shot).
     * Distinct from {@link #USER_ACTIVATED} so dashboards can break out "new
     * account approvals" (compliance-relevant) from routine reactivation traffic.
     */
    USER_APPROVED,
    /**
     * A registration still pending approval was REJECTED
     * ({@code PUT /admin/users/{id}/reject}): the never-approved account and the
     * business its registration created were removed, so the same email, phone
     * and TIN can register again. Written fail-closed
     * ({@code AuditService.recordRequired}) as the transaction's last statement —
     * once the rows are gone this is the only record of who was rejected, by
     * whom and why. Target is the account's {@code userUuid}; metadata carries
     * the reason, the numeric {@code userId}, the deleted organization ids, the
     * memberships removed elsewhere, the business name, and the email and phone
     * MASKED — enough to recognise the applicant without the chain holding their
     * contact details.
     */
    USER_REGISTRATION_REJECTED,
    /**
     * A phone proved in the Super app ({@code /auth/exchange}) or at the gate
     * ({@code /auth/gate/sign-in}) was taken back from a business registration
     * that was never approved (TIC-186, owner decision 2026-12-16: proof wins).
     * The registration stays, without the phone, stamped
     * {@code phone_released_at} for its reviewer. Actor = the phone (masked in
     * metadata), target = the registration's {@code userUuid}; metadata
     * {@code via} (exchange | gate) and the registration's numeric id.
     */
    REGISTRATION_PHONE_RELEASED,
    /**
     * A business registration was added to the InnBucks app account that
     * already holds its phone ({@code POST /auth/register} with {@code phoneCode};
     * {@code BusinessRegistrationService}), after the phone was proven with a
     * code. The account gained an email, its name (when it still had the
     * placeholder) and the business details, and a PENDING service request per
     * service. No role: those arrive with approval. Written fail-closed
     * ({@code recordRequired}) as the transaction's last statement, because the
     * email it set is where password resets now go. Actor and target are the
     * account's {@code userUuid}; metadata carries the services, the request
     * ids and the email MASKED.
     */
    BUSINESS_ADDED_TO_EXISTING_ACCOUNT,
    /**
     * A sales agent accepted their Foundry portal invite
     * ({@code POST /auth/sales-agent-invite/accept}, V56;
     * {@code SalesAgentInviteService}), after proving the invite's phone with a
     * code: the InnBucks account on that phone (created when there was none)
     * now holds CUSTOMER and SALES_AGENT, the invite's email (when it had none)
     * and the password they chose. Written fail-closed ({@code recordRequired})
     * as the transaction's last statement, because the email and password it
     * sets are a new way into the account. Actor and target are the account's
     * {@code userUuid}; metadata carries the invite and team-member ids, the
     * organizer's uuid, what changed, and the email and phone MASKED.
     */
    SALES_AGENT_PORTAL_ACCESS_GRANTED,
    /**
     * A used, revoked or expired sales-agent invite token presented again
     * (FAILURE row, fail-open). Names the invite and its team member, never the
     * token.
     */
    SALES_AGENT_INVITE_REPLAYED,
    /**
     * SUPER_ADMIN re-activated an already-approved user — admin lifted a
     * previous deactivation, no password reset involved.
     */
    USER_ACTIVATED,
    /** SUPER_ADMIN deactivated a user — account can no longer log in. */
    USER_DEACTIVATED,
    /**
     * A merchant admin, shop admin or SUPER_ADMIN switched a shop-staff member
     * off through {@code POST /admin/shop-staff/{userUuid}/deactivate} (FC-86).
     * Every session ended with it. REQUIRED audit. Target = the account's userUuid.
     */
    SHOP_STAFF_DEACTIVATED,
    /** The same callers switched a shop-staff member back on (FC-86). REQUIRED audit. */
    SHOP_STAFF_REACTIVATED,
    /**
     * SUPER_ADMIN reset a system user's temporary password — mints a fresh
     * random password, re-flags must-change, and re-delivers it. The recovery
     * path for when the original onboarding notification never reached the
     * user (every delivery channel failed). Never fired for a SUPER_ADMIN
     * target (that credential is owned by the bootstrap env seed).
     */
    USER_TEMP_PASSWORD_RESET,
    /**
     * SUPER_ADMIN replaced a user's role set via {@code PUT /admin/users/{id}/roles}.
     * Privilege-change events are the ones an auditor reads first, so the metadata
     * carries both sides of the change ({@code previousRoles} / {@code newRoles})
     * rather than just the end state — "who became a MERCHANT_ADMIN, and what were
     * they before" is not reconstructable from the end state alone.
     *
     * <p>Never fired for a SUPER_ADMIN target and never fired for a change that
     * grants SUPER_ADMIN — both are refused before the write.
     */
    USER_ROLES_CHANGED,

    /**
     * The seeded platform owner promoted an account to SUPER_ADMIN through
     * {@code POST /admin/super-admins/{userId}} (V52) — a deputy SUPER_ADMIN.
     * Actor = the owner, target = the promoted account; metadata carries both
     * role sets and what the sign-out ended. REQUIRED
     * ({@code AuditService.recordRequired}, the transaction's last statement):
     * a promotion that cannot be recorded is not made.
     */
    SUPER_ADMIN_PROMOTED,

    /**
     * The seeded platform owner took SUPER_ADMIN off a deputy through
     * {@code DELETE /admin/super-admins/{userId}} (V52). Same shape and the same
     * REQUIRED rule as {@link #SUPER_ADMIN_PROMOTED}. Never fired for the owner
     * itself, which cannot be demoted.
     */
    SUPER_ADMIN_DEMOTED,

    /**
     * A role was created through {@code POST /admin/roles} (V35). Carries the
     * role name and the permissions it was granted.
     *
     * <p>Audited for the same reason {@link #USER_ROLES_CHANGED} is, one level
     * up: since roles became data, "what could this role do at the time" is no
     * longer answerable from the code, and the current table only shows the end
     * state. Without these three events, an admin could mint a role, use it, and
     * delete it, leaving nothing behind.
     */
    ROLE_CREATED,

    /**
     * A role's permission set was replaced through
     * {@code PUT /admin/roles/{name}/permissions}. Records BOTH the previous and
     * new sets — a temporary widening that is reverted is exactly the shape of
     * event the end state cannot show.
     */
    ROLE_PERMISSIONS_CHANGED,

    /**
     * A custom role was deleted through {@code DELETE /admin/roles/{name}}.
     * Records the permissions it held, so the row remains interpretable after
     * the role itself is gone. Never fired for a built-in (refused) or for a
     * role any account still holds (refused).
     */
    ROLE_DELETED,

    /**
     * X-Internal-Token validation failed on a /users/internal/** endpoint.
     * Fires from every Internal*Controller after MessageDigest.isEqual rejects
     * (or the presented header is missing / the server-side token is unset).
     * The {@code failure_reason} narrows it: {@code token_missing},
     * {@code token_mismatch}, {@code token_not_configured}. {@code metadata}
     * carries the {@code path} and {@code presentedTokenLength} — NEVER the
     * token itself.
     *
     * <p>The internal-token surface is the platform's S2S trust boundary;
     * silent 401s here hide both prod misconfiguration AND active probing.
     */
    AUTH_INTERNAL_TOKEN_FAILURE,

    // --- A09 coverage additions -------------------------------------------

    /** /auth/reset-password (forgot-password) completed. Distinct from
     *  {@link #AUTH_PASSWORD_CHANGED} (authenticated self-service change) so a
     *  spike in unauthenticated resets is separable from routine changes. */
    AUTH_PASSWORD_RESET,
    /** A locked account crossed its {@code locked_until} and was auto-unlocked
     *  on the next attempt — the counterpart to {@link #AUTH_ACCOUNT_LOCKED}. */
    AUTH_ACCOUNT_UNLOCKED,
    /** A 403 forbidden — an authenticated principal was denied an action it
     *  lacks the role/ownership for. Fired from the access-denied handler. */
    AUTHZ_DENIED,

    /** TOTP MFA enrolment completed (secret confirmed, backup codes issued). */
    MFA_ENROLLED,
    /** MFA disabled by the user (self-service). */
    MFA_DISABLED,
    /** MFA reset/cleared by an admin for another user (recovery path). */
    MFA_ADMIN_RESET,
    /** A single-use MFA backup recovery code was consumed at login. */
    MFA_BACKUP_CODE_USED,

    // TEAM_MEMBER_DISABLED was here until V55 retired team members. Rows that
    // carry it stay on the chain: the event type is stored as text.
    /** The first-run bootstrap SUPER_ADMIN was seeded from the env credential. */
    BOOTSTRAP_ADMIN_CREATED,
    /**
     * A pre-existing account already held BOOTSTRAP_ADMIN_EMAIL and was NOT the
     * platform admin, so the seeder refused to adopt it. The row was left
     * untouched; failure_reason names what disqualified it.
     */
    BOOTSTRAP_ADMIN_SEED_REFUSED,
    /**
     * A pre-existing, unprivileged row at BOOTSTRAP_ADMIN_EMAIL was adopted as
     * the platform SUPER_ADMIN (the legacy-admin migration path). A privilege
     * grant to an account the seeder did not create, so it is audited.
     */
    BOOTSTRAP_ADMIN_ADOPTED,

    /**
     * Organizations (V39). Membership and products are business authority —
     * who may speak for a business, and what it may use — so, like role
     * changes, every move is on the tamper-evident chain. The target is the
     * organization id; the affected person is named by userUuid in the
     * metadata, never by email.
     */
    ORGANIZATION_CREATED,
    ORGANIZATION_UPDATED,
    ORGANIZATION_MEMBER_ADDED,
    ORGANIZATION_MEMBER_ROLE_CHANGED,
    ORGANIZATION_MEMBER_REMOVED,
    ORGANIZATION_PRODUCT_GRANTED,
    /**
     * {@code POST /admin/organizations/{id}/suspend} (V44): the organization
     * stops being ACTIVE, so its members' organization claims drop at their
     * next request. Written fail-closed ({@code recordRequired}).
     */
    ORGANIZATION_SUSPENDED,
    /**
     * {@code POST /admin/organizations/{id}/products/{product}/suspend} (V53):
     * one service of a business stops, its people are signed out, and (loyalty)
     * its cashiers and till keys with them. REQUIRED, last statement.
     */
    ORGANIZATION_PRODUCT_SUSPENDED,
    /** {@code .../reinstate} (V53): the service is ACTIVE again. REQUIRED, last statement. */
    ORGANIZATION_PRODUCT_REINSTATED,

    /**
     * POS API keys (V51). A key acts as a cashier for a merchant with no person
     * and no second factor behind it, so issuing and revoking one are changes to
     * who can move value: written fail-closed ({@code recordRequired}). Target id
     * is the key id; the key itself is never recorded.
     */
    POS_API_KEY_CREATED,
    POS_API_KEY_REVOKED,

    /**
     * Staff accounts (V44). Every one is a change to who holds platform
     * authority, so the SUCCESS rows are written fail-closed
     * ({@code AuditService.recordRequired}) as the transaction's last
     * statement. Target is the account's numeric {@code users.id}, target type
     * {@code USER}; metadata carries {@code targetEmail}, {@code roles},
     * {@code note} (at most 500 characters) and, on a refusal,
     * {@code failure_reason}.
     */
    STAFF_INVITED,
    /** A new invite for an INVITED account, or the adoption of a legacy one ({@code adoption: true}). */
    STAFF_INVITE_RESENT,
    /** The invite was redeemed: password set, mailbox proven, old sign-in material stripped. Actor = the user. */
    STAFF_INVITE_ACCEPTED,
    /**
     * A used, revoked or expired invite was presented again — a FAILURE row
     * naming the account. Also counted on {@code user.staff.invite.replayed}.
     * The client gets the same opaque {@code invite_invalid} either way.
     */
    STAFF_INVITE_REPLAYED,
    STAFF_DEACTIVATED,
    STAFF_REACTIVATED,
    /**
     * A FAILURE row for every refusal of the staff rules: a grant to an
     * ineligible account, a PLATFORM code added to a role with ineligible
     * holders, a staff account joining a business, an accept that is no longer
     * eligible. {@code failure_reason} says which.
     */
    STAFF_GRANT_REFUSED,

    /**
     * DTX device security (V40). Only the state changes a PERSON makes land on
     * the chain — the call center or fraud desk in the admin portal, or the
     * customer on *569# — because those are the ones an auditor must be able
     * to trust after the fact ("who unlocked this phone the day before the
     * fraud?"). The high-volume automatic decisions are in
     * {@code device_security_events}; putting every sign-in and every silent
     * renewal on the chain would serialise sign-ins on its head lock. Target is
     * the device's public id; the number rides in metadata masked to its last 4.
     */
    DEVICE_SECURITY_BLOCKED,
    DEVICE_SECURITY_BANNED,
    DEVICE_SECURITY_UNLOCKED,
    DEVICE_SECURITY_REVOKED,
    DEVICE_SECURITY_TRUST_RESET,
    DEVICE_SECURITY_OTP_VOIDED,
    DEVICE_SECURITY_FRAUD_FLAG_CHANGED,
    /**
     * The broker or USSD service presented a missing or wrong {@code x-api-key}
     * on a device-security partner endpoint — the same S2S-boundary signal as
     * {@link #AUTH_INTERNAL_TOKEN_FAILURE}, for the two external callers.
     */
    DEVICE_SECURITY_PARTNER_KEY_FAILURE,

    /**
     * Customer support (V45/V46) — a support agent changing a customer's
     * Foundry console account through {@code /admin/support/console-users/**}.
     * Sealed FAIL-CLOSED ({@code recordRequired}, the transaction's last
     * statement): an in-process support write that cannot be recorded is not
     * made. Actor = the agent ({@code authentication.getName()}); target = the
     * account's {@code users.id}; metadata carries the masked customer key,
     * {@code lookupId}, {@code idempotencyKey}, the cleaned note and
     * {@code outcome}. Lookups themselves are NOT on the chain — they go to
     * {@code support_access_log} (D10: the chain's head lock would serialise
     * every search).
     */
    SUPPORT_CONSOLE_ACCOUNT_UNLOCKED,
    SUPPORT_CONSOLE_PASSWORD_RESET_SENT,
    SUPPORT_CONSOLE_MFA_RESET,
    /**
     * The bank's support portal (FC-61): an agent's account created at its
     * first exchange, an agent's support roles changed by the portal's note,
     * and an exchange refused after the portal key and address were accepted
     * (a bad note, a replay, an agent InnBucks switched off). A wrong key or
     * address is counted and logged only, never audited: an attacker without
     * the key must not be able to write to the chain.
     */
    SUPPORT_PORTAL_AGENT_CREATED,
    SUPPORT_PORTAL_AGENT_ROLES_CHANGED,
    SUPPORT_PORTAL_TOKEN_REJECTED,
    /**
     * An InnBucks app (DTX) write made through customer support
     * ({@code /admin/support/innbucks-app/**}): block, ban, unlock, remove,
     * reset trust, fraud flag or cancel codes. REQUIRED, sealed last like the
     * console writes; metadata names the {@code op}, the lookup, the
     * Idempotency-Key and the cleaned note. The state change itself also has its
     * own {@code DEVICE_SECURITY_*} row, written by the device-security code.
     */
    SUPPORT_INNBUCKS_APP_ACTION,
    /**
     * "Sign out of the Super app": every session of the number's account ended
     * (token version bumped, refresh families revoked) and its phones blocked.
     * REQUIRED, sealed last. Target = the number, masked.
     */
    SUPPORT_SUPER_APP_SIGNED_OUT,
    /**
     * A support write refused for who it was aimed at — the agent's own account
     * ({@code support_self_action}) or an InnBucks staff account
     * ({@code staff_target_requires_supervisor}, {@code console_staff_account}).
     * A FAILURE row, fail-open like every refusal: these are the attempts an
     * insider-threat review looks for.
     */
    SUPPORT_ACTION_REFUSED
}
