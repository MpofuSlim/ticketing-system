package com.innbucks.userservice.service;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.util.MsisdnMasking;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.client.WhatsAppNotificationClient;
import com.innbucks.userservice.entity.CustomerProfile;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.entity.PendingRegistration;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.repository.PendingRegistrationRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.util.MsisdnCountryResolver;
import com.innbucks.userservice.util.MsisdnValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.function.Consumer;

@Service
@RequiredArgsConstructor
@Slf4j
public class OtpService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** How long an OTP works. Public: customer support tells the agent the same number the email states. */
    public static final Duration OTP_TTL = Duration.ofMinutes(5);
    static final Duration RETRY_WINDOW = Duration.ofMinutes(10);
    static final int RETRY_LIMIT = 3;
    static final Duration LOCKOUT_DURATION = Duration.ofMinutes(30);
    /** Wrong guesses that void a code; the repository's guards carry the same number. */
    static final int MAX_FAILED_VERIFICATIONS = Otp.MAX_FAILED_VERIFICATIONS;

    /** {@code otp.daily-send-limit}'s default: codes per key in a day (V61). */
    static final int DEFAULT_DAILY_SEND_LIMIT = 20;
    /** A day of the daily cap: the 24 hours from the first code counted in it. */
    static final Duration DAILY_WINDOW = Duration.ofHours(24);
    /** Code requests refused at the daily cap. Registered at zero. */
    public static final String DAILY_CAP_REFUSED_METRIC = "user.otp.daily_cap_refused";

    private final OtpRepository otpRepository;
    private final com.innbucks.userservice.security.OtpHasher otpHasher;
    private final OtpRetryAttemptRepository retryRepository;
    private final UserRepository userRepository;
    private final CustomerProfileRepository customerProfileRepository;
    private final PendingRegistrationRepository pendingRegistrationRepository;
    private final com.innbucks.userservice.integration.LoyaltyServiceClient loyaltyServiceClient;
    private final WhatsAppNotificationClient whatsAppNotificationClient;
    private final SmsNotificationClient smsNotificationClient;
    private final EmailNotificationClient emailNotificationClient;

    /** Deployment country (ISO-3166-1 alpha-2) — single SMS gateway per
     *  deployment, so a non-domestic MSISDN must skip SMS and go straight to
     *  WhatsApp. Defaults to ZW so plain-`new` unit tests get a sensible value;
     *  Spring's @Value overrides this from INNBUCKS_COUNTRY at runtime. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry = "ZW";

    /**
     * Codes per key in a day ({@link #DAILY_WINDOW}), beside the 10-minute
     * quota; 0 or less = no daily cap. The initializer is the plain-{@code new}
     * unit tests' value; Spring sets it from {@code otp.daily-send-limit}.
     */
    @Value("${otp.daily-send-limit:" + DEFAULT_DAILY_SEND_LIMIT + "}")
    private int dailySendLimit = DEFAULT_DAILY_SEND_LIMIT;

    /**
     * The phases of a send and of a verify each get a transaction of their own,
     * and the network call that follows (SMS, WhatsApp, email, the loyalty
     * webhook) runs after it has COMMITTED — see {@link TransactionPhases}. A
     * setter so the many plain-{@code new} unit tests keep their construction;
     * Spring always calls it, and with none set the phases run inline.
     */
    private TransactionTemplate tx;

    /**
     * Commits on its own whatever the caller's transaction does: the business
     * registration code is checked inside the registration's transaction, and a
     * wrong guess must stay counted when that registration then fails, or the
     * three-guess limit would never be reached.
     */
    private TransactionTemplate requiresNew;

    @Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.tx = new TransactionTemplate(transactionManager);
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The key's lock ({@link OtpKeyLock}), taken first by every phase that reads
     * or writes a key's code or quota row. A setter so the many plain-{@code new}
     * unit tests keep their construction: without it (only there) the lock is
     * skipped. Required, so a running service never skips it.
     */
    private OtpKeyLock keyLock;

    @Autowired
    void setKeyLock(OtpKeyLock keyLock) {
        this.keyLock = keyLock;
    }

    /**
     * The cell-wide hourly ceiling on codes to a phone ({@link OtpCellCeiling}).
     * Optional so the plain-{@code new} unit tests keep their construction;
     * always present in a running service.
     */
    private OtpCellCeiling cellCeiling;

    @Autowired(required = false)
    void setCellCeiling(OtpCellCeiling cellCeiling) {
        this.cellCeiling = cellCeiling;
    }

    /** Null without a registry (plain unit tests): the refusal still happens, nothing is counted. */
    private Counter dailyCapRefused;

    /** Registers {@link #DAILY_CAP_REFUSED_METRIC} at zero, so its first increase is visible to an alert. */
    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        this.dailyCapRefused = registry == null ? null : Counter.builder(DAILY_CAP_REFUSED_METRIC)
                .description("Code requests refused because the key already had otp.daily-send-limit codes "
                        + "in its current 24 hours")
                .register(registry);
        if (registry != null) {
            this.backgroundSent = Counter.builder(BACKGROUND_DELIVERY_METRIC).tag("outcome", "sent")
                    .description("Codes delivered off the request thread (forgot-password, business registration)")
                    .register(registry);
            this.backgroundFailed = Counter.builder(BACKGROUND_DELIVERY_METRIC).tag("outcome", "failed")
                    .description("Codes whose background delivery failed and were withdrawn")
                    .register(registry);
        }
    }

    /**
     * Send an OTP with rate-limit enforcement. Used by the public /auth/otp/request endpoint
     * and by the initial tier-1 registration flow.
     *
     * <p>Deliberately NOT {@code @Transactional}: the quota count and the new
     * code are committed first, the message is sent with no transaction (and so
     * no row lock on {@code otps} / {@code otp_retry_attempts}) held, and a
     * failed delivery puts both back ({@link #issueAndDeliver}).
     */
    public void sendOtp(String phoneNumber) {
        // Key the OTP + retry rows by the canonical E.164 form so verifyOtp
        // (and the registration/materialisation that follows) resolve the same
        // row no matter how the caller spelled the number.
        String phone = normalize(phoneNumber);
        issueAndDeliver(phone, code -> dispatch(phone, code));
    }

    /**
     * Verify and consume the OTP. Returns true on success.
     * On a correct OTP: the row is deleted atomically, the 10-minute request count
     * starts again (the day's count stays), and — if the phone belongs to a
     * customer — phoneVerified is flipped to true.
     * On an incorrect OTP: increments failedAttempts and deletes the OTP once that reaches MAX_FAILED_VERIFICATIONS.
     *
     * <p>The consume and the local-account work commit in one transaction; loyalty
     * is told AFTER it has committed, still before this returns (the app's next
     * call is loyalty). So the loyalty round trip never holds the OTP and account
     * rows locked, and a verification that failed to commit promotes nobody.
     */
    public boolean verifyOtp(String phoneNumber, String code) {
        String phone = normalize(phoneNumber);
        boolean verified = Boolean.TRUE.equals(TransactionPhases.inTransaction(tx, () -> {
            if (!consumeOtp(phone, code)) return false;
            materializeOrRefreshLocalAccount(phone);
            return true;
        }));
        if (verified) {
            finalizeVerification(phone);
            log.info("OTP verified phone={}", MsisdnMasking.mask(phone));
            return true;
        }
        log.warn("OTP verification failed phone={}", MsisdnMasking.mask(phone));
        return false;
    }

    /**
     * The canonical E.164 spelling this service keys OTPs by.
     *
     * <p>Exposed so a caller minting a token off the back of a verification
     * scopes it to the SAME string the code was verified against. A client may
     * send {@code 0771234567} and get a token for {@code +263771234567}; the
     * two must not diverge, or the token would name a number the OTP never
     * proved.
     */
    public String canonicalPhone(String phoneNumber) {
        return normalize(phoneNumber);
    }

    /**
     * The code that proves a phone before a business is added to the InnBucks
     * app account on it ({@code BusinessRegistrationService}). Kept under its
     * own key, never the phone itself, so a code sent for anything else (the
     * customer OTP, a password reset) can never add a business, and this code can
     * never sign anyone in. Its retry quota is its own too.
     */
    static final String BUSINESS_REGISTRATION_KEY_PREFIX = "business-registration:";

    static final String BUSINESS_REGISTRATION_MESSAGE = "Your InnBucks code to add a business to your account is %s. "
            + "It expires in " + OTP_TTL.toMinutes() + " minutes. Do not share this code with anyone.";

    /**
     * Issues the business-registration code for {@code canonicalPhone} (E.164)
     * and hands the SMS to the notification executor
     * ({@link #issueAndDeliverInBackground}): the caller's answer never waits for,
     * or depends on, the delivery. Same quota and ceiling as {@link #sendOtp}.
     */
    public void sendBusinessRegistrationCode(String canonicalPhone) {
        issueAndDeliverInBackground(BUSINESS_REGISTRATION_KEY_PREFIX + canonicalPhone,
                code -> dispatchMessage(canonicalPhone, String.format(BUSINESS_REGISTRATION_MESSAGE, code)), true);
    }

    /**
     * Counts a business-registration code request against the number's quota
     * WITHOUT issuing or sending a code: the number cannot take a business (no
     * account, another kind of account, a staff contact phone, a registration
     * already waiting). Refused exactly as {@link #sendBusinessRegistrationCode}
     * would be (the number's quota, its day, the cell ceiling), so the two
     * cannot be told apart by any answer ({@link #countWithoutSending}).
     */
    public void countBusinessRegistrationRequest(String canonicalPhone) {
        countWithoutSending(BUSINESS_REGISTRATION_KEY_PREFIX + canonicalPhone, true);
    }

    /**
     * Uses up the business-registration code for {@code canonicalPhone}. Commits
     * on its own (see {@link #requiresNew}), so a wrong guess counts toward the
     * three that void the code even though the caller then refuses the request.
     */
    public boolean verifyBusinessRegistrationCode(String canonicalPhone, String code) {
        if (code == null || code.isBlank()) return false;
        String key = BUSINESS_REGISTRATION_KEY_PREFIX + canonicalPhone;
        boolean ok = Boolean.TRUE.equals(TransactionPhases.inTransaction(requiresNew, () -> consumeOtp(key, code)));
        log.info("Business registration code verify phone={} ok={}", MsisdnMasking.mask(canonicalPhone), ok);
        return ok;
    }

    /**
     * The code that proves the invite's phone before a sales agent's Foundry
     * sign-in is bound to the InnBucks account on it
     * ({@code SalesAgentInviteService}, V56). Its own key, never the phone, for
     * the business-registration reason: a customer OTP or a reset code can never
     * accept an invite, and this code can never sign anyone in or add a business.
     */
    static final String SALES_AGENT_INVITE_KEY_PREFIX = "sales-agent-invite:";

    static final String SALES_AGENT_INVITE_MESSAGE = "Your InnBucks code to set up your Foundry portal sign-in is %s. "
            + "It expires in " + OTP_TTL.toMinutes() + " minutes. Do not share this code with anyone.";

    /** Sends the sales-agent invite code to {@code canonicalPhone} (E.164). Same quota and delivery as {@link #sendOtp}. */
    public void sendSalesAgentInviteCode(String canonicalPhone) {
        issueAndDeliver(SALES_AGENT_INVITE_KEY_PREFIX + canonicalPhone,
                code -> dispatchMessage(canonicalPhone, String.format(SALES_AGENT_INVITE_MESSAGE, code)));
    }

    /**
     * Uses up the sales-agent invite code for {@code canonicalPhone}. Commits on
     * its own (see {@link #requiresNew}), so a wrong guess counts toward the three
     * that void the code even though the caller then refuses the accept.
     */
    public boolean verifySalesAgentInviteCode(String canonicalPhone, String code) {
        if (code == null || code.isBlank()) return false;
        String key = SALES_AGENT_INVITE_KEY_PREFIX + canonicalPhone;
        boolean ok = Boolean.TRUE.equals(TransactionPhases.inTransaction(requiresNew, () -> consumeOtp(key, code)));
        log.info("Sales-agent invite code verify phone={} ok={}", MsisdnMasking.mask(canonicalPhone), ok);
        return ok;
    }

    /**
     * The code a gate scanner signs in to the Organizer app with
     * ({@code GateSignInService}). Its own key, never the phone, for the
     * business-registration reason: a customer OTP or a reset code can never
     * open a gate session, and this code can never do anything else. Its retry
     * quota is its own too, and is spent by every request for the number,
     * whether or not a code is sent ({@link #countGateSignInRequest}), so a
     * refusal on the quota says nothing about who is on a team.
     */
    static final String GATE_SIGN_IN_KEY_PREFIX = "gate-sign-in:";

    static final String GATE_SIGN_IN_MESSAGE = "Your InnBucks gate sign-in code is %s. "
            + "It expires in " + OTP_TTL.toMinutes() + " minutes. Do not share this code with anyone.";

    /** Sends the gate sign-in code to {@code canonicalPhone} (E.164). Same quota and delivery as {@link #sendOtp}. */
    public void sendGateSignInCode(String canonicalPhone) {
        issueAndDeliver(GATE_SIGN_IN_KEY_PREFIX + canonicalPhone,
                code -> dispatchMessage(canonicalPhone, String.format(GATE_SIGN_IN_MESSAGE, code)));
    }

    /**
     * Counts a gate sign-in code request against the number's quota WITHOUT
     * issuing or sending a code: the number is on no team. Throws
     * {@link OtpRateLimitException} exactly as a real send would, so the two
     * answers cannot be told apart by the quota.
     */
    public void countGateSignInRequest(String canonicalPhone) {
        countWithoutSending(GATE_SIGN_IN_KEY_PREFIX + canonicalPhone, true);
    }

    /**
     * Uses up the gate sign-in code for {@code canonicalPhone}. Commits on its
     * own (see {@link #requiresNew}), so a wrong guess counts toward the three
     * that void the code whatever the caller does next.
     */
    public boolean verifyGateSignInCode(String canonicalPhone, String code) {
        if (code == null || code.isBlank()) return false;
        String key = GATE_SIGN_IN_KEY_PREFIX + canonicalPhone;
        boolean ok = Boolean.TRUE.equals(TransactionPhases.inTransaction(requiresNew, () -> consumeOtp(key, code)));
        log.info("Gate sign-in code verify phone={} ok={}", MsisdnMasking.mask(canonicalPhone), ok);
        return ok;
    }

    /**
     * Send a password-reset OTP to a PHONE (SMS, WhatsApp fallback). The OTP is
     * keyed by the phone. The existing-user gate lives in PasswordResetService
     * (which resolves the user first), so this just mints + dispatches. Same
     * rate-limit + single-active-OTP semantics as {@link #sendOtp}.
     */
    public void sendPasswordResetOtpToPhone(String phoneNumber) {
        issueAndDeliverInBackground(phoneNumber, code -> dispatchResetCode(phoneNumber, code), true);
    }

    /**
     * Send a password-reset OTP to an EMAIL. The OTP is keyed by the email
     * address (so the verify step uses the same identifier). Used when the user
     * starts the reset with their email rather than their phone — system users
     * are email-first and may have no phone. Plain-text email via the InnBucks
     * notification API.
     */
    public void sendPasswordResetOtpToEmail(String email) {
        issueAndDeliverInBackground(email, code -> sendResetEmail(email, code), false);
    }

    /**
     * Counts a forgot-password request against the identifier's quota WITHOUT
     * issuing or sending a code: no account can be reset by it (unknown,
     * deactivated, an INVITED staff account, a support-portal agent, a staff
     * account asked for by phone). Refused exactly as a real reset send would
     * be, its quota and day, and for a phone the cell ceiling, so the 429
     * says nothing about the identifier (2026-12-17, bot-abuse batch 5).
     *
     * @param identifier the reset key exactly as a real send would use it (the
     *                   trimmed email, or the phone as normalised)
     * @param toPhone    whether a real send would have gone to a phone
     */
    public void countPasswordResetRequest(String identifier, boolean toPhone) {
        countWithoutSending(identifier, toPhone);
    }

    // The password reset here is the Foundry portal's, so the message names Foundry, not InnBucks.
    static final String RESET_EMAIL_SUBJECT_PREFIX = "Your Foundry password reset code is ";

    /**
     * The code is in the subject and in a box of its own, as well as in the text:
     * that is what lets Gmail and other clients offer to copy it. The subject adds
     * no exposure: the first line of the body, which every inbox previews, already
     * carries the code. Subjects are never logged.
     */
    static String resetEmailSubject(String code) {
        return RESET_EMAIL_SUBJECT_PREFIX + code;
    }

    private void sendResetEmail(String email, String code) {
        emailNotificationClient.sendEmail(email, resetEmailSubject(code),
                "Your Foundry password reset code is " + code + ". It expires in " + OTP_TTL.toMinutes()
                        + " minutes. If you didn't request this, you can ignore this message.",
                "PWDRESET-OTP-" + System.currentTimeMillis(), null,
                new com.innbucks.common.email.BrandedEmailRenderer.OneTimeCode(code));
    }

    /**
     * Where {@link #sendPasswordResetOtpToEmailAfterCommit} sends from. Setter
     * injection keeps the plain-{@code new} unit tests' construction unchanged;
     * absent there, the send runs inline in the after-commit callback. A setter,
     * not a qualified field: Lombok's {@code @RequiredArgsConstructor} does not
     * copy {@code @Qualifier} from fields, so the qualifier sits on the
     * parameter, where Spring reads it whoever builds the constructor.
     */
    private java.util.concurrent.Executor notificationExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotificationExecutor(
            @org.springframework.beans.factory.annotation.Qualifier("notificationExecutor")
            java.util.concurrent.Executor notificationExecutor) {
        this.notificationExecutor = notificationExecutor;
    }

    /**
     * Customer support's password reset: the code is issued in the CALLER's
     * transaction (quota counted, OTP row written) and emailed only once that
     * transaction COMMITS, on the notification executor. The support action locks
     * the account row and seals the action on the audit chain in that transaction,
     * so sending inside it would hold the row lock across the email gateway, and
     * would send a code for an action whose seal then failed and rolled back.
     * The code never leaves this class; {@code onDelivery} hears only whether the
     * send succeeded, and never throws into it.
     *
     * <p>It does NOT touch the address's own retry quota ({@code otp_retry_attempts}):
     * support keeps its own per-account quota ({@code support.reset-codes}, checked
     * by the caller). Counting support sends there let four of them lock the
     * customer out of their own forgot-password for half an hour, and let a
     * customer's own attempts refuse support's.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void sendPasswordResetOtpToEmailAfterCommit(String email, java.util.function.Consumer<Boolean> onDelivery) {
        // The key's lock, like every other writer of a code: a customer's verify
        // of the code this replaces, or their own send, queues behind it.
        // Held until the CALLER's transaction ends; the email leaves after that.
        lockKey(email);
        Instant now = Instant.now();
        String code = generateCode();
        replaceOtp(email, now, otpHasher.hash(code));
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        Runnable send = () -> {
                            boolean delivered;
                            try {
                                sendResetEmail(email, code);
                                delivered = true;
                            } catch (RuntimeException e) {
                                // Never the address or the code.
                                log.warn("Password-reset email (support) failed after commit: {}",
                                        e.getClass().getSimpleName());
                                delivered = false;
                            }
                            report(onDelivery, delivered);
                        };
                        java.util.concurrent.Executor executor = notificationExecutor;
                        if (executor == null) {
                            send.run();
                            return;
                        }
                        try {
                            executor.execute(send);
                        } catch (java.util.concurrent.RejectedExecutionException e) {
                            log.warn("Password-reset email (support) not queued: the notification executor refused it");
                            report(onDelivery, false);
                        }
                    }
                });
    }

    private static void report(java.util.function.Consumer<Boolean> onDelivery, boolean delivered) {
        if (onDelivery == null) return;
        try {
            onDelivery.accept(delivered);
        } catch (RuntimeException ignored) {
            // a meter must never matter
        }
    }

    /**
     * Verify + consume a password-reset OTP. Same consume / failed-attempt
     * semantics as {@link #verifyOtp} but WITHOUT {@link #finalizeVerification}
     * — a forgot-password caller is an existing user proving phone ownership,
     * not a customer registration to materialise (or a phoneVerified flip).
     *
     * <p><b>Commits on its own</b> (FC-88), like the business-registration and
     * gate codes. {@code PasswordResetService.resetPassword} calls this inside
     * its own transaction and throws on a wrong code, which rolled the
     * failed-attempt count (and the third-miss delete) back with it: a reset
     * code could be guessed for its whole life, limited only by the gateway's
     * per-address rate. A wrong guess now stays counted whatever the caller
     * does next. A right one is consumed for good too, so a reset that then
     * fails needs a new code — the safe side.
     */
    public boolean verifyPasswordResetOtp(String phoneNumber, String code) {
        if (code == null || code.isBlank()) return false;
        boolean ok = Boolean.TRUE.equals(TransactionPhases.inTransaction(requiresNew,
                () -> consumeOtp(phoneNumber, code)));
        log.info("Password-reset OTP verify phone={} ok={}", MsisdnMasking.mask(phoneNumber), ok);
        return ok;
    }

    /**
     * Consume the code; on a wrong one, count the miss (the code dies at the
     * {@link #MAX_FAILED_VERIFICATIONS}th). Returns true iff the code matched a
     * live code that was not spent. Shared by every verify, and the FIRST thing
     * each verify's transaction does.
     *
     * <p>Every step is ONE statement, never a read, an increment in Java and a
     * save (2026-12-16): concurrent wrong guesses each read the same count, so a
     * burst got far more than three tries, and a right guess racing the third
     * wrong one could still pass. Now a miss is counted by a guarded
     * {@code UPDATE} (Postgres queues concurrent ones on the row lock, each sees
     * the last one's count, and the count stops at the limit), the transaction
     * that counts the last one deletes the row, and the consume itself refuses a
     * spent row: once the third miss is counted, no code passes.
     *
     * <p><b>The key's lock comes first</b>, before the code is read: the guarded
     * statements alone still let every guess whose {@code consume} ran before the
     * third miss was counted be tried against the code, so a burst of twenty got
     * twenty tries. Under the lock the guesses queue, each sees the misses
     * committed before it, and a code is tried at most three times. The lock is
     * the sends' too, so a send can no longer replace a code under a verify of it.
     */
    private boolean consumeOtp(String key, String code) {
        lockKey(key);
        Instant now = Instant.now();
        // A02: rows store the HMAC of the code — hash the submitted code so the
        // consume query matches HMAC-to-HMAC (deterministic keyed digest).
        int consumed = otpRepository.consume(key, otpHasher.hash(code), now);
        if (consumed > 0) {
            // The 10-minute count and any lockout start again, as deleting the row
            // did; the day's count stays. Deleting it let anyone who can read
            // their own codes reset the daily cap with every right one.
            retryRepository.restartShortWindow(key, now.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
            return true;
        }
        // Not counted (0): no live code, or it is already spent.
        if (otpRepository.countWrongGuess(key, now) > 0 && otpRepository.deleteSpent(key) > 0) {
            log.warn("OTP invalidated after {} failed attempts phone={}",
                    MAX_FAILED_VERIFICATIONS, MsisdnMasking.mask(key));
        }
        return false;
    }

    /**
     * Deletes expired codes and pending registrations. Takes no key lock
     * ({@link OtpKeyLock}): an expired code is one no verify can match and no
     * miss can count, and a send replaces a key's code with a bulk delete that
     * simply finds nothing if this got there first. Idle quota rows are
     * {@link OtpRetryAttemptPurgeJob}'s.
     */
    @Scheduled(fixedDelayString = "PT5M")
    @Transactional
    public void purgeExpired() {
        Instant now = Instant.now();
        int otpsRemoved = otpRepository.deleteExpired(now);
        int pendingRemoved = pendingRegistrationRepository.deleteExpired(now);
        if (otpsRemoved > 0 || pendingRemoved > 0) {
            log.info("Purged expired entries otps={} pendingRegistrations={}", otpsRemoved, pendingRemoved);
        }
    }

    /**
     * Takes the key's lock ({@link OtpKeyLock}) for the rest of the current
     * transaction. Every phase that reads or writes a key's code or quota row
     * takes it first: the send, the gate count, the revert of a failed send,
     * every verify, and the support reset's code. Never held across a send: the
     * phases that take it commit before the message leaves.
     *
     * <p>Skipped only without an {@link OtpKeyLock}, i.e. in a plain-{@code new}
     * unit test. The lock itself refuses to run outside a transaction.
     */
    private void lockKey(String key) {
        if (keyLock != null) keyLock.lock(key);
    }

    /** Every quota refusal reads the same, only the wait differs. */
    private static String tooManyRequests(long minutes) {
        return "Too many OTP requests. Try again in " + minutes + " minute(s).";
    }

    /**
     * What one request against a key's quota decided: counted ({@code row} is
     * the row as now written), or refused ({@code refusal} is the answer).
     * A refusal is RETURNED, never thrown inside the phase: the phase must
     * commit what the refusal wrote (the 30-minute lockout) before the caller
     * throws it ({@link #throwIfRefused}). Thrown inside, it rolled the lockout
     * back, so the next request met an ordinary 10-minute window.
     */
    private record QuotaCheck(OtpRetryAttempt row, String refusal) {
        static QuotaCheck counted(OtpRetryAttempt row) {
            return new QuotaCheck(row, null);
        }

        static QuotaCheck refused(String message) {
            return new QuotaCheck(null, message);
        }
    }

    /** Throws the quota's refusal, if there is one. Call only once the phase that decided it has committed. */
    private static void throwIfRefused(String refusal) {
        if (refusal != null) throw new OtpRateLimitException(refusal);
    }

    /**
     * Counts one request against the key's quota, or refuses it; either way
     * returns what it decided (see {@link QuotaCheck}). Call under
     * {@link #lockKey}, in the phase whose commit stores what this wrote.
     */
    private QuotaCheck enforceRetryQuota(String phoneNumber, Instant now) {
        OtpRetryAttempt attempt = retryRepository.findByPhoneNumber(phoneNumber)
                .orElseGet(() -> OtpRetryAttempt.builder()
                        .phoneNumber(phoneNumber)
                        .attemptCount(0)
                        .windowStartsAt(now)
                        .build());

        // The daily cap (V61) first: when it refuses, its wait (until the day
        // ends) is the true one, however long the 10-minute lockout has left.
        boolean newDay = attempt.getDailyWindowStartsAt() == null
                || !now.isBefore(attempt.getDailyWindowStartsAt().plus(DAILY_WINDOW));
        int sentToday = newDay ? 0 : attempt.getDailySendCount();
        if (dailySendLimit > 0 && sentToday >= dailySendLimit) {
            Instant dayEnds = attempt.getDailyWindowStartsAt().plus(DAILY_WINDOW);
            if (dailyCapRefused != null) dailyCapRefused.increment();
            log.info("OTP daily cap reached phone={} limit={}", MsisdnMasking.mask(phoneNumber), dailySendLimit);
            return QuotaCheck.refused(tooManyRequests(Math.max(1, Duration.between(now, dayEnds).toMinutes())));
        }

        if (attempt.getLockedUntil() != null && attempt.getLockedUntil().isAfter(now)) {
            long minutesLeft = Math.max(1, Duration.between(now, attempt.getLockedUntil()).toMinutes());
            return QuotaCheck.refused(tooManyRequests(minutesLeft));
        }

        // Window has rolled over — start fresh.
        if (attempt.getWindowStartsAt().plus(RETRY_WINDOW).isBefore(now)) {
            attempt.setAttemptCount(0);
            attempt.setWindowStartsAt(now);
            attempt.setLockedUntil(null);
        }

        attempt.setAttemptCount(attempt.getAttemptCount() + 1);
        if (attempt.getAttemptCount() > RETRY_LIMIT) {
            // The lockout: stored by the phase's commit, then refused. It is not
            // a code sent, so the day's count does not move.
            attempt.setLockedUntil(now.plus(LOCKOUT_DURATION));
            retryRepository.save(attempt);
            return QuotaCheck.refused(tooManyRequests(LOCKOUT_DURATION.toMinutes()));
        }
        // Counted: one more code today, and the first starts the day.
        if (newDay) {
            attempt.setDailyWindowStartsAt(now);
        }
        attempt.setDailySendCount(sentToday + 1);
        retryRepository.save(attempt);
        return QuotaCheck.counted(attempt);
    }

    private void replaceOtp(String phoneNumber, Instant now, String codeHash) {
        otpRepository.deleteByPhoneNumber(phoneNumber);
        otpRepository.flush();
        Otp otp = Otp.builder()
                .phoneNumber(phoneNumber)
                // A02: never persist the raw code — store its keyed HMAC.
                .code(codeHash)
                .expiresAt(now.plus(OTP_TTL))
                .createdAt(now)
                .failedAttempts(0)
                .build();
        otpRepository.save(otp);
    }

    // ---- issue, deliver, and put back on a failed delivery ------------------------

    /** One field set of an {@link Otp} row, kept so a failed send can put it back. */
    private record OtpSnapshot(String codeHash, Instant expiresAt, int failedAttempts, Instant createdAt) {
        static OtpSnapshot of(Otp otp) {
            return new OtpSnapshot(otp.getCode(), otp.getExpiresAt(), otp.getFailedAttempts(), otp.getCreatedAt());
        }

        Otp restore(String key) {
            return Otp.builder().phoneNumber(key).code(codeHash).expiresAt(expiresAt)
                    .failedAttempts(failedAttempts).createdAt(createdAt).build();
        }
    }

    /** The counter fields of an {@link OtpRetryAttempt} row: the 10-minute quota's and the day's (V61). */
    private record RetrySnapshot(int attemptCount, Instant windowStartsAt, Instant lockedUntil,
                                 int dailySendCount, Instant dailyWindowStartsAt) {
        static RetrySnapshot of(OtpRetryAttempt attempt) {
            return new RetrySnapshot(attempt.getAttemptCount(), attempt.getWindowStartsAt(), attempt.getLockedUntil(),
                    attempt.getDailySendCount(), attempt.getDailyWindowStartsAt());
        }

        boolean matches(OtpRetryAttempt attempt) {
            return attempt.getAttemptCount() == attemptCount
                    && java.util.Objects.equals(attempt.getWindowStartsAt(), windowStartsAt)
                    && java.util.Objects.equals(attempt.getLockedUntil(), lockedUntil)
                    && attempt.getDailySendCount() == dailySendCount
                    && java.util.Objects.equals(attempt.getDailyWindowStartsAt(), dailyWindowStartsAt);
        }

        void applyTo(OtpRetryAttempt attempt) {
            attempt.setAttemptCount(attemptCount);
            attempt.setWindowStartsAt(windowStartsAt);
            attempt.setLockedUntil(lockedUntil);
            attempt.setDailySendCount(dailySendCount);
            attempt.setDailyWindowStartsAt(dailyWindowStartsAt);
        }
    }

    /**
     * What one send changed: the code it issued (raw, for the message only — it
     * never leaves this class otherwise), the state it replaced, and the counter
     * it wrote. {@code previousOtp} / {@code previousRetry} null = there was no
     * row before.
     */
    private record Issued(String key, String code, String codeHash, OtpSnapshot previousOtp,
                          RetrySnapshot previousRetry, RetrySnapshot writtenRetry) {
        /** Never the key or the code, whoever prints this. */
        @Override
        public String toString() {
            return "Issued[previousOtp=" + (previousOtp != null) + ", previousRetry=" + (previousRetry != null) + "]";
        }
    }

    /**
     * Commit the quota count and the new code, THEN deliver with no transaction
     * open, and on a failed delivery put the previous state back and rethrow.
     *
     * <p>This used to be one {@code @Transactional} method, whose rollback on a
     * failed send gave the customer a clean retry — but it held the
     * {@code otps} and {@code otp_retry_attempts} rows locked (and a pooled
     * connection) for the whole SMS attempt and its WhatsApp fallback, which can
     * run past a minute, on a public endpoint. The compensation below gives the
     * same outcome without the lock: the previous code works again, its failed
     * attempts are what they were, and the counter is back where it was. Any
     * RuntimeException out of the send compensates, not just
     * {@link NotificationDeliveryException}, because any of them used to roll
     * back.
     */
    private void issueAndDeliver(String key, Consumer<String> deliver) {
        issueAndDeliver(key, deliver, true);
    }

    /**
     * @param toPhone whether this code goes to a phone, and so counts against
     *                the cell-wide ceiling ({@link OtpCellCeiling}); an email
     *                reset does not.
     */
    private void issueAndDeliver(String key, Consumer<String> deliver, boolean toPhone) {
        Issued issued = issueCountedAndClaimed(key, toPhone);
        try {
            deliver.accept(issued.code());
        } catch (RuntimeException deliveryFailure) {
            try {
                TransactionPhases.runInTransaction(tx, () -> revert(issued));
            } catch (RuntimeException revertFailure) {
                // Never the key (a phone or an address) or the code.
                log.error("OTP delivery failed and the issued code could not be withdrawn: {}",
                        revertFailure.getClass().getSimpleName());
                deliveryFailure.addSuppressed(revertFailure);
            }
            throw deliveryFailure;
        }
    }

    /**
     * Phase 1 and the cell ceiling, shared by every send: count the request and
     * issue the code (committed), throw the quota's refusal once committed, then
     * claim the code's place under the cell-wide ceiling. Refused there: put the
     * number's code and count back, exactly as a failed delivery does, so the
     * refusal costs the number nothing.
     */
    private Issued issueCountedAndClaimed(String key, boolean toPhone) {
        IssueOutcome outcome = TransactionPhases.inTransaction(tx, () -> issue(key, true));
        // After the commit, so a refusal that started the 30-minute lockout leaves it stored.
        throwIfRefused(outcome.refusal());
        Issued issued = outcome.issued();
        // The cell-wide ceiling, asked only for a code the number's own quota
        // has counted: a number hammered past its quota never uses the cell's
        // hour up.
        if (toPhone && cellCeiling != null) {
            OtpCellCeiling.Decision ceiling = cellCeiling.claim(Instant.now());
            if (ceiling.refused()) {
                TransactionPhases.runInTransaction(tx, () -> revert(issued));
                throw new OtpRateLimitException(tooManyRequests(ceiling.waitMinutes()));
            }
        }
        return issued;
    }

    /** Background deliveries, by outcome. Registered at zero; null in plain unit tests. */
    public static final String BACKGROUND_DELIVERY_METRIC = "user.otp.background_delivery";
    private Counter backgroundSent;
    private Counter backgroundFailed;

    /**
     * Like {@link #issueAndDeliver}, but the message leaves on the
     * notification executor and the caller returns as soon as the code is
     * issued (2026-12-17, bot-abuse batch 5). For the endpoints that answer the
     * same way whether or not a code is sent (forgot-password, the business
     * registration code): a send on the request thread made a request that
     * sent a code take as long as the SMS or email gateway, and a failed
     * delivery answer 502, so both the time and the status said whether the
     * identifier had an account. Everything that decides the answer stays on
     * the request thread: the quota, its day and the cell ceiling, refused with
     * the same 429 {@link #countWithoutSending} gives.
     *
     * <p>A failed delivery is logged and counted
     * ({@value #BACKGROUND_DELIVERY_METRIC}{@code {outcome=failed}}) and put back
     * exactly as {@link #issueAndDeliver} puts it back, so the next request is
     * not charged for it; the caller was already told "if it exists, a code was
     * sent". The executor runs a task on the caller's thread when its queue is
     * full (CallerRunsPolicy): the answer is then the same, only slower.
     */
    private void issueAndDeliverInBackground(String key, Consumer<String> deliver, boolean toPhone) {
        Issued issued = issueCountedAndClaimed(key, toPhone);
        Runnable send = () -> deliverOrPutBack(issued, deliver);
        java.util.concurrent.Executor executor = notificationExecutor;
        if (executor == null) {
            send.run();
            return;
        }
        try {
            executor.execute(send);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.warn("OTP delivery not queued: the notification executor refused it");
            putBack(issued);
            countBackground(false);
        }
    }

    /** The background send: never throws (nobody is waiting for it). */
    private void deliverOrPutBack(Issued issued, Consumer<String> deliver) {
        try {
            deliver.accept(issued.code());
            countBackground(true);
        } catch (RuntimeException deliveryFailure) {
            // Never the key (a phone or an address) or the code.
            log.warn("OTP delivery failed in the background, the code is withdrawn: {}",
                    deliveryFailure.getClass().getSimpleName());
            putBack(issued);
            countBackground(false);
        }
    }

    private void putBack(Issued issued) {
        try {
            TransactionPhases.runInTransaction(tx, () -> revert(issued));
        } catch (RuntimeException revertFailure) {
            log.error("OTP delivery failed and the issued code could not be withdrawn: {}",
                    revertFailure.getClass().getSimpleName());
        }
    }

    private void countBackground(boolean sent) {
        Counter c = sent ? backgroundSent : backgroundFailed;
        if (c != null) c.increment();
    }

    /**
     * Counts one request against {@code key}'s quota as a real send would, and
     * issues and sends nothing (2026-12-17, bot-abuse batch 5; the gate count
     * before it). Every refusal a real send can meet is met here alike: the
     * quota's lockout and day (one phase, the same rules, committed before it is
     * thrown), and for a phone the cell-wide ceiling, read without claiming
     * ({@link OtpCellCeiling#peek}, nothing is sent). A ceiling refusal puts the
     * count back, as a real send's claim refusal does. So no answer, status,
     * message or wait tells a counted request from a sent one.
     */
    private void countWithoutSending(String key, boolean toPhone) {
        IssueOutcome outcome = TransactionPhases.inTransaction(tx, () -> issue(key, false));
        // After the commit, so a refusal that started the 30-minute lockout leaves it stored.
        throwIfRefused(outcome.refusal());
        if (toPhone && cellCeiling != null) {
            OtpCellCeiling.Decision ceiling = cellCeiling.peek(Instant.now());
            if (ceiling.refused()) {
                Issued counted = outcome.issued();
                TransactionPhases.runInTransaction(tx, () -> revert(counted));
                throw new OtpRateLimitException(tooManyRequests(ceiling.waitMinutes()));
            }
        }
    }

    /** Phase 1's answer: the code issued, or the quota's refusal, thrown only once the phase has committed. */
    private record IssueOutcome(Issued issued, String refusal) {
    }

    /**
     * Phase 1, in its own transaction: count the request and replace the code,
     * under the key's lock. A refusal issues nothing and is returned, so the
     * phase commits what it wrote (see {@link QuotaCheck}).
     */
    private IssueOutcome issue(String key, boolean withCode) {
        // First: the counter is read below, and must be the one the previous
        // holder of the lock committed.
        lockKey(key);
        // Microseconds: what Postgres stores. The revert recognises "the counter
        // this send wrote" by comparing values, and a nanosecond Instant would
        // never equal the one read back.
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        // Snapshot BEFORE the quota check mutates the (same, managed) retry row.
        RetrySnapshot previousRetry = retryRepository.findByPhoneNumber(key).map(RetrySnapshot::of).orElse(null);
        OtpSnapshot previousOtp = withCode
                ? otpRepository.findByPhoneNumber(key).map(OtpSnapshot::of).orElse(null) : null;
        QuotaCheck check = enforceRetryQuota(key, now);
        if (check.refusal() != null) return new IssueOutcome(null, check.refusal());
        if (!withCode) {
            // Counted only: the key's code (if any) is not touched.
            return new IssueOutcome(new Issued(key, null, null, null, previousRetry, RetrySnapshot.of(check.row())),
                    null);
        }
        String code = generateCode();
        String codeHash = otpHasher.hash(code);
        replaceOtp(key, now, codeHash);
        return new IssueOutcome(
                new Issued(key, code, codeHash, previousOtp, previousRetry, RetrySnapshot.of(check.row())), null);
    }

    /**
     * The compensation, in its own transaction, under the key's lock. Each
     * half only undoes what THIS send wrote: if a newer request replaced the
     * code, or moved the counter, since — or the code was already used — that
     * newer state stands. The day's count is put back with the rest, so a code
     * that never left costs none of the day's allowance.
     */
    private void revert(Issued issued) {
        String key = issued.key();
        lockKey(key);
        otpRepository.findByPhoneNumber(key)
                // A count-only request issued no code: there is none of its own to take back.
                .filter(current -> issued.codeHash() != null && issued.codeHash().equals(current.getCode()))
                .ifPresent(ours -> {
                    otpRepository.delete(ours);
                    otpRepository.flush();
                    if (issued.previousOtp() != null) {
                        otpRepository.save(issued.previousOtp().restore(key));
                    }
                });
        retryRepository.findByPhoneNumber(key)
                .filter(issued.writtenRetry()::matches)
                .ifPresent(attempt -> {
                    if (issued.previousRetry() == null) {
                        retryRepository.delete(attempt);
                    } else {
                        issued.previousRetry().applyTo(attempt);
                        retryRepository.save(attempt);
                    }
                });
    }

    private static String generateCode() {
        // Cryptographically-strong 6-digit code, zero-padded (000000–999999).
        return String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
    }

    private void dispatch(String phoneNumber, String code) {
        dispatchMessage(phoneNumber, "Your InnBucks verification code is " + code
                + ". It expires in " + OTP_TTL.toMinutes()
                + " minutes. Do not share this code with anyone.");
    }

    private void dispatchResetCode(String phoneNumber, String code) {
        dispatchMessage(phoneNumber, "Your Foundry password reset code is " + code
                + ". It expires in " + OTP_TTL.toMinutes()
                + " minutes. If you didn't request this, you can ignore this message.");
    }

    private void dispatchMessage(String phoneNumber, String message) {
        // Runs with NO transaction open (issueAndDeliver): if delivery fails,
        // the persisted OTP and retry-counter are put back for a clean retry.
        // Never log the code itself.

        // Country-aware channel routing. The InnBucks SMS gateway is currently
        // a single per-country adapter (the ZW deployment ships SMS via the ZW
        // gateway; KE has its own); it accepts a foreign-prefix number with a
        // 2xx and silently drops it downstream, so we'd "succeed" without ever
        // reaching the customer. Skip SMS entirely for any number that isn't
        // domestic to this deployment, and go straight to WhatsApp — which IS
        // global and works on any E.164 number.
        boolean isDomestic = isDomesticMsisdn(phoneNumber);
        if (!isDomestic) {
            log.info("[OTP] foreign MSISDN on {} deployment — routing to WhatsApp directly phone={}",
                    deploymentCountry, MsisdnMasking.mask(phoneNumber));
            whatsAppNotificationClient.sendCustomNotification(phoneNumber, message);
            log.info("[OTP] dispatched via WhatsApp (foreign MSISDN) to phone={}",
                    MsisdnMasking.mask(phoneNumber));
            return;
        }

        try {
            smsNotificationClient.sendSms(phoneNumber, message, "OTP-" + System.currentTimeMillis());
            log.info("[OTP] dispatched via SMS to phone={}", MsisdnMasking.mask(phoneNumber));
        } catch (NotificationDeliveryException smsEx) {
            log.warn("[OTP] SMS delivery failed for phone={}, falling back to WhatsApp: {}",
                    MsisdnMasking.mask(phoneNumber), smsEx.getMessage());
            whatsAppNotificationClient.sendCustomNotification(phoneNumber, message);
            log.info("[OTP] dispatched via WhatsApp fallback to phone={}", MsisdnMasking.mask(phoneNumber));
        }
    }

    /**
     * True when the MSISDN's dialling prefix resolves to the deployment's
     * country. An unresolvable MSISDN (unknown prefix) is treated as
     * non-domestic — safer to route to WhatsApp than to claim a successful
     * SMS that the local gateway silently drops.
     */
    /**
     * Canonicalise a phone-channel MSISDN to E.164 against this cell's country,
     * best-effort: an unparseable value passes through unchanged so we never
     * throw here (the generic /auth/otp endpoints accept a number and either
     * deliver or don't). Idempotent, so callers that already normalised (e.g.
     * registerTier1) are unaffected. NOT applied to the reset methods — those
     * receive an already-resolved identifier that may be an email.
     */
    private String normalize(String phoneNumber) {
        return MsisdnValidator.normalizeToE164(phoneNumber, deploymentCountry).orElse(phoneNumber);
    }

    /** Optional: decides an adopted country's home cell (CELLS_ADOPTED_COUNTRIES).
     *  Setter-injected so the plain-{@code new} unit tests are unchanged; absent
     *  there, the home cell is the number's prefix, as it always was. */
    private com.innbucks.userservice.cells.CellAffinityChecker cellAffinityChecker;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCellAffinityChecker(com.innbucks.userservice.cells.CellAffinityChecker cellAffinityChecker) {
        this.cellAffinityChecker = cellAffinityChecker;
    }

    private String homeCountryFor(String phone) {
        return cellAffinityChecker != null ? cellAffinityChecker.homeCountryFor(phone)
                : MsisdnCountryResolver.resolve(phone).orElse(deploymentCountry);
    }

    private boolean isDomesticMsisdn(String phoneNumber) {
        return MsisdnCountryResolver.resolve(phoneNumber)
                .map(c -> c.equalsIgnoreCase(deploymentCountry))
                .orElse(false);
    }

    /**
     * Runs after a successful OTP consume has committed, and tells loyalty.
     *
     * <p>The local-account half already ran inside the verify transaction
     * ({@link #materializeOrRefreshLocalAccount}): if a pending_registrations row exists for the
     * phone (the common path, set up by tier 1 customer registration), the {@link User} +
     * {@link CustomerProfile} were materialised from it and the pending row dropped; if the phone
     * already belonged to a customer, {@code phoneVerified} was flipped to true.
     */
    private void finalizeVerification(String phoneNumber) {
        // Runs AFTER the consume + materialisation committed (verifyOtp), with no
        // transaction open: the loyalty round trip must not hold the OTP or
        // account rows locked, and only a verification that really committed
        // is announced.
        //
        // Tell loyalty on EVERY successful verify, unconditionally.
        //
        // This used to fire only from inside the two branches below — the
        // pending-registration materialisation and the existing-customer
        // first-verify — which silently skipped the case that matters most now:
        // a customer of the mobile app, who authenticates against InnBucks and
        // therefore has NO user row here and NO pending registration. Their OTP
        // verified fine and loyalty was never told, so their loyalty account
        // stayed PENDING forever: earning and receiving, every spend refused.
        // That is the whole population this flow exists for.
        //
        // Unconditional is also simply correct: the OTP is the proof, and it is
        // the same proof whichever local account state happens to exist. It is
        // idempotent on the loyalty side (registerPhone reports
        // newlyRegistered=false on a repeat), so a re-verify costs one internal
        // call and changes nothing.
        //
        // Best-effort, as before: a webhook failure must not roll back a
        // verification the customer legitimately completed.
        loyaltyServiceClient.promoteUserByPhone(phoneNumber);
    }

    private void materializeOrRefreshLocalAccount(String phoneNumber) {
        var pendingOpt = pendingRegistrationRepository.findByPhoneNumber(phoneNumber);
        if (pendingOpt.isPresent()) {
            PendingRegistration pending = pendingOpt.get();
            // CUSTOMERS are auto-active once they've proven phone ownership via
            // OTP — there's no human approver in the customer onboarding flow,
            // unlike business roles (EVENT_ORGANIZER / MERCHANT_ADMIN) which
            // stay inactive until a SUPER_ADMIN approves them via /admin/users.
            // Step 4: persist home_country on the row at materialisation
            // time. Derived from the MSISDN prefix via MsisdnCountryResolver;
            // foreign numbers fall back to the deployment country so the new
            // NOT NULL column is satisfied without rejecting any historical
            // registration shape.
            String homeCountry = homeCountryFor(pending.getPhoneNumber());
            User user = User.builder()
                    .firstName("Customer")
                    .lastName("Pending")
                    .phoneNumber(pending.getPhoneNumber())
                    .password(pending.getPasswordHash())
                    .roles(User.roleNames(User.Role.CUSTOMER))
                    .mfaEnabled(false)
                    .active(true)
                    // Customers self-onboard via OTP — there is no SUPER_ADMIN
                    // approval step, so they are approved by definition. Set it
                    // explicitly so login's pending-approval check (!active &&
                    // !approved) never mistakes a customer for a pending signup.
                    .approved(true)
                    .homeCountry(homeCountry)
                    .build();
            userRepository.save(user);
            CustomerProfile profile = CustomerProfile.builder()
                    .user(user)
                    .registrationTier(1)
                    .verified(false)
                    .phoneVerified(true)
                    // A01/A04: stamp the proof-of-ownership time so the tier2/3/4
                    // gate sees a recent verification for this fresh account.
                    .phoneVerifiedAt(LocalDateTime.now(ZoneOffset.UTC))
                    .build();
            customerProfileRepository.save(profile);
            pendingRegistrationRepository.delete(pending);
            log.info("Customer account materialised from pending registration phone={} userId={}",
                    MsisdnMasking.mask(phoneNumber), user.getId());
            // The loyalty promotion that used to live here now runs
            // unconditionally in finalizeVerification, for every verify —
            // see the note there.
            return;
        }
        userRepository.findByPhoneNumber(phoneNumber)
                .filter(u -> u.hasRole(User.Role.CUSTOMER))
                .flatMap(u -> customerProfileRepository.findByUserId(u.getId()))
                .ifPresent(profile -> {
                    // A01/A04: refresh the proof-of-ownership window on EVERY
                    // successful verify — even a re-verify of an already-verified
                    // phone — so the tier2/3/4 gate sees a fresh timestamp.
                    profile.setPhoneVerifiedAt(LocalDateTime.now(ZoneOffset.UTC));
                    if (!profile.isPhoneVerified()) {
                        profile.setPhoneVerified(true);
                    }
                    // The loyalty promotion that used to be nested in that
                    // first-verify branch now runs unconditionally in
                    // finalizeVerification — see the note there.
                    customerProfileRepository.save(profile);
                });
    }

    public static class OtpRateLimitException extends RuntimeException {
        public OtpRateLimitException(String message) { super(message); }
    }
}
