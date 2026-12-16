package com.innbucks.userservice.service;

import com.innbucks.userservice.repository.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Deletes business registrations that nobody approved within 30 days
 * (TIC-186, owner decision 2026-12-16), through the ordinary rejection
 * ({@link RegistrationRejectionService#reject}): the same checks, the same
 * required audit row, the same notice to the applicant, and the email, phone
 * and BPO free to register again. Approved accounts are never chosen.
 *
 * <p>Why: registration stores a phone and an email nobody proved, so a
 * registration left pending held a stranger's number (and address) for good.
 * A proven sign-in takes the number back at once ({@link SquattedPhoneRelease});
 * this takes the rest back after 30 days.
 *
 * <p>A registration the rejection refuses (another member in its business, a
 * loyalty merchant, a customer account, ...) is left for a person and counted
 * {@code kept}; InnRewards not answering is retried the next night.
 *
 * <p><b>Why there is no lock (the CLAUDE.md replica rule).</b> user-service has
 * no ShedLock, and none is needed: each rejection locks the account row and
 * re-checks it, so on two replicas the second finds the row gone or changed and
 * is refused; only the committed rejection sends a notice.
 */
@Component
@Slf4j
public class RegistrationExpiryJob {

    static final String ACTOR = "system:registration-expiry";

    private final UserRepository users;
    private final RegistrationRejectionService rejections;
    private final boolean enabled;
    private final Duration after;
    private final int batchSize;
    private final Counter deleted;
    private final Counter kept;

    public RegistrationExpiryJob(UserRepository users,
                                 RegistrationRejectionService rejections,
                                 @Value("${auth.registration-expiry.enabled:true}") boolean enabled,
                                 @Value("${auth.registration-expiry.after:P30D}") Duration after,
                                 @Value("${auth.registration-expiry.batch-size:100}") int batchSize,
                                 MeterRegistry meters) {
        if (after.compareTo(Duration.ofDays(7)) < 0) {
            throw new IllegalStateException("auth.registration-expiry.after must be at least 7 days, was " + after);
        }
        this.users = users;
        this.rejections = rejections;
        this.enabled = enabled;
        this.after = after;
        this.batchSize = Math.max(1, batchSize);
        this.deleted = counter(meters, "deleted");
        this.kept = counter(meters, "kept");
    }

    private static Counter counter(MeterRegistry meters, String outcome) {
        return Counter.builder("user.registration.expired")
                .description("Unapproved registrations looked at by the 30-day expiry (TIC-186)")
                .tag("outcome", outcome)
                .register(meters);
    }

    /** The reason the applicant reads ("Reason: ..."). */
    String reason() {
        return "It was not approved within " + after.toDays() + " days.";
    }

    @Scheduled(cron = "${auth.registration-expiry.cron:0 23 2 * * *}", zone = "UTC")
    public void expire() {
        if (!enabled) {
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now(ZoneOffset.UTC).minus(after);
        List<Long> ids = users.findUnapprovedRegistrationsBefore(cutoff, PageRequest.of(0, batchSize));
        int removed = 0;
        int left = 0;
        for (Long id : ids) {
            try {
                rejections.reject(id, reason(), ACTOR, AuditContext.none());
                deleted.increment();
                removed++;
            } catch (RuntimeException refused) {
                // Refused (kept for a person), changed under us, or InnRewards
                // did not answer: never fatal to the rest of the run.
                kept.increment();
                left++;
                log.info("Registration expiry left userId={} for review: {}", id, refused.getMessage());
            }
        }
        if (!ids.isEmpty()) {
            log.info("Registration expiry: {} deleted, {} left for review, older than {}", removed, left, cutoff);
        }
    }
}
