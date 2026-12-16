package innbucks.paymentservice.service;

import innbucks.paymentservice.audit.AuditContext;
import innbucks.paymentservice.audit.AuditEventType;
import innbucks.paymentservice.audit.AuditService;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.entity.PaymentRail;
import innbucks.paymentservice.entity.Payment.PaymentStatus;
import innbucks.paymentservice.entity.PaymentEvent;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.repository.PaymentEventRepository;
import innbucks.paymentservice.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Ledger writes for {@link Payment}. Mirrors {@link TransactionService} —
 * each method commits in its OWN transaction ({@link Propagation#REQUIRES_NEW})
 * so the PENDING row is durable before any upstream call, and a downstream
 * failure or local rollback cannot disappear the audit trail.
 *
 * <p>Banking-grade invariants enforced here:
 * <ul>
 *   <li><b>Write-ahead:</b> openPending MUST commit before the upstream debit
 *       is invoked — an upstream success with no local row is the worst class
 *       of bug in a payment system.</li>
 *   <li><b>Journalled transitions:</b> every status change appends a
 *       {@link PaymentEvent} row IN THE SAME TRANSACTION as the change, so the
 *       ledger and its history cannot diverge.</li>
 *   <li><b>Guarded transitions:</b> {@link #LEGAL_TRANSITIONS} is the only
 *       path between states. Terminal rows (SUCCEEDED / FAILED) are immutable;
 *       an illegal request is logged loudly and SKIPPED — never applied, and
 *       never thrown either, because masking the upstream outcome from the
 *       caller is worse than refusing a bookkeeping write (the journal of the
 *       refusal is the operator's breadcrumb).</li>
 *   <li><b>No guessing:</b> IN_DOUBT exists precisely so a timeout is never
 *       recorded as FAILED. Only a reconciler that has QUERIED the processor
 *       (or an operator) moves a row out of IN_DOUBT.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentRecordService {

    /**
     * Statuses that occupy the order's single payment slot (see the
     * {@code uq_payment_active_order} partial index — this set must stay
     * the complement of that index's WHERE clause). Terminal failures free
     * the slot for a retry; everything else blocks a second payment.
     */
    public static final Set<PaymentStatus> ACTIVE_OR_SUCCEEDED =
            EnumSet.complementOf(EnumSet.of(
                    PaymentStatus.FAILED, PaymentStatus.REJECTED, PaymentStatus.EXPIRED));

    /**
     * The complete legal state machine. Anything not listed is refused.
     *
     * <p>The 2D-code flow's happy path is PENDING → TOKEN_ISSUED (code
     * minted + delivered) → SUCCEEDED (customer paid, booking confirmed).
     * TOKEN_ISSUED → EXPIRED closes a code that lapsed unpaid (frees the
     * booking slot); TOKEN_ISSUED → COMPLETED_UNCONFIRMED records
     * customer-paid-but-confirm-failed, which the reconciler's confirm-retry
     * loop promotes. The remaining reserved states (CONSENTED, EXECUTING,
     * REQUIRES_AUTH, REJECTED) still have no writer and no legal transitions.
     */
    private static final Map<PaymentStatus, Set<PaymentStatus>> LEGAL_TRANSITIONS = Map.of(
            PaymentStatus.PENDING, EnumSet.of(
                    PaymentStatus.TOKEN_ISSUED,
                    PaymentStatus.SUCCEEDED, PaymentStatus.FAILED,
                    PaymentStatus.IN_DOUBT, PaymentStatus.COMPLETED_UNCONFIRMED),
            // TOKEN_ISSUED -> IN_DOUBT is the card rail's amount-mismatch
            // parking: the status read says PAID but echoes a different
            // amount/currency than the ledger — money moved, but auto-
            // confirming the order (COMPLETED_UNCONFIRMED's sweep would)
            // could hand out goods against a disputed charge. IN_DOUBT has
            // no auto-resolver, which is exactly the point: an operator
            // reads the gateway's records and resolves by hand.
            PaymentStatus.TOKEN_ISSUED, EnumSet.of(
                    PaymentStatus.SUCCEEDED, PaymentStatus.COMPLETED_UNCONFIRMED,
                    PaymentStatus.FAILED, PaymentStatus.EXPIRED,
                    PaymentStatus.IN_DOUBT),
            PaymentStatus.IN_DOUBT, EnumSet.of(
                    PaymentStatus.SUCCEEDED, PaymentStatus.FAILED,
                    PaymentStatus.COMPLETED_UNCONFIRMED),
            // COMPLETED_UNCONFIRMED -> IN_DOUBT is Paynow's refund-before-
            // confirm parking: the money came in, the booking was never
            // confirmed, and Paynow now reports the payment refunded or
            // disputed. Left COMPLETED_UNCONFIRMED, the confirm-retry sweep
            // would still confirm the booking and issue tickets for money that
            // went back; IN_DOUBT has no auto-resolver.
            PaymentStatus.COMPLETED_UNCONFIRMED, EnumSet.of(
                    PaymentStatus.SUCCEEDED, PaymentStatus.IN_DOUBT)
    );

    private final PaymentRepository repository;
    private final PaymentEventRepository eventRepository;
    private final AuditService auditService;

    /**
     * UX pre-check companion to the DB's one-active-payment-per-order
     * index: lets the caller return a clean 409 instead of surfacing a
     * constraint violation. The index remains the arbiter under races.
     */
    @Transactional(readOnly = true)
    public boolean hasActiveOrSucceededPayment(OrderType orderType, String orderRef) {
        return repository.existsByOrderTypeAndOrderRefAndStatusIn(orderType, orderRef, ACTIVE_OR_SUCCEEDED);
    }

    /** The order's most recent payment on {@code rail}, whatever its status. */
    @Transactional(readOnly = true)
    public java.util.Optional<Payment> latestOnRail(OrderType orderType, String orderRef,
                                                     innbucks.paymentservice.entity.PaymentRail rail) {
        return repository.findFirstByOrderTypeAndOrderRefAndPaymentRailOrderByCreatedAtDesc(
                orderType, orderRef, rail);
    }

    /**
     * EcoCash charges to any of {@code msisdns} created after {@code since},
     * and the creation time of the oldest (null when there are none): the
     * per-number prompt cap's inputs.
     */
    @Transactional(readOnly = true)
    public RecentCharges recentCharges(java.util.Collection<PaymentRail> rails,
                                       java.util.Collection<String> msisdns, Instant since) {
        long count = repository.countByPaymentRailInAndCustomerMsisdnInAndCreatedAtAfter(rails, msisdns, since);
        Instant oldest = count == 0 ? null
                : repository.findFirstByPaymentRailInAndCustomerMsisdnInAndCreatedAtAfterOrderByCreatedAtAsc(
                        rails, msisdns, since).map(Payment::getCreatedAt).orElse(null);
        return new RecentCharges(count, oldest);
    }

    @Transactional(readOnly = true)
    public RecentCharges recentEcocashCharges(java.util.Collection<String> msisdns, Instant since) {
        long count = repository.countByPaymentRailAndCustomerMsisdnInAndCreatedAtAfter(
                PaymentRail.ECOCASH, msisdns, since);
        Instant oldest = count == 0 ? null
                : repository.findFirstByPaymentRailAndCustomerMsisdnInAndCreatedAtAfterOrderByCreatedAtAsc(
                        PaymentRail.ECOCASH, msisdns, since).map(Payment::getCreatedAt).orElse(null);
        return new RecentCharges(count, oldest);
    }

    public record RecentCharges(long count, Instant oldest) {}

    /** The partial unique index that enforces one active payment per order (V12). */
    static final String ACTIVE_ORDER_INDEX = "uq_payment_active_order";

    /**
     * Whether a refused {@link #openPending} write was refused by the
     * one-active-payment-per-order index — the ONLY refusal that means
     * "another attempt holds this order", and so the only one the rails may
     * answer with 409 "already in progress".
     *
     * <p>Every other integrity failure (a CHECK constraint, a NOT NULL, a
     * correlator collision) is a defect, not a race. Reading those as the race
     * is how {@code chk_payment_order_type} refusing every LOYALTY_VOUCHER row
     * reached staging as "a payment for this order is already in progress" —
     * with no row, no prompt and no charge. Walks the cause chain because
     * Spring wraps Hibernate's exception, which wraps the driver's.
     */
    public static boolean isActiveOrderConflict(org.springframework.dao.DataIntegrityViolationException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException cve
                    && ACTIVE_ORDER_INDEX.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            String message = t.getMessage();
            if (message != null && message.contains(ACTIVE_ORDER_INDEX)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /**
     * How many payment requests one phone may receive (TIC-184): at most
     * {@code max} on {@code rails} since {@code since}, counted over every
     * stored spelling of the number.
     */
    public record PromptCap(java.util.Collection<PaymentRail> rails, java.util.Collection<String> spellings,
                            Instant since, int max) {}

    /** The number already had its {@code max} prompts in the window; nothing was written. */
    public static final class PromptCapReachedException extends RuntimeException {
        private final transient RecentCharges recent;

        public PromptCapReachedException(RecentCharges recent) {
            super("prompt cap reached for this number", null, false, false);
            this.recent = recent;
        }

        public RecentCharges recent() { return recent; }
    }

    /** Advisory-lock namespace of the prompt cap: "PRMT" in ASCII. */
    static final int PROMPT_CAP_LOCK_NAMESPACE = 0x50524D54;

    /**
     * Open a payment that sends a prompt to a phone (EcoCash, OneMoney,
     * O'mari), re-checking the number's prompt cap in the same transaction as
     * the insert, under a per-number lock (TIC-184). The rails count once
     * before they extend the hold, but that count and this insert used to be
     * separate, with a call to the order's service between them: a burst of
     * requests for one phone all passed the count and each prompted the phone.
     * Under the lock, the second request sees the first one's row.
     *
     * <p>A {@code null} cap, or one with {@code max <= 0}, opens the row as
     * {@link #openPending} does. Over the cap: {@link PromptCapReachedException},
     * nothing written.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Payment openPendingUnderCap(PromptCap cap, Payment draft) {
        if (cap != null && cap.max() > 0) {
            repository.lockPromptCap(PROMPT_CAP_LOCK_NAMESPACE, promptCapKey(draft.getCustomerMsisdn()));
            long count = repository.countByPaymentRailInAndCustomerMsisdnInAndCreatedAtAfter(
                    cap.rails(), cap.spellings(), cap.since());
            if (count >= cap.max()) {
                Instant oldest = repository
                        .findFirstByPaymentRailInAndCustomerMsisdnInAndCreatedAtAfterOrderByCreatedAtAsc(
                                cap.rails(), cap.spellings(), cap.since())
                        .map(Payment::getCreatedAt).orElse(null);
                throw new PromptCapReachedException(new RecentCharges(count, oldest));
            }
        }
        return openPending(draft);
    }

    /**
     * The lock key of a payer number: its last nine digits, which every stored
     * spelling of a Zimbabwean number shares ({@code +263…}, {@code 263…},
     * {@code 0…}, the bare nine) and which always fit an int. A shorter value
     * falls back to its hash; two numbers sharing a key only queue.
     */
    public static int promptCapKey(String msisdn) {
        String digits = msisdn == null ? "" : msisdn.replaceAll("\\D", "");
        if (digits.length() >= 9) {
            return Integer.parseInt(digits.substring(digits.length() - 9));
        }
        return digits.hashCode();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Payment openPending(Payment draft) {
        draft.setStatus(PaymentStatus.PENDING);
        if (draft.getCorrelationId() == null) {
            draft.setCorrelationId(MDC.get("correlationId"));
        }
        Payment saved = repository.save(draft);
        recordEvent(saved, null, PaymentStatus.PENDING, "Ledger row opened before upstream call", null);
        log.info("payment PENDING id={} paymentReference={} orderType={} orderRef={} amount={} currency={}",
                saved.getId(), saved.getPaymentReference(), saved.getOrderType(), saved.getOrderRef(),
                saved.getAmount(), saved.getCurrency());
        return saved;
    }

    /**
     * Terminal success: money received AND booking confirmed. The upstream
     * reference lands in the legacy-named {@code veengu_transaction_id}
     * column — for 2D-code payments that's the InnBucks {@code authNumber}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSucceeded(UUID id, String veenguTransactionId, String confirmationNumber) {
        transition(id, PaymentStatus.SUCCEEDED, "Debit completed and booking confirmed",
                veenguTransactionId, payment -> {
                    payment.setVeenguTransactionId(veenguTransactionId);
                    payment.setConfirmationNumber(confirmationNumber);
                    payment.setCompletedAt(Instant.now());
                });
    }

    /**
     * 2D-code flow: the InnBucks PAYMENT code was minted. Records both
     * handles (the customer-facing code and the {@code authNumber} the
     * status poller queries with) plus our local expiry deadline, in the
     * same transaction as the PENDING → TOKEN_ISSUED transition.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markTokenIssued(UUID id, String code, String authNumber,
                                String qrCodeBase64, Instant expiresAt) {
        transition(id, PaymentStatus.TOKEN_ISSUED,
                "InnBucks payment code issued; awaiting customer approval", authNumber,
                payment -> {
                    payment.setInnbucksCode(code);
                    payment.setCodeAuthNumber(authNumber);
                    payment.setCodeQrBase64(qrCodeBase64);
                    payment.setCodeExpiresAt(expiresAt);
                });
    }

    /**
     * Card flow: a ZimSwitch COPYandPAY checkout was prepared. Records the
     * checkoutId (the widget/status handle) + the SRI digest for the widget
     * script, plus our local deadline, in the same transaction as the
     * PENDING → TOKEN_ISSUED transition. The card rail's twin of
     * {@link #markTokenIssued}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCardCheckoutIssued(UUID id, String checkoutId,
                                       String integrity, Instant expiresAt) {
        transition(id, PaymentStatus.TOKEN_ISSUED,
                "ZimSwitch card checkout prepared; awaiting shopper card entry", checkoutId,
                payment -> {
                    payment.setCheckoutId(checkoutId);
                    payment.setCheckoutIntegrity(integrity);
                    payment.setCodeExpiresAt(expiresAt);
                });
    }

    /**
     * EcoCash EIP flow: the row is armed for the charge call. Runs BEFORE the
     * upstream request — the inverse of the other two rails' order, and
     * deliberate: the EIP "instrument" is a PIN prompt EcoCash pushes to the
     * customer's phone, so a crash mid-call can leave a payable prompt live.
     * Transitioning first (correlator already on the row from openPending)
     * keeps every state truthful: PENDING provably means "no upstream call
     * attempted" (safe for the stale sweep to close), TOKEN_ISSUED means "a
     * charge may exist, keyed by this correlator" (the poller Query resolves
     * it either way). See docs/api/ecocash-eip.md.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markEcocashChargeIssued(UUID id, String clientCorrelator, Instant expiresAt) {
        transition(id, PaymentStatus.TOKEN_ISSUED,
                "EcoCash charge armed; sending the wallet PIN prompt", clientCorrelator,
                payment -> payment.setCodeExpiresAt(expiresAt));
    }

    /**
     * Paynow: the row is armed for the initiate call. Like EcoCash, this runs
     * BEFORE the upstream request: a OneMoney prompt can be live on the
     * customer's phone even when Paynow's reply is lost, so TOKEN_ISSUED with
     * the merchant trace already on the row (from openPending) means "a
     * payment may exist, look it up by this trace", and PENDING still means
     * "no call was made". One rule for all three Paynow rails.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markPaynowIssued(UUID id, String merchantTrace, Instant expiresAt) {
        transition(id, PaymentStatus.TOKEN_ISSUED,
                "Paynow payment armed; starting it with Paynow", merchantTrace,
                payment -> payment.setCodeExpiresAt(expiresAt));
    }

    /**
     * Paynow answered the initiate: record what the customer and the status
     * check need (page URL, poll URL, O'mari code URL and reference). No
     * status change, so no journal row, like the other informational writes.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPaynowInitiation(UUID id, String pollUrl, String browserUrl, String paynowReference,
                                       String otpUrl, String otpReference) {
        repository.findById(id).ifPresent(payment -> {
            payment.setPaynowPollUrl(truncate(pollUrl, 512));
            payment.setPaynowBrowserUrl(truncate(browserUrl, 512));
            if (paynowReference != null && !paynowReference.isBlank()) {
                payment.setPaynowReference(truncate(paynowReference, 64));
            }
            payment.setPaynowOtpUrl(truncate(otpUrl, 512));
            payment.setPaynowOtpReference(truncate(otpReference, 64));
            repository.save(payment);
        });
    }

    /**
     * Paynow: a status read named Paynow's reference or poll URL (a trace is
     * how a payment whose initiate reply was lost learns its poll URL). Fills
     * what is missing; never overwrites.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPaynowSeen(UUID id, String paynowReference, String pollUrl) {
        repository.findById(id).ifPresent(payment -> {
            boolean changed = false;
            if (payment.getPaynowReference() == null && paynowReference != null && !paynowReference.isBlank()) {
                payment.setPaynowReference(truncate(paynowReference, 64));
                changed = true;
            }
            if (payment.getPaynowPollUrl() == null && pollUrl != null && !pollUrl.isBlank()) {
                payment.setPaynowPollUrl(truncate(pollUrl, 512));
                changed = true;
            }
            if (changed) {
                repository.save(payment);
            }
        });
    }

    /**
     * InnBucks code and EcoCash: a poller is about to ask the rail about this
     * payment (TIC-184). Its own short transaction, before the call, so the
     * stamp holds even when the call fails, and the next pass starts with
     * payments asked longer ago. No journal row: informational.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void stampPolled(UUID id) {
        repository.stampPollChecked(id, Instant.now());
    }

    /** Paynow: when the status was last read, spacing the checks. Same no-journal rationale as the card stamp. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void stampPaynowChecked(UUID id) {
        repository.findById(id).ifPresent(payment -> {
            payment.setPaynowCheckedAt(Instant.now());
            repository.save(payment);
        });
    }

    /**
     * EcoCash EIP: a charge/Query response revealed EcoCash's own transaction
     * reference — the handle a future refund keys on. Same no-journal
     * rationale as {@link #recordCardBrand}: informational, no status change.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordEcocashReference(UUID id, String ecocashReference) {
        if (ecocashReference == null || ecocashReference.isBlank()) return;
        repository.findById(id).ifPresent(payment -> {
            if (payment.getEcocashReference() == null) {
                payment.setEcocashReference(truncate(ecocashReference, 64));
                repository.save(payment);
            }
        });
    }

    /**
     * Stamp when the COPYandPAY status endpoint was queried for this row —
     * the persisted gate that keeps the poller + instant check inside the
     * gateway's two-reads-per-checkout-per-minute throttle. Deliberately NOT
     * a {@code transition()}: no status change, and a journal row per poll
     * would flood {@code payment_event} with noise.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void stampCardStatusChecked(UUID id) {
        repository.findById(id).ifPresent(payment -> {
            payment.setCardStatusCheckedAt(Instant.now());
            repository.save(payment);
        });
    }

    /**
     * Card flow: the status response's echo verification caught the shopper's
     * brand (informational; part of the doc-recommended ID/amount/currency/
     * brand/type comparison). Same no-journal rationale as the stamp.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordCardBrand(UUID id, String brand) {
        if (brand == null || brand.isBlank()) return;
        repository.findById(id).ifPresent(payment -> {
            payment.setCardBrand(truncate(brand, 32));
            repository.save(payment);
        });
    }

    /**
     * 2D-code flow: the code lapsed unpaid (upstream says Expired/Timed Out,
     * or our local TTL passed with the code still New). Terminal — frees the
     * booking's payment slot so the customer can simply tap pay again for a
     * fresh code. NEVER call this on a row whose upstream status is unknown:
     * expiring a code the customer may have paid is the double-charge path.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markExpired(UUID id, String detail) {
        transition(id, PaymentStatus.EXPIRED, detail, null,
                payment -> payment.setCompletedAt(Instant.now()));
    }

    /**
     * Append an annotation row to the journal WITHOUT a status change
     * (from == to). Used for events that matter to an auditor but aren't
     * transitions — e.g. which channel the payment code was delivered on,
     * or that delivery failed on all channels.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void noteEvent(UUID id, String detail) {
        Payment payment = repository.findById(id).orElse(null);
        if (payment == null) {
            log.error("payment journal note requested for missing payment id={} detail={}", id, detail);
            return;
        }
        recordEvent(payment, payment.getStatus(), payment.getStatus(), detail, null);
    }

    /**
     * Card flow: ZimSwitch declined a card on this row's checkout. Closes the
     * attempt FAILED, which frees the order's payment slot, and stamps
     * {@code card_declined_at} in the same transition, so the response can
     * say "your card was declined" rather than the generic failure. One
     * transition, so the status and the stamp never disagree. Refused like
     * any illegal transition when the row is no longer open (a paid row stays
     * paid and gets no stamp).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCardDeclined(UUID id, String upstreamCode, String upstreamMessage, String detail) {
        transition(id, PaymentStatus.FAILED, detail, null, payment -> {
            Instant now = Instant.now();
            payment.setUpstreamErrorCode(truncate(upstreamCode, 64));
            payment.setUpstreamErrorMessage(truncate(upstreamMessage, 500));
            payment.setCardDeclinedAt(now);
            payment.setCompletedAt(now);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID id, String upstreamCode, String upstreamMessage) {
        transition(id, PaymentStatus.FAILED,
                "Upstream rejected: " + upstreamCode, null, payment -> {
                    payment.setUpstreamErrorCode(truncate(upstreamCode, 64));
                    payment.setUpstreamErrorMessage(truncate(upstreamMessage, 500));
                    payment.setCompletedAt(Instant.now());
                });
    }

    /**
     * The upstream call timed out or returned an unclassifiable outcome —
     * money MAY have moved. The row is parked, never auto-failed; the
     * reconciler (or an operator, by checking the processor's records)
     * resolves it. The customer-facing response for such rows is PROCESSING.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markInDoubt(UUID id, String reason) {
        transition(id, PaymentStatus.IN_DOUBT, reason, null, payment -> { });
    }

    /**
     * Money DEFINITELY moved (upstream reported COMPLETED with the given
     * reference) but the booking confirm failed. Records the upstream
     * reference immediately — it is the recovery handle — and leaves the
     * row for the reconciler's confirm-retry loop. This state previously
     * (incorrectly) landed as FAILED, which told the ledger no money moved.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompletedUnconfirmed(UUID id, String veenguTransactionId, String detail) {
        transition(id, PaymentStatus.COMPLETED_UNCONFIRMED, detail, veenguTransactionId,
                payment -> payment.setVeenguTransactionId(veenguTransactionId));
    }

    /**
     * Reconciler resolution of {@link PaymentStatus#COMPLETED_UNCONFIRMED}:
     * the booking confirm finally went through, promote to SUCCEEDED. Only
     * from COMPLETED_UNCONFIRMED: a row an operator's case parked IN_DOUBT
     * meanwhile stays parked.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void resolveUnconfirmed(UUID id, String confirmationNumber) {
        resolveUnconfirmed(id, confirmationNumber, "Reconciler confirmed booking after earlier failure");
    }

    /** {@link #resolveUnconfirmed(UUID, String)} with the journal line of the caller's choosing. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean resolveUnconfirmed(UUID id, String confirmationNumber, String detail) {
        return transitionFrom(id, EnumSet.of(PaymentStatus.COMPLETED_UNCONFIRMED), PaymentStatus.SUCCEEDED,
                detail, null, payment -> {
                    payment.setConfirmationNumber(confirmationNumber);
                    payment.setCompletedAt(Instant.now());
                });
    }

    /**
     * Paynow: the payment is paid. Records that FIRST, and only while the row
     * is still open (TOKEN_ISSUED), under the row lock: returns false when
     * another writer already closed it or recorded the payment, and the caller
     * must then not confirm the order. On true the caller confirms the order
     * and promotes the row with {@link #resolveUnconfirmed(UUID, String, String)};
     * a failed confirm leaves it COMPLETED_UNCONFIRMED for the confirm-retry.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claimPaid(UUID id, String upstreamRef, String detail) {
        return transitionFrom(id, EnumSet.of(PaymentStatus.TOKEN_ISSUED), PaymentStatus.COMPLETED_UNCONFIRMED,
                detail, upstreamRef, payment -> {
                    if (upstreamRef != null && !upstreamRef.isBlank()) {
                        payment.setVeenguTransactionId(truncate(upstreamRef, 64));
                    }
                });
    }

    /**
     * Paynow: money came in but the booking was never confirmed, and Paynow
     * now reports the payment refunded or disputed. Parks the row IN_DOUBT so
     * the confirm-retry stops; false when the row is no longer
     * COMPLETED_UNCONFIRMED (the retry confirmed it first).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean parkUnconfirmedInDoubt(UUID id, String reason) {
        return transitionFrom(id, EnumSet.of(PaymentStatus.COMPLETED_UNCONFIRMED), PaymentStatus.IN_DOUBT,
                reason, null, payment -> { });
    }

    /**
     * Paynow: hand this payment to an operator, once. True for the one caller
     * that set the mark; false when it was already set, so the same case is
     * not raised twice by a repeated update or a re-check.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean flagPaynowOperatorCase(UUID id) {
        return repository.flagPaynowOperatorCase(id, Instant.now()) == 1;
    }

    /**
     * Claim the one stuck-payment alert for a payment still waiting on its
     * confirm (COMPLETED_UNCONFIRMED). True only for the caller that stamped
     * it: false when it was alerted before, or when the row moved on (parked
     * IN_DOUBT, confirmed) while the retry's confirm was in flight. Committed
     * before any message goes out, so a crash under-alerts, never repeats.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claimStuckPaymentAlert(UUID id) {
        return repository.claimStuckPaymentAlert(id, Instant.now(), PaymentStatus.COMPLETED_UNCONFIRMED) == 1;
    }

    private void transition(UUID id, PaymentStatus target, String detail,
                            String upstreamRef, java.util.function.Consumer<Payment> mutator) {
        transitionFrom(id, null, target, detail, upstreamRef, mutator);
    }

    /**
     * The one path between states. Reads the row LOCKED, so two writers that
     * both saw it open queue here and the second sees the first one's result:
     * a close and a paid read can no longer both apply. With
     * {@code expectedFrom} set, the move happens only from one of those
     * states. Returns whether it applied (an idempotent replay counts as not
     * applied).
     */
    private boolean transitionFrom(UUID id, Set<PaymentStatus> expectedFrom, PaymentStatus target, String detail,
                                   String upstreamRef, java.util.function.Consumer<Payment> mutator) {
        Payment payment = repository.findByIdForUpdate(id).orElse(null);
        if (payment == null) {
            // Defensive no-op: the row should exist (we just opened it). If it
            // doesn't, something deleted it out from under us — log loudly but
            // don't throw and mask the upstream outcome from the caller.
            log.error("payment transition to {} requested for missing payment id={}", target, id);
            return false;
        }
        PaymentStatus from = payment.getStatus();
        if (from == target) {
            // Idempotent replay (e.g. reconciler and request thread racing to
            // record the same outcome) — nothing to do, nothing to journal.
            log.debug("payment transition no-op id={} already {}", id, target);
            return false;
        }
        if (expectedFrom != null && !expectedFrom.contains(from)) {
            log.info("payment transition to {} skipped id={} paymentReference={}: the row is {} now, not {} — detail={}",
                    target, id, payment.getPaymentReference(), from, expectedFrom, detail);
            return false;
        }
        Set<PaymentStatus> allowed = LEGAL_TRANSITIONS.getOrDefault(from, Set.of());
        if (!allowed.contains(target)) {
            // Illegal transition — most critically: terminal rows are immutable.
            // Refuse, journal nothing, and shout. (A FAILED->SUCCEEDED request,
            // for instance, means two code paths disagree about an outcome —
            // an operator must look, not a best-effort overwrite.)
            log.error("ILLEGAL payment transition refused id={} paymentReference={} {} -> {} detail={}",
                    id, payment.getPaymentReference(), from, target, detail);
            return false;
        }
        mutator.accept(payment);
        payment.setStatus(target);
        repository.save(payment);
        recordEvent(payment, from, target, detail, upstreamRef);
        // A09: tamper-evident audit alongside the plain PaymentEvent journal.
        // The PaymentEvent row is a mutable history log; this seals a keyed HMAC
        // row (audit_events) that the AuditIntegrityVerifier can prove wasn't
        // altered after the fact — the money-movement trail for a payments box.
        auditTransition(payment, from, target, detail, upstreamRef);
        log.info("payment {} -> {} id={} paymentReference={} upstreamRef={}",
                from, target, payment.getId(), payment.getPaymentReference(), upstreamRef);
        return true;
    }

    /**
     * A09: write a tamper-evident audit row for a money-significant transition.
     * Maps the target status to the payment audit taxonomy; intermediate states
     * (PENDING and the reserved veengu states) carry no money outcome and are
     * skipped. Runs through {@link AuditService} (its own REQUIRES_NEW tx that
     * swallows failures), so it never breaks or blocks the ledger write.
     */
    private void auditTransition(Payment payment, PaymentStatus from, PaymentStatus to,
                                 String detail, String upstreamRef) {
        AuditEventType type;
        String outcome;
        switch (to) {
            case TOKEN_ISSUED -> { type = AuditEventType.PAYMENT_CODE_GENERATED; outcome = AuditService.OUTCOME_SUCCESS; }
            case SUCCEEDED -> { type = AuditEventType.PAYMENT_CONFIRMED; outcome = AuditService.OUTCOME_SUCCESS; }
            case FAILED, REJECTED, EXPIRED -> { type = AuditEventType.PAYMENT_FAILED; outcome = AuditService.OUTCOME_FAILURE; }
            // Money may have moved but the outcome is unconfirmed/unclassifiable —
            // the operator-queue states. Recorded as FAILURE so "not cleanly
            // succeeded" is one filter.
            case IN_DOUBT, COMPLETED_UNCONFIRMED -> { type = AuditEventType.PAYMENT_STATUS_UNKNOWN; outcome = AuditService.OUTCOME_FAILURE; }
            default -> { return; } // PENDING / CONSENTED / EXECUTING / REQUIRES_AUTH — not money-terminal
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("from", from == null ? null : from.name());
        metadata.put("to", to.name());
        if (payment.getOrderType() != null) metadata.put("orderType", payment.getOrderType().name());
        if (payment.getOrderRef() != null) metadata.put("orderRef", payment.getOrderRef());
        if (payment.getBookingId() != null) metadata.put("bookingId", payment.getBookingId().toString());
        if (payment.getAmount() != null) metadata.put("amount", String.valueOf(payment.getAmount()));
        if (payment.getCurrency() != null) metadata.put("currency", payment.getCurrency());
        if (payment.getPaymentReference() != null) metadata.put("paymentReference", payment.getPaymentReference());
        if (upstreamRef != null) metadata.put("upstreamRef", upstreamRef);
        auditService.record(
                type,
                outcome,
                "system", AuditService.ACTOR_TYPE_SYSTEM,
                payment.getId().toString(), "PAYMENT",
                AuditService.OUTCOME_FAILURE.equals(outcome) ? detail : null,
                metadata,
                AuditContext.none());
    }

    private void recordEvent(Payment payment, PaymentStatus from, PaymentStatus to,
                             String detail, String upstreamRef) {
        eventRepository.save(PaymentEvent.builder()
                .paymentId(payment.getId())
                .fromStatus(from == null ? null : from.name())
                .toStatus(to.name())
                .detail(truncate(detail, 500))
                .upstreamRef(truncate(upstreamRef, 64))
                .correlationId(payment.getCorrelationId() != null
                        ? payment.getCorrelationId() : MDC.get("correlationId"))
                .build());
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
