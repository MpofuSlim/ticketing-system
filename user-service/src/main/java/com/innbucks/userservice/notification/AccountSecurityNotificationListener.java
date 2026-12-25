package com.innbucks.userservice.notification;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.event.AccountLockedEvent;
import com.innbucks.userservice.event.AccountSecurityAlertEvent;
import com.innbucks.userservice.event.UserDeactivatedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the "your account was locked" security alert when an account is locked
 * after repeated failed sign-ins. Both channels (email + SMS) fire when a
 * contact is on file — a lockout is security-sensitive, so we reach the user
 * everywhere we can rather than treating one as a fallback. Best-effort: a
 * delivery failure never affects the (already-persisted) lock.
 *
 * <p>{@code fallbackExecution = true} so the listener runs whether or not the
 * triggering login ran inside a transaction. Brand follows the audience —
 * InnBucks for customers, InnBucks Foundry for system users.
 */
@Component
@Slf4j
public class AccountSecurityNotificationListener {

    private final EmailNotificationClient email;
    private final SmsNotificationClient sms;

    public AccountSecurityNotificationListener(EmailNotificationClient email, SmsNotificationClient sms) {
        this.email = email;
        this.sms = sms;
    }

    /**
     * One lock alert per account per window (FC-111). A setter, so a listener
     * built with {@code new} in a unit test alerts on every lock as before.
     */
    private AccountLockAlertGate lockAlertGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLockAlertGate(AccountLockAlertGate lockAlertGate) {
        this.lockAlertGate = lockAlertGate;
    }

    // @Async hops to the notificationExecutor (see AsyncConfig) so the email
    // gateway hang we recovered from in production (Notification API HTTP 403
    // on /api/notification/email, ~39s before responding) no longer blocks the
    // /auth/login HTTP response thread that triggered the lockout. The listener
    // was already AFTER_COMMIT so the durability story is unchanged.
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAccountLocked(AccountLockedEvent event) {
        // FC-111: since TIC-186 each address locks on its own, so a lock per
        // address must not mean an email and a paid SMS per address.
        if (lockAlertGate != null && !lockAlertGate.claim(event.userId())) {
            return;
        }
        String brand = event.customer() ? "InnBucks" : "InnBucks Foundry";
        String ref = "ACCOUNT-LOCKED-" + event.userId();
        String subject = brand + " account security alert";
        String message = buildMessage(brand, event);

        if (event.email() != null && !event.email().isBlank()) {
            try {
                email.sendEmail(event.email(), subject, message, ref);
                log.info("Account-locked email sent userId={}", event.userId());
            } catch (RuntimeException ex) {
                log.warn("Account-locked email failed userId={} (account still locked): {}",
                        event.userId(), ex.getMessage());
            }
        }
        if (event.phoneNumber() != null && !event.phoneNumber().isBlank()) {
            try {
                sms.sendSms(event.phoneNumber(), message, ref);
                log.info("Account-locked SMS sent userId={}", event.userId());
            } catch (RuntimeException ex) {
                log.warn("Account-locked SMS failed userId={} (account still locked): {}",
                        event.userId(), ex.getMessage());
            }
        }
    }

