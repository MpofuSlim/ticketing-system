package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.util.MsisdnValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;

/**
 * Forgot-password flow for logged-OUT users, started by EITHER phone number OR
 * email:
 * <ol>
 *   <li>{@link #requestReset} resolves the user by the supplied identifier and
 *       sends a reset OTP on the matching channel — email code to an email,
 *       SMS/WhatsApp code to a phone. Always silent for an unknown identifier
 *       (no SMS/email spam, no account enumeration); the controller always
 *       returns 200.</li>
 *   <li>{@link #resetPassword} verifies the OTP (keyed by the same identifier),
 *       checks the new password was entered identically twice, sets it, and
 *       forces a clean slate — revokes every refresh token, bumps
 *       {@code token_version}, forgets every remembered device and clears any
 *       failed-login lockout.</li>
 * </ol>
 *
 * <p>Lives outside {@link AuthService} on purpose (it needs {@link OtpService}
 * and AuthService is widely unit-constructed). Reuses
 * {@link AuthService.PasswordChangeException} (mapped to 400) for a consistent
 * FE error shape. When both identifiers are supplied, email wins (system users
 * are email-first).
 *
 * <p><b>Staff reset by email only.</b> For an account holding a staff role
 * ({@link com.innbucks.userservice.security.StaffRoles}) both steps are no-ops by
 * PHONE — the request sends nothing, the consume step answers "Invalid or
 * expired code" — with the same 200 / 400 an unknown number gets. A phone on a
 * staff account is a takeover path: whoever holds the number (a SIM swap, or a
 * squatter's phone left on a legacy account) could otherwise set the password of
 * an account with platform-wide authority. The email reset is unchanged. Since
 * V44 the same holds for any account with a staff profile, and an INVITED staff
 * account (invite not yet redeemed) resets by NO identifier at all.
 *
 * <p><b>A bank support-portal agent's account never resets</b> (FC-85, owner
 * decision 2026-12-08), by any identifier: forgot-password is the same silent
 * no-op as an unknown address, and reset-password answers "Invalid or expired
 * code" before the code is looked at. Those accounts sign in only through the
 * portal's exchange ({@link com.innbucks.userservice.security.SupportPortalAgents});
 * a code guessed or requested elsewhere must never give one a password.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordResetService {

    /**
     * Per-(account, address) sign-in strikes (TIC-186, V59). A reset here clears
     * every address. Optional so a plain unit test can build this class with {@code new}.
     */
    private LoginLockoutStore loginLockoutStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginLockoutStore(LoginLockoutStore loginLockoutStore) {
        this.loginLockoutStore = loginLockoutStore;
    }

    private void clearLoginLockouts(Long userId) {
        if (loginLockoutStore != null && userId != null) {
            loginLockoutStore.clearAll(userId);
        }
    }

    private final OtpService otpService;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditService auditService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final TokenVersionBumper tokenVersionBumper;
    /** Tells whether an account holds a staff role — the phone-reset refusal. */
    private final RoleGrantGuard roleGrantGuard;
    /**
     * Staff profiles (V44): a profiled account never resets by phone either, and
     * an INVITED one never resets at all, by any identifier — until the invite is
     * redeemed the account has no password anyone chose, and a reset would be a
     * way to set one without proving the mailbox.
     */
    private final StaffEligibility staffEligibility;
    /** Bank support-portal agents (FC-85): never reset, by any identifier. */
    private final com.innbucks.userservice.security.SupportPortalAgents supportPortalAgents;

    /** This cell's country pin — region hint for normalising a reset phone to
     *  E.164 so the OTP key and the user lookup match what registration stored. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry = "ZW";

    /**
     * {@link #requestReset}'s and {@link #resetPassword}'s gates read in a
     * read-only transaction of their own; the send, or the code check and the
     * password hash, follow it (see {@link TransactionPhases}). A setter so the
     * plain-{@code new} unit tests keep their construction; with none set the
     * phases run inline.
     */
    private TransactionTemplate readOnlyTx;
    /** {@link #resetPassword}'s one write transaction. */
    private TransactionTemplate writeTx;

    @Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        this.readOnlyTx = template;
        this.writeTx = new TransactionTemplate(transactionManager);
    }

    /**
     * "Remember this device" trust: a remembered device skips the second factor, so
     * a reset forgets every one, as a password change does. Optional so a plain unit
     * test can build this class with {@code new}.
     */
    private DeviceTrustService deviceTrustService;

    @Autowired(required = false)
    void setDeviceTrustService(DeviceTrustService deviceTrustService) {
        this.deviceTrustService = deviceTrustService;
    }

    /**
     * Step 1 — send the reset OTP to whichever channel the identifier names.
     * No code for unknown users, and for DEACTIVATED ones: a reset set
     * while the account is off would be live the moment an administrator
     * switched it back on — a password planted for after the reactivation,
     * chosen by whoever held the phone or mailbox at the time. The caller sees
     * the same 200 either way, so the account's state is not revealed.
     *
     * <p><b>Every request spends the identifier's quota</b> (2026-12-17,
     * bot-abuse batch 5): one that sends nothing is counted by
     * {@link OtpService#countPasswordResetRequest} under the same key and rules
     * as a real send, so a 429 (its message and wait included) says nothing
     * about whether the identifier has an account either; before, only an
     * existing account's 4th request was refused. A real send's message leaves
     * off the request thread, so neither the time taken nor a delivery failure
     * tells them apart.
     *
     * <p>Not {@code @Transactional}: every gate below is decided in a read-only
     * transaction, and the code is issued and sent AFTER it, by
     * {@link OtpService}, which commits the code before the message leaves and
     * holds no transaction across the SMS / WhatsApp / email round trip. Only
     * WHERE the send runs changed — every branch and every answer is as before.
     */
    public void requestReset(String phoneNumber, String email) {
        Identifier id = resolveIdentifier(phoneNumber, email);
        if (id.value().length() > MAX_IDENTIFIER_LENGTH) {
            // Longer than any account's email or phone column: it can name no
            // account, so the answer is the same 200 whatever, and nothing
            // caller-chosen of that size is written as a quota key.
            countRequest(false);
            return;
        }
        if (!Boolean.TRUE.equals(TransactionPhases.inTransaction(readOnlyTx, () -> mayReset(id)))) {
            // The same quota a real send spends, so the 4th request in 10
            // minutes (and the 21st in a day, and a request while the cell's
            // SMS ceiling is reached) is the same 429 for an identifier with no
            // account as for one with an account (2026-12-17, bot-abuse batch 5).
            otpService.countPasswordResetRequest(id.value(), !id.email());
            countRequest(false);
            return;
        }
        if (id.email()) {
            otpService.sendPasswordResetOtpToEmail(id.value());
        } else {
            otpService.sendPasswordResetOtpToPhone(id.value());
        }
        countRequest(true);
    }

    /**
     * The longest identifier that can name an account: {@code users.email} and
     * {@code users.phone_number} are {@code VARCHAR(255)}, and so is the quota
     * row's key ({@code otp_retry_attempts.phone_number}).
     */
    static final int MAX_IDENTIFIER_LENGTH = 255;

    /** Forgot-password requests by outcome; registered at zero. Null in plain unit tests. */
    public static final String REQUEST_METRIC = "user.password_reset.request";
    private io.micrometer.core.instrument.Counter requestsSent;
    private io.micrometer.core.instrument.Counter requestsNotSent;

    @Autowired(required = false)
    void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry registry) {
        if (registry == null) return;
        requestsSent = io.micrometer.core.instrument.Counter.builder(REQUEST_METRIC).tag("outcome", "sent")
                .description("Forgot-password requests that issued a code").register(registry);
        requestsNotSent = io.micrometer.core.instrument.Counter.builder(REQUEST_METRIC).tag("outcome", "not_sent")
                .description("Forgot-password requests that only spent the identifier's quota (no account, "
                        + "or one that never resets this way)")
                .register(registry);
    }

    private void countRequest(boolean sent) {
        io.micrometer.core.instrument.Counter c = sent ? requestsSent : requestsNotSent;
        if (c != null) c.increment();
    }

    /**
     * {@link #requestReset}'s gates. True = issue a code. Each refusal is the
     * same silent no-op it always was.
     */
    private boolean mayReset(Identifier id) {
        Optional<User> user = id.email()
                ? userRepository.findByEmail(id.value())
                : userRepository.findByPhoneNumber(id.value());
        if (user.isEmpty()) {
            log.info("Password-reset requested for unknown {} — no-op", id.email() ? "email" : "phone");
            return false;
        }
        if (deactivated(user.get())) {
            log.info("Password-reset requested for a deactivated account userId={} — no-op", user.get().getId());
            return false;
        }
        if (staffEligibility.isInvitePending(user.get())) {
            log.info("Password-reset requested for an INVITED staff account userId={} — no-op (invite pending)",
                    user.get().getId());
            return false;
        }
        if (supportPortalAgents.isAgent(user.get())) {
            log.warn("Password-reset requested for a support-portal agent account userId={} — no-op "
                    + "(portal sign-in only)", user.get().getId());
            return false;
        }
        if (!id.email() && (roleGrantGuard.holdsStaffRole(user.get()) || staffEligibility.isProfiled(user.get()))) {
            log.info("Password-reset requested BY PHONE for a staff account userId={} — no-op (staff reset by email)",
                    user.get().getId());
            return false;
        }
        return true;
    }

    /**
     * Customer support's reset ({@code POST /admin/support/console-users/{id}/send-password-reset}):
     * the same gates as {@link #requestReset} by EMAIL, but the code is issued in
     * the caller's transaction and emailed only after it commits
     * ({@link OtpService#sendPasswordResetOtpToEmailAfterCommit}) — the caller
     * seals the action in that transaction, and a code must not go out for an
     * action whose seal failed. Returns false (nothing issued) where
     * {@link #requestReset} would silently no-op, so the caller can say so
     * instead of claiming a code is on its way.
     *
     * Support's own per-account quota is the caller's; this never counts
     * against the address's forgot-password limit.
     *
     * @param onDelivery told, after commit, whether the email was accepted
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean requestResetForSupport(String email, java.util.function.Consumer<Boolean> onDelivery) {
        if (email == null || email.isBlank()) return false;
        String address = email.strip();
        Optional<User> user = userRepository.findByEmail(address);
        if (user.isEmpty() || deactivated(user.get()) || staffEligibility.isInvitePending(user.get())
                || supportPortalAgents.isAgent(user.get())) {
            log.info("Support password reset not issued userId={} (unknown, deactivated, invite pending or "
                            + "a support-portal agent)",
                    user.map(User::getId).orElse(null));
            return false;
        }
        otpService.sendPasswordResetOtpToEmailAfterCommit(address, onDelivery);
        return true;
    }

    /**
     * Approved but switched off by an administrator. A registration still
     * pending approval is also inactive, but not deactivated — its reset flow
     * is unchanged (the approval replaces the password anyway).
     */
    private static boolean deactivated(User user) {
        return user.isApproved() && !user.isActive();
    }

    /**
     * Step 2 — verify OTP + set the new password.
     *
     * <p>Not {@code @Transactional}. The code check commits on its own, so that a
     * wrong guess stays counted; inside a transaction of ours that took a second
     * pooled connection while this request held its first, and the password hash
     * then ran with one still held. Now the refusals are decided in a read-only
     * transaction, the code is checked and the password hashed with nothing open,
     * and one short transaction makes the change after locking the account and
     * asking the same questions again.
     */
    public void resetPassword(String phoneNumber, String email, String otp,
                              String newPassword, String confirmPassword, AuditContext auditContext) {
        // Check the confirmation BEFORE consuming the OTP, so a typo in the
        // confirm field doesn't burn the code (the user just resubmits).
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            throw new AuthService.PasswordChangeException("Passwords do not match");
        }
        Identifier id = resolveIdentifier(phoneNumber, email);

        Optional<Long> accountId = TransactionPhases.inTransaction(readOnlyTx, () -> {
            Optional<User> target = id.email()
                    ? userRepository.findByEmail(id.value())
                    : userRepository.findByPhoneNumber(id.value());
            target.ifPresent(user -> refuseIfNeverReset(user, id));
            return target.map(User::getId);
        });

        if (!otpService.verifyPasswordResetOtp(id.value(), otp)) {
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }
        Long userId = accountId
                // The OTP only exists for a resolved user, so this is a defensive guard.
                .orElseThrow(() -> new AuthService.PasswordChangeException("Account not found"));
        String newHash = passwordEncoder.encode(newPassword);
        TransactionPhases.runInTransaction(writeTx, () -> setNewPassword(userId, id, newHash, auditContext));
    }

    /**
     * The accounts this flow never resets. Each gets the wrong-code answer, before
     * the code is even looked at, so its state is not revealed.
     */
    private void refuseIfNeverReset(User user, Identifier id) {
        // A deactivated account: no password set now can be waiting for a
        // reactivation. (No code can have been sent since the deactivation —
        // requestReset is a no-op for it — and the deactivation deleted any sent
        // before; this closes the race between the two.)
        if (deactivated(user)) {
            log.info("Password reset refused for a deactivated account userId={}", user.getId());
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }
        // A staff account never resets by phone. No reset code is ever sent to a
        // staff phone (requestReset above), but OTP rows carry no purpose, so a
        // code sent to the same number by another flow must not work here either.
        if (!id.email() && (roleGrantGuard.holdsStaffRole(user) || staffEligibility.isProfiled(user))) {
            log.info("Password reset BY PHONE refused for a staff account userId={}", user.getId());
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }
        // An INVITED staff account never resets, by ANY identifier. requestReset
        // sends it nothing, but OTP rows carry no purpose — /auth/otp/request to
        // the same address followed by this call would otherwise set a password on
        // an account whose mailbox nobody has proven.
        if (staffEligibility.isInvitePending(user)) {
            log.info("Password reset refused for an INVITED staff account userId={}", user.getId());
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }
        // A bank support-portal agent's account never resets (FC-85). requestReset
        // sends it nothing, and OTP rows carry no purpose, so a code from any other
        // flow must not set a password here either.
        if (supportPortalAgents.isAgent(user)) {
            log.warn("Password reset refused for a support-portal agent account userId={}", user.getId());
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }
    }

    /** The change itself: the account is locked first and every gate asked again on the locked row. */
    private void setNewPassword(Long userId, Identifier id, String newHash, AuditContext auditContext) {
        User user = userRepository.lockById(userId)
                .orElseThrow(() -> new AuthService.PasswordChangeException("Account not found"));
        refuseIfNeverReset(user, id);
        if (!id.value().equals(id.email() ? user.getEmail() : user.getPhoneNumber())) {
            // The address or number the code proved left this account meanwhile.
            log.warn("Password reset refused — the account no longer holds the {} userId={}",
                    id.email() ? "email" : "phone", user.getId());
            throw new AuthService.PasswordChangeException("Invalid or expired code");
        }

        user.setPassword(newHash);
        user.setMustChangePassword(false);
        // They proved ownership + set a new password — clear any lockout so they
        // can sign in immediately.
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        clearLoginLockouts(user.getId());
        userRepository.save(user);
        // Fleet-wide kill switch for any JWT the account may still hold: an
        // atomic bump, mirrored into the shared Redis after commit so downstream
        // services honour the reset immediately (A07 / CWE-613), not just
        // user-service's own JwtFilter.
        tokenVersionBumper.bump(user);

        // Kill every refresh-token family — a leaked/cached refresh must not
        // outlive a password reset.
        refreshTokenRepository.revokeAllForUser(user.getId(), Instant.now());
        // Nor may a remembered device: it would still skip the second factor.
        if (deviceTrustService != null) {
            deviceTrustService.clearTrustForUser(user.getId());
        }

        auditService.recordSuccess(
                // A09: distinct from AUTH_PASSWORD_CHANGED (authenticated self-service
                // change) so a spike in unauthenticated OTP resets is separable.
                AuditEventType.AUTH_PASSWORD_RESET,
                String.valueOf(user.getId()), AuditService.ACTOR_TYPE_USER,
                String.valueOf(user.getId()), AuditService.TARGET_TYPE_USER,
                null, auditContext);
        log.info("Password reset via OTP userId={} via={}", user.getId(), id.email() ? "email" : "phone");
        // Security alert (email + SMS): if it wasn't them, a leaked OTP just
        // changed their password and they must act.
        eventPublisher.publishEvent(new com.innbucks.userservice.event.AccountSecurityAlertEvent(
                user.getId(), user.getFirstName(), user.getEmail(), user.getPhoneNumber(),
                user.hasRole(User.Role.CUSTOMER),
                com.innbucks.userservice.event.AccountSecurityAlertEvent.Type.PASSWORD_RESET));
    }

    /** Pick the identifier to use: email if present, else phone. Neither → 400. */
    private Identifier resolveIdentifier(String phoneNumber, String email) {
        Optional<String> emailId = trimToOptional(email);
        if (emailId.isPresent()) {
            return new Identifier(emailId.get(), true);
        }
        return trimToOptional(phoneNumber)
                // Best-effort E.164 so the OTP key + user lookup match what
                // registration stored. Unparseable → passed through raw, which
                // simply won't resolve to a user — keeping the flow silent (no
                // account-enumeration leak) rather than throwing.
                .map(p -> new Identifier(
                        MsisdnValidator.normalizeToE164(p, deploymentCountry).orElse(p), false))
                .orElseThrow(() -> new AuthService.PasswordChangeException(
                        "Provide a phone number or email to reset your password"));
    }

    private static Optional<String> trimToOptional(String s) {
        return (s == null || s.isBlank()) ? Optional.empty() : Optional.of(s.trim());
    }

    /** The chosen reset identifier and whether it's an email (vs phone). */
    private record Identifier(String value, boolean email) {
    }
}
