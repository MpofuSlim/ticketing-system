package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.util.MsisdnMasking;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Proof wins (TIC-186, owner decision 2026-12-16): a phone proved in the Super
 * app ({@code /auth/exchange}) or at the gate ({@code /auth/gate/sign-in}) is
 * taken back from a business registration that was NEVER approved.
 *
 * <p>Registration stores the phone it is given without proving it, so anyone
 * could register a business on a stranger's number. That number's owner was
 * then refused in the Super app ({@code not_a_customer}) and at the gate
 * ({@code account_inactive}) for as long as nobody reviewed the registration.
 *
 * <p>The registration is kept, without the phone, stamped
 * {@code users.phone_released_at} so its reviewer sees why. An APPROVED account
 * is never touched: approval is an InnBucks decision, and its phone is then a
 * business owner's, who signs in through {@code mayAlsoBeCustomer}.
 *
 * <p>One guarded UPDATE ({@code releasePhoneOfUnapprovedRegistration}): an
 * approval that commits first wins and nothing is released; the caller then
 * sees the account as it was read (unapproved, inactive) and refuses as before,
 * never grants.
 */
@Component
@Slf4j
public class SquattedPhoneRelease {

    public static final String VIA_EXCHANGE = "exchange";
    public static final String VIA_GATE = "gate";

    private final UserRepository users;
    private final AuditService auditService;
    private final Counter released;

    public SquattedPhoneRelease(UserRepository users, AuditService auditService, MeterRegistry meters) {
        this.users = users;
        this.auditService = auditService;
        this.released = Counter.builder("user.registration.phone_released")
                .description("Phones taken back from an unapproved registration by a proven sign-in (TIC-186)")
                .register(meters);
    }

    /** Whether {@code holder} is a registration a proven phone may be taken back from. */
    public static boolean releasable(User holder) {
        return holder != null && !holder.isApproved() && holder.getId() != null;
    }

    /**
     * Takes {@code phone} off {@code holder} when it is a registration never
     * approved. Call inside the sign-in's transaction, before the caller
     * creates the customer account on the number. Returns true when the phone
     * was released: the caller must then treat the number as having no account,
     * and must NOT use {@code holder} again (the persistence context is cleared).
     */
    public boolean releaseIfSquatted(User holder, String phone, String via, AuditContext context) {
        if (!releasable(holder) || phone == null) {
            return false;
        }
        Long id = holder.getId();
        java.util.UUID userUuid = holder.getUserUuid();
        int rows = users.releasePhoneOfUnapprovedRegistration(id, phone, LocalDateTime.now(ZoneOffset.UTC));
        if (rows != 1) {
            log.info("Phone not released: the registration changed first userId={} via={}", id, via);
            return false;
        }
        released.increment();
        log.warn("Phone released from an unapproved registration by a proven sign-in phone={} userId={} via={}",
                MsisdnMasking.mask(phone), id, via);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("via", via);
        metadata.put("userId", id);
        metadata.put("phone", MsisdnMasking.mask(phone));
        // Best-effort, like every sign-in audit: a broken audit path must never
        // stop the number's owner signing in.
        auditService.recordSuccess(AuditEventType.REGISTRATION_PHONE_RELEASED,
                MsisdnMasking.mask(phone), AuditService.ACTOR_TYPE_USER,
                String.valueOf(userUuid), AuditService.TARGET_TYPE_USER,
                metadata, context);
        return true;
    }
}
