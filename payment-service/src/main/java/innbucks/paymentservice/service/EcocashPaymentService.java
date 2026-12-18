package innbucks.paymentservice.service;

import innbucks.paymentservice.client.EcocashApiException;
import innbucks.paymentservice.client.EcocashApiTransientException;
import innbucks.paymentservice.client.EcocashChargeStatus;
import innbucks.paymentservice.client.EcocashCurrencies;
import innbucks.paymentservice.client.EcocashEipClient;
import innbucks.paymentservice.client.EcocashProperties;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.entity.PaymentRail;
import innbucks.paymentservice.order.ConfirmOutcome;
import innbucks.paymentservice.order.OrderGateway;
import innbucks.paymentservice.order.OrderGatewayRegistry;
import innbucks.paymentservice.order.OrderSnapshot;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import innbucks.paymentservice.util.MsisdnMasking;
import jakarta.annotation.PostConstruct;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Orchestrates an <b>EcoCash Instant Payment (EIP)</b> wallet charge — the
 * third rail beside the InnBucks 2D-code and ZimSwitch card rails, serving
 * any product wired behind an {@link OrderGateway}. Spec + safety analysis:
 * {@code docs/api/ecocash-eip.md}.
 *
 * <pre>
 *   1. gateway.fetch(orderRef): amount in cents, currency, payer msisdn
 *   2. gateway.extendHold(orderRef, promptExpiresAt + grace): the product
 *      hold provably outlives the prompt's last payable instant BEFORE any
 *      ledger write or upstream call; step 4 records the same deadline
 *   3. Open a PENDING ledger row WITH the clientCorrelator already on it
 *   4. markEcocashChargeIssued: PENDING -> TOKEN_ISSUED, BEFORE the upstream
 *      call — inverted vs the other rails, and load-bearing: the EIP
 *      "instrument" is a PIN prompt ECOCASH delivers to the customer's
 *      phone, so a crash mid-call can leave a payable prompt live. With this
 *      ordering PENDING provably means "no upstream call attempted" (the
 *      stale sweep may close it) and TOKEN_ISSUED means "a charge may exist,
 *      keyed by this correlator" (the Query poller resolves it either way).
 *   5. POST the charge (amount as a MAJOR-unit JSON number — the client
 *      converts; clientCorrelator = the idempotency key, NEVER retried)
 *      - accepted    -> stays TOKEN_ISSUED; the customer approves on their
 *                       phone and the poller/webhook-triggered Query resolves
 *      - refused 4xx -> FAILED (no prompt was pushed; slot freed)
 *      - ambiguous   -> stays TOKEN_ISSUED — deliberately NOT failed: the
 *                       prompt may be live, and the Query resolves the truth
 *   6. Return PROCESSING — the FE shows "approve the prompt on your phone"
 *      and polls the order; there is no artifact to render on this rail.
 * </pre>
 *
 * <p><b>Resolution rules</b> (each pinned in the spec doc):
 * <ul>
 *   <li>{@code transactionOperationStatus} is the ONLY outcome field:
 *       COMPLETED = money moved; FAILED = subscriber rejected = positively
 *       unpaid (terminal FAILED, slot freed); everything else is open.</li>
 *   <li><b>Echo verification:</b> a COMPLETED read whose amount/currency
 *       echo disagrees with the ledger parks IN_DOUBT for an operator —
 *       never confirmed, never guessed.</li>
 *   <li><b>Still-pending past deadline + grace expires locally</b> — the
 *       code rail's "still New" rule: upstream POSITIVELY reports
 *       unapproved at the moment of the read. UNKNOWN/error never expires
 *       a row.</li>
 *   <li><b>NOT_FOUND past deadline + grace</b> is the positive "no charge
 *       exists" answer (crash-before-call leftover) — slot freed.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EcocashPaymentService {

    /**
     * Slack past the local prompt TTL before a still-pending/NOT_FOUND row
     * is closed — absorbs clock skew and a poll cycle's worth of lag, same
     * constant discipline as the other two rails. A prompt approved inside
     * it still confirms, so the prompt's last payable instant is deadline +
     * this grace, and that is what the product hold is sized from.
     */
    static final Duration PROMPT_EXPIRY_GRACE = Duration.ofMinutes(2);

    private static final SecureRandom RANDOM = new SecureRandom();

    /** {@code upstream_error_code} of a charge EcoCash itself reported FAILED. */
    public static final String DECLINED_CODE = "subscriber_rejected";

    /** Stored when EcoCash reports FAILED without saying why; never shown to a customer. */
    static final String DECLINED_WITHOUT_REASON =
            "EcoCash reports the charge FAILED (subscriber rejected or prompt lapsed upstream)";

    /**
     * The customer-facing reason for a charge EcoCash declined: EcoCash's own
     * words when it gave any (e.g. "You have insufficient funds to complete
     * this transaction."), else null.
     */
    public static String declineReason(Payment p) {
        if (p == null || !DECLINED_CODE.equals(p.getUpstreamErrorCode())) return null;
        String m = p.getUpstreamErrorMessage();
        return m == null || m.isBlank() || DECLINED_WITHOUT_REASON.equals(m) ? null : m;
    }

    private final PaymentRecordService paymentRecordService;
    private final EcocashEipClient ecocashClient;
    private final EcocashProperties ecocashProperties;
    private final OrderGatewayRegistry orderGatewayRegistry;
    private final CodePaymentResolutionService resolutionService;
    private final PaymentMetrics metrics;

    /** Cell currency fallback, mirroring the other rails. */
    @Value("${innbucks.currency:USD}")
    private String cellCurrency;

    /**
     * Surface an EcoCash-incompatible cell currency at BOOT, not at the first
     * customer attempt — the same posture as the client's HALF-PROVISIONED
     * notify-URL check.
     *
     * <p>This is the quietest misconfiguration on the rail. The cell currency
     * is written to the ledger AND sent on the wire (the same string), so a
     * value EcoCash does not accept does not merely fail one payment: every
     * charge that falls back to it is refused, and a value the QUERY
     * *normalises* (e.g. a numeric ISO code — preprod echoes {@code "840"}
     * back as {@code "USD"}) would instead let charges succeed and then park
     * 100% of them IN_DOUBT on the echo check, with no error anywhere.
     *
     * <p>Logs rather than fails boot, deliberately: this rail may be unused on
     * a cell, and taking payment-service down for it would be disproportionate
     * — the charge-time guard in {@link #startCharge} is what actually refuses.
     */
    @PostConstruct
    void warnOnUnsupportedCellCurrency() {
        if (ecocashClient.isConfigured() && !EcocashCurrencies.isSupported(cellCurrency)) {
            log.error("EcoCash rail: innbucks.currency='{}' is not a currency EcoCash accepts {}. "
                    + "Every EcoCash charge that falls back to the cell currency will be REFUSED (503). "
                    + "Set it to a supported alpha-3 code — see EcocashCurrencies.",
                    cellCurrency, EcocashCurrencies.SUPPORTED);
        }
    }

    /**
     * The line the customer reads on the EcoCash PIN prompt (the charge's
     * {@code description} and {@code remarks}). It names the product being
     * paid for: a voucher bought at an InnRewards till used to read "Ticketize
     * online payment", which a customer approving a PIN has every reason to
     * distrust. An exhaustive switch, so a new {@link OrderType} cannot ship
     * without deciding its wording. Kept within the length of EcoCash's own
     * sample ("Online Merchant Payment Request").
     */
    static String promptDescription(OrderType orderType) {
        return switch (orderType) {
            // MARKETPLACE keeps the historical wording until the marketplace
            // brand for the prompt is decided — this change is about vouchers.
            case BOOKING, MARKETPLACE -> "Ticketize online payment";
            case LOYALTY_VOUCHER -> "InnRewards voucher payment";
        };
    }

    /** Whether the rail can talk to its gateway (poller predicate). */
    public boolean isRailConfigured() {
        return ecocashClient.isConfigured();
    }

    /** Everything the FE needs after a charge attempt (or a terminal verdict). */
    @Builder
    public record EcocashChargeOutcome(
            Payment payment,
            boolean failed,
            Instant promptExpiresAt,
            String upstreamCode,
            String upstreamMessage) {
    }

    /**
     * Start an EIP charge for any product order. Mirrors
     * {@link ZimswitchCardPaymentService#startCheckout} step for step and
     * throws the same {@link InvalidPaymentRequestException} vocabulary so
     * the controller's error mapping stays rail-agnostic.
     */
    public EcocashChargeOutcome startCharge(OrderType orderType, String orderRef) {
        return startCharge(orderType, orderRef, null);
    }

    /**
     * {@link #startCharge(OrderType, String)} with a payer number (TIC-151):
     * when set (canonical, see {@link PayerPhones#canonical}), the PIN prompt
     * goes to it instead of the order's phone, and a recent decline holds the
     * order only when it was for this same number.
     */
    public EcocashChargeOutcome startCharge(OrderType orderType, String orderRef, String payerPhone) {
        Objects.requireNonNull(orderType, "orderType");
        Objects.requireNonNull(orderRef, "orderRef");
        OrderGateway gateway = orderGatewayRegistry.forType(orderType);
        String noun = orderType == OrderType.BOOKING ? "booking" : "order";

        // Fail BEFORE claiming the order's payment slot when the rail can't
        // work. canStartCharge(), not isConfigured(): notifyUrl is an
        // upstream-MANDATORY charge field, so without it every charge is
        // refused — but the ledger row we would open holds the order's ONLY
        // payment slot across all three rails.
        if (!ecocashClient.canStartCharge()) {
            metrics.incEcocashCharge(ecocashClient.isConfigured()
                    ? "no_notify_url" : "unconfigured");
            if (ecocashClient.isConfigured()) {
                log.error("[ecocash] charge refused: ECOCASH_NOTIFY_URL is blank or not an absolute "
                        + "http(s) URL. Credentials ARE present, so the rail looks provisioned. Set it "
                        + "to the public edge webhook (https://…/foundry/payments/ecocash/notify).");
            }
            throw new InvalidPaymentRequestException(
                    "EcoCash payments are not available on this deployment", 503);
        }

        // One active payment per order — across ALL rails (the
        // uq_payment_active_order index is rail-agnostic).
        if (paymentRecordService.hasActiveOrSucceededPayment(orderType, orderRef)) {
            throw new InvalidPaymentRequestException(
                    "A payment for this " + noun + " is already in progress or completed", 409);
        }

        requireNoRecentDecline(orderType, orderRef, payerPhone);

        OrderSnapshot snapshot = gateway.fetch(orderRef);
        if (!snapshot.payable()) {
            throw new InvalidPaymentRequestException(
                    "This " + noun + " is not awaiting payment — it may already be paid, cancelled or expired",
                    409);
        }
        long amountCents = snapshot.amountCents();
        if (amountCents <= 0) {
            throw new InvalidPaymentRequestException(
                    capitalize(noun) + " has no positive amount; cannot request payment", 422);
        }
        // Canonicalise ONCE. The same string is written to the ledger and sent
        // on the wire, and echoMismatch compares the query echo against the
        // ledger — so trimming/casing here is what keeps that comparison
        // byte-honest.
        boolean currencyFromCell = false;
        String currency = EcocashCurrencies.canonical(snapshot.currency());
        if (currency == null) {
            currency = EcocashCurrencies.canonical(cellCurrency);
            currencyFromCell = true;
        }
        // Refuse an unsupported currency BEFORE the hold, the ledger row and
        // the wire. This CANNOT be left to EcoCash to reject: measured on
        // preprod, an unsupported currencyCode comes back as their edge WAF's
        // text/html "Request Rejected" page, which the client correctly treats
        // as INFRASTRUCTURE (transient) rather than a status — so the row would
        // sit in TOKEN_ISSUED and the poller would retry it forever, holding
        // the order's ONLY payment slot across all three rails. See
        // EcocashCurrencies for the full reasoning.
        if (!EcocashCurrencies.isSupported(currency)) {
            metrics.incEcocashCharge("unsupported_currency");
            if (currencyFromCell) {
                // Server-side misconfiguration: nothing the customer can fix,
                // and every EcoCash charge on this cell is affected.
                log.error("[ecocash] charge refused: cell currency innbucks.currency='{}' is not "
                        + "accepted by EcoCash {}. EVERY EcoCash charge on this cell will be refused "
                        + "until it is corrected.", cellCurrency, EcocashCurrencies.SUPPORTED);
                throw new InvalidPaymentRequestException(
                        "EcoCash payments are not available on this deployment", 503);
            }
            log.warn("[ecocash] charge refused: {} {} is priced in {}, which EcoCash does not accept {}",
                    noun, orderRef, currency, EcocashCurrencies.SUPPORTED);
            throw new CurrencyNotAcceptedException("EcoCash", currency);
        }
        String customerMsisdn = payerMsisdn(payerPhone, snapshot.payerMsisdn(), noun);
        requirePromptRoomFor(customerMsisdn);

        // Product hold must outlive the prompt BEFORE any ledger write or
        // upstream call. The deadline is fixed ONCE, here: the hold is sized
        // from it (+ the resolver's grace, inside which an approval still
        // confirms) and the TOKEN_ISSUED step below records the same instant.
        Instant promptExpiresAt = Instant.now().plus(ecocashProperties.getChargeTtl());
        gateway.extendHold(orderRef, promptExpiresAt.plus(PROMPT_EXPIRY_GRACE));

        String paymentReference = SettlementReference.forTag(snapshot.settlementTag());
        String clientCorrelator = mintCorrelator();
        Payment draft = Payment.builder()
                .paymentReference(paymentReference)
                .paymentRail(PaymentRail.ECOCASH)
                .orderType(orderType)
                .orderRef(orderRef)
                .bookingId(orderType == OrderType.BOOKING ? asUuid(orderRef) : null)
                .customerMsisdn(customerMsisdn)
                .amount(BigDecimal.valueOf(amountCents, 2))
                .currency(currency)
                // On the row BEFORE any upstream call: the whole crash-safety
                // story of this rail hangs on the correlator never being
                // known only in memory.
                .ecocashClientCorrelator(clientCorrelator)
                .build();
        Payment opened;
        try {
            // The cap is counted again under a per-number lock in the same
            // transaction as the insert (TIC-184): the count above ran before
            // the hold call, so a burst for one phone could all pass it.
            opened = paymentRecordService.openPendingUnderCap(promptCap(customerMsisdn), draft);
        } catch (PaymentRecordService.PromptCapReachedException e) {
            throw promptCapRefusal(customerMsisdn, e.recent(), Instant.now());
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            if (!PaymentRecordService.isActiveOrderConflict(e)) {
                // A schema refusal, not a race: surface it as the defect it is.
                log.error("[ecocash] ledger refused the payment row (not the active-order index) "
                        + "orderType={} orderRef={}", orderType, orderRef, e);
                throw e;
            }
            log.warn("[ecocash] concurrent payment refused by active-order index orderType={} orderRef={}",
                    orderType, orderRef);
            throw new InvalidPaymentRequestException(
                    "A payment for this " + noun + " is already in progress or completed", 409);
        }

        // TOKEN_ISSUED BEFORE the upstream call — see the class javadoc.
        paymentRecordService.markEcocashChargeIssued(opened.getId(), clientCorrelator, promptExpiresAt);

        try {
            EcocashChargeStatus accepted = ecocashClient.charge(
                    clientCorrelator, customerMsisdn, amountCents, currency, paymentReference,
                    promptDescription(orderType));
            paymentRecordService.recordEcocashReference(opened.getId(), accepted.ecocashReference());
            metrics.incEcocashCharge("charged");
            log.info("[ecocash] charge issued paymentReference={} orderType={} clientCorrelator={} promptExpiresAt={}",
                    paymentReference, orderType, clientCorrelator, promptExpiresAt);
        } catch (EcocashApiException e) {
            // Active 4xx refusal: no prompt was pushed, no money can move —
            // closing FAILED frees the slot for a clean retry.
            log.warn("[ecocash] charge refused paymentReference={} status={}: {}",
                    paymentReference, e.getStatusCode(), e.getMessage());
            paymentRecordService.markFailed(opened.getId(), "ecocash_refused", e.getMessage());
            metrics.incEcocashCharge("refused");
            return EcocashChargeOutcome.builder()
                    .payment(opened)
                    .failed(true)
                    .upstreamCode("ecocash_refused")
                    .upstreamMessage("EcoCash could not start this payment; please try again")
                    .build();
        } catch (EcocashApiTransientException e) {
            // Ambiguous: the charge MAY have gone through and a PIN prompt
            // may be live on the customer's phone. Deliberately NOT failed
            // and NEVER retried — the row stays TOKEN_ISSUED and the Query
            // poller resolves the truth (NOT_FOUND past the deadline closes
            // it if the charge never existed).
            paymentRecordService.noteEvent(opened.getId(),
                    "Charge outcome ambiguous (" + e.getMessage() + ") — a prompt may be live; "
                            + "the Query poller will resolve this row");
            metrics.incEcocashCharge("ambiguous");
            log.warn("[ecocash] charge ambiguous paymentReference={} clientCorrelator={} — leaving row for the poller: {}",
                    paymentReference, clientCorrelator, e.getMessage());
        }

        return EcocashChargeOutcome.builder()
                .payment(opened)
                .failed(false)
                .promptExpiresAt(promptExpiresAt)
                .build();
    }

    /**
     * The number the PIN prompt goes to, as {@code +263…}: the payer number
     * when one was sent, else the order's phone. Marketplace and voucher orders
     * keep the payer phone as it was typed, so the order's phone is checked
     * here, BEFORE the hold, the ledger row and the wire (batch 4 of the
     * bot-abuse review). One canonical spelling is what the charge sends, what
     * {@code customer_msisdn} stores and what the Query is later keyed by, so a
     * stored number can never be one the poller refuses to query.
     */
    private String payerMsisdn(String payerPhone, String orderPhone, String noun) {
        if (payerPhone != null) {
            String canonical = PayerPhones.canonical(payerPhone);
            if (canonical == null) {
                metrics.incEcocashCharge("bad_payer_phone");
                throw new InvalidPaymentRequestException(PayerPhones.INVALID_MESSAGE, 400);
            }
            return canonical;
        }
        if (orderPhone == null || orderPhone.isBlank()) {
            throw new InvalidPaymentRequestException(
                    capitalize(noun) + " has no payer phone number — create the " + noun
                            + " with a phone number, or send payerPhone, before paying", 400);
        }
        String canonical = PayerPhones.canonical(orderPhone);
        if (canonical == null) {
            metrics.incEcocashCharge("bad_payer_phone");
            log.info("[ecocash] charge refused: the {}'s phone {} is not a Zimbabwean mobile",
                    noun, MsisdnMasking.mask(orderPhone));
            throw new InvalidPaymentRequestException(PayerPhones.orderPhoneInvalidMessage(noun), 400);
        }
        return canonical;
    }

    /**
     * The per-number prompt cap: at most {@code maxPromptsPerNumber} charges to
     * one phone within the window, or 429. A charge pushes a PIN prompt to
     * the order's payer phone, which is whatever the order was created with,
     * so without this one caller could aim a stream of orders at someone
     * else's number. Counted over every spelling of the number, so writing it
     * differently on each order does not reset the count. Refused before the
     * hold is extended or a ledger row opened, so nothing is held for it.
     */
    /**
     * The decline hold: an order whose latest EcoCash charge EcoCash DECLINED
     * (FAILED, e.g. insufficient funds) within {@code declineHold} gets that
     * decline back instead of a new charge. EcoCash sends the customer an SMS
     * for every charge, and a declined wallet declines again at once, so a
     * client re-POSTing on a timer used to send one SMS per call (twenty for
     * one booking, 2026-10-28). A charge that merely EXPIRED is not held: the
     * customer may simply have missed the prompt.
     */
    private void requireNoRecentDecline(OrderType orderType, String orderRef, String payerPhone) {
        Payment last = paymentRecordService.latestOnRail(orderType, orderRef, PaymentRail.ECOCASH).orElse(null);
        if (last == null) {
            return;
        }
        // A buyer whose wallet declined may try another wallet at once: the
        // hold stops repeat prompts to the SAME phone (TIC-151).
        if (payerPhone != null && !PayerPhones.sameNumber(payerPhone, last.getCustomerMsisdn())) {
            return;
        }
        Long seconds = declineHoldRemaining(last);
        if (seconds == null) {
            return;
        }
        metrics.incEcocashCharge("decline_held");
        log.info("[ecocash] charge refused: order {} {} was declined by EcoCash (paymentReference={}); hold {}s more",
                orderType, orderRef, last.getPaymentReference(), seconds);
        throw new EcocashDeclinedException(last, declineReason(last), seconds);
    }

    /**
     * Seconds until a new EcoCash charge is accepted after {@code p}, when
     * {@code p} is an EcoCash charge EcoCash declined inside the hold; else
     * null. Only the order's LATEST EcoCash attempt holds the order — the
     * caller passes that one.
     */
    public Long declineHoldRemaining(Payment p) {
        Duration hold = ecocashProperties.getDeclineHold();
        if (p == null || hold == null || hold.isZero() || hold.isNegative()
                || p.getPaymentRail() != PaymentRail.ECOCASH
                || p.getStatus() != Payment.PaymentStatus.FAILED
                || !DECLINED_CODE.equals(p.getUpstreamErrorCode()) || p.getCompletedAt() == null) {
            return null;
        }
        Instant now = Instant.now();
        Instant until = p.getCompletedAt().plus(hold);
        if (!now.isBefore(until)) {
            return null;
        }
        return Math.max(1, (Duration.between(now, until).toMillis() + 999) / 1000);
    }

    /**
     * A new EcoCash charge refused because EcoCash just declined this order's
     * last one. Carries that attempt and EcoCash's reason, so the response can
     * tell the customer why — once.
     */
    public static class EcocashDeclinedException extends InvalidPaymentRequestException {
        private final transient Payment declined;
        private final String reason;
        private final long retryAfterSeconds;

        public EcocashDeclinedException(Payment declined, String reason, long retryAfterSeconds) {
            super(message(reason, retryAfterSeconds), 400);
            this.declined = declined;
            this.reason = reason;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        static String message(String reason, long retryAfterSeconds) {
            long minutes = Math.max(1, (retryAfterSeconds + 59) / 60);
            String said = reason != null ? "EcoCash: " + (reason.endsWith(".") ? reason : reason + ".")
                    : "EcoCash declined the payment.";
            return said + " Try again in " + minutes + (minutes == 1 ? " minute" : " minutes")
                    + ", or pay with an InnBucks code.";
        }

        public Payment declined() { return declined; }
        public String reason() { return reason; }
        public long retryAfterSeconds() { return retryAfterSeconds; }
    }

    private void requirePromptRoomFor(String msisdn) {
        int max = ecocashProperties.getMaxPromptsPerNumber();
        if (max <= 0) {
            return;
        }
        Duration window = ecocashProperties.getPromptsPerNumberWindow();
        Instant now = Instant.now();
        PaymentRecordService.RecentCharges recent =
                paymentRecordService.recentEcocashCharges(spellingsOf(msisdn), now.minus(window));
        if (recent.count() < max) {
            return;
        }
        throw promptCapRefusal(msisdn, recent, now);
    }

    /** The cap re-checked at the insert, or null when the cap is off. */
    private PaymentRecordService.PromptCap promptCap(String msisdn) {
        int max = ecocashProperties.getMaxPromptsPerNumber();
        if (max <= 0) {
            return null;
        }
        return new PaymentRecordService.PromptCap(java.util.List.of(PaymentRail.ECOCASH), spellingsOf(msisdn),
                Instant.now().minus(ecocashProperties.getPromptsPerNumberWindow()), max);
    }

    private InvalidPaymentRequestException promptCapRefusal(String msisdn,
                                                            PaymentRecordService.RecentCharges recent, Instant now) {
        int max = ecocashProperties.getMaxPromptsPerNumber();
        Duration window = ecocashProperties.getPromptsPerNumberWindow();
        Instant frees = recent.oldest() == null ? now.plus(window) : recent.oldest().plus(window);
        long minutes = Math.max(1, (Duration.between(now, frees).toSeconds() + 59) / 60);
        metrics.incEcocashCharge("number_limited");
        log.warn("[ecocash] charge refused: {} prompts to {} in the last {} (max {})",
                recent.count(), MsisdnMasking.mask(msisdn), window, max);
        return new InvalidPaymentRequestException(
                "Too many EcoCash payment requests to this number. Try again in " + minutes
                        + (minutes == 1 ? " minute" : " minutes") + ", or pay with an InnBucks code.", 429);
    }

    /**
     * The spellings a Zimbabwean number can be stored under ({@code +263…},
     * {@code 263…}, {@code 0…}, the bare 9 digits), always including the value
     * as given. EcoCash is Zimbabwe only (the charge sends countryCode ZW).
     */
    static Set<String> spellingsOf(String msisdn) {
        Set<String> spellings = new LinkedHashSet<>();
        String trimmed = msisdn.trim();
        spellings.add(trimmed);
        String digits = trimmed.replaceAll("\\D", "");
        String subscriber = null;
        if (digits.length() == 12 && digits.startsWith("263")) {
            subscriber = digits.substring(3);
        } else if (digits.length() == 10 && digits.startsWith("0")) {
            subscriber = digits.substring(1);
        } else if (digits.length() == 9) {
            subscriber = digits;
        }
        if (subscriber != null) {
            spellings.add("+263" + subscriber);
            spellings.add("263" + subscriber);
            spellings.add("0" + subscriber);
            spellings.add(subscriber);
        }
        return spellings;
    }

    /** Outcome of a Query pass / instant check on an open EIP charge. */
    public enum EcocashCheckOutcome { PAID, EXPIRED, PENDING }

    /**
     * Resolve an open EIP charge by querying the gateway — THE resolver for
     * this rail, shared by the reconciler poll, the customer-triggered
     * instant check (replay POST) and the notify-webhook trigger, so the
     * money rules cannot drift between the three paths.
     */
    public EcocashCheckOutcome resolveOpenCharge(Payment p) {
        if (p.getStatus() != Payment.PaymentStatus.TOKEN_ISSUED
                || p.getEcocashClientCorrelator() == null
                || p.getEcocashClientCorrelator().isBlank()) {
            return EcocashCheckOutcome.PENDING;
        }

        EcocashChargeStatus status;
        try {
            status = ecocashClient.query(p.getCustomerMsisdn(), p.getEcocashClientCorrelator());
        } catch (RuntimeException e) {
            metrics.incEcocashResolution("error");
            log.warn("[ecocash] query unavailable paymentReference={} cause={}",
                    p.getPaymentReference(), e.getMessage());
            return EcocashCheckOutcome.PENDING;
        }

        switch (status.outcome()) {
            case COMPLETED -> {
                return onPaidRead(p, status);
            }
            case FAILED -> {
                // The subscriber rejected the prompt — the positive "no money
                // moved" answer. Terminal FAILED frees the slot for a retry.
                // EcoCash's own reason ("You have insufficient funds …") is
                // what the customer is shown, so it is kept when sent.
                paymentRecordService.markFailed(p.getId(), DECLINED_CODE,
                        status.responseMessage() != null ? status.responseMessage() : DECLINED_WITHOUT_REASON);
                metrics.incEcocashResolution("failed");
                log.info("[ecocash] charge failed upstream paymentReference={} — slot freed",
                        p.getPaymentReference());
                return EcocashCheckOutcome.EXPIRED;
            }
            case PENDING -> {
                // Upstream POSITIVELY reports unapproved — no money can be in
                // flight at the moment of this read. Past our deadline +
                // grace the prompt itself is long dead: expire locally, the
                // code rail's "still New" rule.
                Instant deadline = promptDeadline(p);
                if (Instant.now().isAfter(deadline)) {
                    paymentRecordService.markExpired(p.getId(),
                            "Prompt deadline passed and EcoCash still reports "
                                    + status.rawStatus() + " — closing unpaid");
                    metrics.incEcocashResolution("expired");
                    return EcocashCheckOutcome.EXPIRED;
                }
                metrics.incEcocashResolution("still_pending");
                return EcocashCheckOutcome.PENDING;
            }
            case NOT_FOUND -> {
                // Normal for a beat after issuing; later it is the
                // crash-before-call signature. Past the deadline + grace it
                // is the positive "no charge exists" answer — free the slot.
                Instant deadline = promptDeadline(p);
                if (Instant.now().isAfter(deadline)) {
                    paymentRecordService.markExpired(p.getId(),
                            "Prompt deadline passed and EcoCash reports no such transaction — "
                                    + "no charge was ever created; closing unpaid");
                    metrics.incEcocashResolution("expired");
                    return EcocashCheckOutcome.EXPIRED;
                }
                metrics.incEcocashResolution("not_found_pending");
                return EcocashCheckOutcome.PENDING;
            }
            case UNKNOWN -> {
                if (status.unqueryable()) {
                    return onUnqueryable(p);
                }
                // NEVER guess. The customer may have paid; expiring would
                // free the slot and invite a double charge. The row stays put
                // and the metric drips — sustained unknowns are an operator
                // page.
                metrics.incEcocashResolution("unknown");
                log.warn("[ecocash] status unresolvable paymentReference={} raw='{}' — leaving row",
                        p.getPaymentReference(), status.rawStatus());
                return EcocashCheckOutcome.PENDING;
            }
        }
        return EcocashCheckOutcome.PENDING;
    }

    /**
     * A row the client refuses to query: its stored phone number (or
     * correlator) is not one we may splice into the Query's path. No answer
     * from EcoCash can ever come for it, so left TOKEN_ISSUED it would hold
     * the order's ONE payment slot, and a turn of every poll pass, for ever.
     *
     * <p>It is NOT closed: the charge was sent with that same value and no
     * shape check, so EcoCash may have prompted the phone and taken the money.
     * Past the prompt's deadline + grace (when no approval can still be in
     * flight on a live prompt) it is parked IN_DOUBT for an operator, who looks
     * the charge up in EcoCash's merchant records by its correlator and closes
     * it or confirms the order. Before the deadline it waits. New rows cannot
     * get here: a charge sends and stores the canonical {@code +263…} number
     * ({@link #payerMsisdn}); this is for rows written before that rule.
     */
    private EcocashCheckOutcome onUnqueryable(Payment p) {
        if (!Instant.now().isAfter(promptDeadline(p))) {
            metrics.incEcocashResolution("unqueryable");
            return EcocashCheckOutcome.PENDING;
        }
        log.error("[ecocash] UNQUERYABLE CHARGE parked IN_DOUBT for an operator paymentReference={} "
                        + "clientCorrelator={} orderType={} orderRef={} — look it up in EcoCash's records",
                p.getPaymentReference(), p.getEcocashClientCorrelator(), p.getOrderType(), p.getOrderRef());
        paymentRecordService.markInDoubt(p.getId(),
                "EcoCash cannot be asked about this charge: the stored phone number or correlator is not one "
                        + "we may send on a status query. The charge was sent with it, so EcoCash may have "
                        + "taken the money. Operator: look the charge up in EcoCash's records by clientCorrelator "
                        + p.getEcocashClientCorrelator() + ", then confirm the order or close the payment.");
        metrics.incEcocashResolution("unqueryable_parked");
        return EcocashCheckOutcome.PENDING;
    }

    /** The prompt's last instant an approval can still confirm: the deadline plus the grace. */
    private Instant promptDeadline(Payment p) {
        return (p.getCodeExpiresAt() == null
                ? p.getCreatedAt().plus(ecocashProperties.getChargeTtl())
                : p.getCodeExpiresAt())
                .plus(PROMPT_EXPIRY_GRACE);
    }

    /**
     * A COMPLETED read. The Query is repeatable (unlike ZimSwitch's one-shot
     * status), so the code rail's confirm-then-mark order applies; the echo
     * guard still runs first — a mismatched amount/currency parks IN_DOUBT
     * for an operator, never a confirm.
     */
    private EcocashCheckOutcome onPaidRead(Payment p, EcocashChargeStatus status) {
        String reference = status.ecocashReference() != null
                ? status.ecocashReference() : p.getEcocashReference();
        String mismatch = echoMismatch(p, status);
        if (mismatch != null) {
            metrics.incEcocashResolution("echo_mismatch");
            log.error("[ecocash] COMPLETED READ WITH ECHO MISMATCH — parking IN_DOUBT for operator "
                            + "paymentReference={} clientCorrelator={} ecocashReference={} {}",
                    p.getPaymentReference(), p.getEcocashClientCorrelator(), reference, mismatch);
            paymentRecordService.markInDoubt(p.getId(),
                    "EcoCash reports COMPLETED but the echo does not match the ledger (" + mismatch
                            + ") — EcoCash ref " + reference
                            + ". Operator must reconcile against EcoCash records before any confirm/refund.");
            return EcocashCheckOutcome.PENDING;
        }

        paymentRecordService.recordEcocashReference(p.getId(), reference);

        ConfirmOutcome outcome = resolutionService.confirmOrder(p);
        if (outcome.succeeded()) {
            paymentRecordService.markSucceeded(p.getId(), reference, outcome.confirmationNumber());
            metrics.incEcocashResolution("paid");
            log.info("[ecocash] paid + order confirmed paymentReference={} ecocashReference={} confirmation={}",
                    p.getPaymentReference(), reference, outcome.confirmationNumber());
        } else {
            paymentRecordService.markCompletedUnconfirmed(p.getId(), reference,
                    "Customer approved the EcoCash charge but the order confirm failed: " + outcome.reason());
            metrics.incEcocashResolution("paid_unconfirmed");
            log.error("ECOCASH PAID BUT ORDER CONFIRM FAILED — confirm-retry will keep trying "
                            + "paymentReference={} ecocashReference={} reason={}",
                    p.getPaymentReference(), reference, outcome.reason());
        }
        return EcocashCheckOutcome.PAID;
    }

    /**
     * Echo verification on a COMPLETED read: {@code totalAmountCharged} (the
     * post-approval fact), the charge amount echo and the currency must match
     * the ledger. Null echoes pass — absent fields are not evidence of a
     * mismatch (the doc's samples null out plenty), and the status itself
     * carried the outcome.
     */
    private static String echoMismatch(Payment p, EcocashChargeStatus status) {
        if (status.totalAmountCharged() != null && p.getAmount() != null
                && status.totalAmountCharged().signum() != 0
                && status.totalAmountCharged().compareTo(p.getAmount()) != 0) {
            return "totalAmountCharged: ledger " + p.getAmount() + " vs echo " + status.totalAmountCharged();
        }
        if (status.amountEcho() != null && p.getAmount() != null
                && status.amountEcho().compareTo(p.getAmount()) != 0) {
            return "amount: ledger " + p.getAmount() + " vs echo " + status.amountEcho();
        }
        if (status.currencyEcho() != null && p.getCurrency() != null
                && !status.currencyEcho().equalsIgnoreCase(p.getCurrency())) {
            return "currency: ledger " + p.getCurrency() + " vs echo " + status.currencyEcho();
        }
        return null;
    }

    /**
     * Numeric correlator, unique per charge: epoch millis + 6 random digits.
     * The doc's samples are numeric timestamp strings, so a numeric shape is
     * the conservative choice; uniqueness is belt-and-braces enforced by the
     * partial unique index on the column and by EcoCash's own duplicate
     * rejection.
     */
    private static String mintCorrelator() {
        return System.currentTimeMillis() + String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private static UUID asUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