    /**
     * "Something security-sensitive changed on your account" alert — password
     * changed/reset, MFA on/off, the password change locked. Same both-channels, best-effort, brand-aware
     * treatment as the lockout alert, for the same reason: the user must hear
     * about it wherever we can reach them.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSecurityAlert(AccountSecurityAlertEvent event) {
        String brand = event.customer() ? "InnBucks" : "InnBucks Foundry";
        String ref = "SECURITY-" + event.type() + "-" + event.userId();
        String subject = brand + " account security alert";
        String message = buildSecurityMessage(brand, event);

        if (event.email() != null && !event.email().isBlank()) {
            try {
                email.sendEmail(event.email(), subject, message, ref);
                log.info("Security-alert email sent userId={} type={}", event.userId(), event.type());
            } catch (RuntimeException ex) {
                log.warn("Security-alert email failed userId={} type={}: {}",
                        event.userId(), event.type(), ex.getMessage());
            }
        }
        if (event.phoneNumber() != null && !event.phoneNumber().isBlank()) {
            try {
                sms.sendSms(event.phoneNumber(), message, ref);
                log.info("Security-alert SMS sent userId={} type={}", event.userId(), event.type());
            } catch (RuntimeException ex) {
                log.warn("Security-alert SMS failed userId={} type={}: {}",
                        event.userId(), event.type(), ex.getMessage());
            }
        }
    }

    /**
     * "Your account was deactivated" notice. Email-primary, SMS-fallback
     * (mirrors the prior inline behaviour) — a deactivation notice isn't as
     * urgent as a lockout, so one delivered channel is enough. Best-effort; a
     * failure never affects the already-committed deactivation.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUserDeactivated(UserDeactivatedEvent event) {
        String brand = event.customer() ? "InnBucks" : "InnBucks Foundry";
        String ref = "ACCOUNT-DEACTIVATED-" + event.userId();
        String subject = "Your " + brand + " account has been deactivated";
        String name = (event.firstName() != null && !event.firstName().isBlank())
                ? event.firstName() : "there";
        String message = "Hi " + name + ",\n\n"
                + "Your " + brand + " account has been deactivated and you can no longer sign in. "
                + "If you believe this was a mistake, please contact your administrator.\n\n"
                + "— The " + brand + " Team";

        if (event.email() != null && !event.email().isBlank()) {
            try {
                email.sendEmail(event.email(), subject, message, ref);
                log.info("Deactivation email sent userId={}", event.userId());
                return;
            } catch (RuntimeException ex) {
                log.warn("Deactivation email failed userId={}, trying SMS: {}",
                        event.userId(), ex.getMessage());
            }
        }
        if (event.phoneNumber() != null && !event.phoneNumber().isBlank()) {
            try {
                sms.sendSms(event.phoneNumber(), message, ref);
                log.info("Deactivation SMS sent userId={}", event.userId());
            } catch (RuntimeException ex) {
                log.warn("Deactivation notification failed on all channels userId={} "
                        + "(account still deactivated): {}", event.userId(), ex.getMessage());
            }
        }
    }

    private String buildSecurityMessage(String brand, AccountSecurityAlertEvent event) {
        String name = (event.firstName() != null && !event.firstName().isBlank()) ? event.firstName() : "there";
        String line = switch (event.type()) {
            case PASSWORD_CHANGED -> "the password on your " + brand + " account was just changed.";
            case PASSWORD_RESET   -> "your " + brand + " account password was just reset.";
            case MFA_ENABLED      -> "two-factor authentication was just turned ON for your " + brand + " account.";
            case MFA_DISABLED     -> "two-factor authentication was just turned OFF for your " + brand + " account.";
            case PASSWORD_CHANGE_LOCKED -> "changing the password on your " + brand + " account is paused, because "
                    + "someone signed in to it entered the wrong current password too many times.";
        };
        String tail = event.type() == AccountSecurityAlertEvent.Type.MFA_ENABLED
                ? "If this was you, no action is needed."
                : "If this wasn't you, reset your password immediately and contact support.";
        return "Hi " + name + ",\n\n"
                + "For your security, " + line + " " + tail + "\n\n"
                + "— The " + brand + " Team";
    }

    private String buildMessage(String brand, AccountLockedEvent event) {
        String name = (event.firstName() != null && !event.firstName().isBlank()) ? event.firstName() : "there";
        String until = event.lockedUntil() == null ? "shortly" : event.lockedUntil().toString();
        return "Hi " + name + ",\n\n"
                + "Your " + brand + " account was locked after several failed sign-in attempts. "
                + "If this was you, you can try again after " + until + " (UTC). "
                + "If it wasn't you, please reset your password as soon as the lock lifts.\n\n"
                + "— The " + brand + " Team";
    }
}
