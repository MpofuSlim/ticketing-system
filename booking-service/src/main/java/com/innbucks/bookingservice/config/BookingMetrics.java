package com.innbucks.bookingservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import com.innbucks.bookingservice.entity.Booking;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Counters for the booking stock paths, exported at {@code /actuator/prometheus}.
 * Every series is registered at 0 when the service starts: Prometheus'
 * {@code increase()} cannot see a series' first sample, so a counter that
 * first appears already at 1 never fires the alert written for it.
 *
 * <ul>
 *   <li>{@code booking.claim.retry{outcome}} — a claim transaction (the
 *       {@code POST /bookings} write) that failed with a deadlock or
 *       serialization failure and was run once more. {@code succeeded}: the
 *       retry booked. {@code failed}: it hit the same failure again and the
 *       caller got a 503. {@code refused}: the retry ran and was refused for
 *       any other reason, which the caller sees exactly as they would have
 *       without the deadlock: sold out, say, or a reference clash that ran out
 *       of collision retries (the 503 TRY_AGAIN counted on
 *       {@code booking.claim.reference_collision}). So {@code failed} alone
 *       means a second deadlock, and not every 503 is a {@code failed}. Expected to
 *       stay at 0 now that every path locks stock in one order. A clash of a
 *       generated reference is not counted here (see the next one), so this
 *       still reads as lock contention alone.</li>
 *   <li>{@code booking.claim.reference_collision{reference}} — a claim
 *       transaction rolled back because a reference it generated was already
 *       stored (a unique violation), and was run again with fresh references,
 *       up to three times before a 503. Counts every clash, the one that
 *       exhausts the retries included. {@code ticket}: a ticket number — at 50
 *       random bits a day this should never move, so it firing means the
 *       generator regressed; alert {@code TicketNumberCollision}.
 *       {@code confirmation}: a confirmation number (24 bits a day) — expected
 *       now and then on a big on-sale day, and retried.</li>
 *   <li>{@code booking.expiry.skipped} — a lapsed hold the expiry sweep tried
 *       to cancel and could not (its transaction failed and rolled back). The
 *       sweep moves on and the next run tries again; alert
 *       {@code ExpirySkipping}. A hold skipped because another request held
 *       its row is not counted.</li>
 *   <li>{@code booking.hold.extension_refused{reason}} — an extend-hold that
 *       was refused (409, so payment-service mints nothing) because the hold
 *       it asked for was too long. {@code max_total}: past
 *       {@code app.booking.max-total-hold} from the booking's creation, the
 *       cap that stops a hold being renewed for ever without paying.
 *       {@code max_per_call}: more than {@code app.booking.max-hold-extension}
 *       from now, above every rail's instrument; alert
 *       {@code HoldExtensionRefused}, because it means a rail's TTL was raised
 *       without raising this bound and that rail is now refusing payments.</li>
 *   <li>{@code booking.confirm.resurrected{reason,outcome}} — a payment
 *       confirmed a CANCELLED booking whose cancel reason allows it to come
 *       back ({@code reason}: {@code expired}, {@code customer_cancelled},
 *       {@code buyer_released}). {@code succeeded}: it is CONFIRMED again.
 *       {@code failed}: its tickets could not be re-claimed (sold out, the
 *       category deleted, or seat-service unreachable), so the buyer has paid
 *       with no ticket for now; payment-service retries every minute. Alert
 *       {@code ResurrectFailed}.</li>
 *   <li>{@code booking.ticket_check{outcome}} — the partner yes/no ticket check
 *       ({@code POST /bookings/ticket-check}). {@code held} / {@code not_held}:
 *       answered. {@code invalid}: the key was right but the phone or event id
 *       was not. {@code rejected}: a missing or wrong key; a steady stream of
 *       these is someone guessing the key.</li>
 *   <li>{@code booking.box_office.agent_sale{outcome}} — a sales agent's box
 *       office sale (V36). {@code sold_cash} / {@code sold_online}: sold.
 *       {@code not_a_sales_agent}: event-service said the account may not
 *       sell for the event (a removed agent still trying, or someone who
 *       never was one). {@code promo_code_refused}: the agent sent a promo
 *       code. {@code cap_reached}: past the agent's ticket cap.
 *       {@code unavailable}: event-service could not be asked, so the sale was
 *       refused with a 503; a steady rise is an outage costing agents' sales.</li>
 * </ul>
 */
@Component
public class BookingMetrics {

    public static final String REFERENCE_COLLISION = "booking.claim.reference_collision";
    public static final String CLAIM_RETRY = "booking.claim.retry";
    public static final String EXPIRY_SKIPPED = "booking.expiry.skipped";
    /**
     * Holds the expiry sweep cancelled because nobody paid (TIC-185), and the
     * places they gave back. A rise is bots holding stock with made-up phone
     * numbers (alert {@code UnpaidHoldsLapsing}).
     */
    public static final String EXPIRY_EXPIRED = "booking.expiry.expired";
    public static final String EXPIRY_PLACES_RELEASED = "booking.expiry.places_released";
    public static final String HOLD_EXTENSION_REFUSED = "booking.hold.extension_refused";
    /**
     * Hold extensions allowed WITHOUT checking the event's sales window,
     * because event-service could not answer (they fail open). A steady rise is
     * an event-service outage during which the sales end is not enforced at
     * payment start.
     */
    public static final String HOLD_SALES_WINDOW_UNCHECKED = "booking.hold.sales_window_unchecked";
    public static final String CONFIRM_RESURRECTED = "booking.confirm.resurrected";
    public static final String TICKET_CHECK = "booking.ticket_check";
    public static final String UNPAID_PER_NUMBER_REFUSED = "booking.create.unpaid_per_number_refused";
    public static final String EVENT_REFUSED = "booking.create.event_refused";
    public static final String AGENT_SALE = "booking.box_office.agent_sale";
    public static final String TICKET_LIMIT_REFUSED = "booking.create.ticket_limit_refused";

    /** Why a booking past an event's per-buyer limit was refused (TIC-53); the {@code reason} tag. */
    public enum TicketLimitRefusal {
        LIMIT("limit"),
        OPEN_BOOKING("open_booking");

        private final String tag;

        TicketLimitRefusal(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /** What happened to a sales agent's sale; the {@code outcome} tag of {@link #AGENT_SALE}. */
    public enum AgentSaleOutcome {
        SOLD_CASH, SOLD_ONLINE, NOT_A_SALES_AGENT, PROMO_CODE_REFUSED, CAP_REACHED, UNAVAILABLE;

        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Map<AgentSaleOutcome, Counter> agentSales = new EnumMap<>(AgentSaleOutcome.class);

    /** Which generated reference clashed; the {@code reference} tag of {@link #REFERENCE_COLLISION}. */
    public enum ReferenceKind {
        TICKET, CONFIRMATION;

        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Map<ReferenceKind, Counter> referenceCollisions = new EnumMap<>(ReferenceKind.class);

    public enum ClaimRetryOutcome {
        SUCCEEDED, FAILED, REFUSED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Why a hold extension was refused. MAX_TOTAL / MAX_PER_CALL: the caps.
     * SALES_CLOSED / EVENT_ENDED: the event can no longer be sold (event-service
     * V22), so no payment may start; a buyer reaching checkout too late, not a
     * fault.
     */
    public enum HoldExtensionRefusal {
        MAX_TOTAL, MAX_PER_CALL, SALES_CLOSED, EVENT_ENDED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum ResurrectOutcome {
        SUCCEEDED, FAILED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Why a new booking was refused for its EVENT (the sales window, V15).
     * {@code UNAVAILABLE} is event-service not answering: a steady rise is an
     * outage costing sales, not buyers doing anything wrong.
     */
    public enum EventRefusal {
        NOT_FOUND, NOT_STARTED, SALES_CLOSED, SALES_PAUSED, ENDED, NOT_ON_SALE, UNAVAILABLE;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum TicketCheckOutcome {
        HELD, NOT_HELD, INVALID, REJECTED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Map<TicketCheckOutcome, Counter> ticketChecks = new EnumMap<>(TicketCheckOutcome.class);
    private final Map<EventRefusal, Counter> eventRefusals = new EnumMap<>(EventRefusal.class);
    private final Map<ClaimRetryOutcome, Counter> claimRetries = new EnumMap<>(ClaimRetryOutcome.class);
    private final Counter expirySkipped;
    private final Counter expiryExpired;
    private final Counter expiryPlacesReleased;
    private final Counter holdSalesWindowUnchecked;
    private final Counter unpaidPerNumberRefused;
    private final Map<TicketLimitRefusal, Counter> ticketLimitRefusals = new EnumMap<>(TicketLimitRefusal.class);
    private final Map<HoldExtensionRefusal, Counter> holdExtensionRefusals = new EnumMap<>(HoldExtensionRefusal.class);
    private final Map<Booking.CancelReason, Map<ResurrectOutcome, Counter>> resurrections =
            new EnumMap<>(Booking.CancelReason.class);

    public BookingMetrics(MeterRegistry registry) {
        for (ReferenceKind kind : ReferenceKind.values()) {
            referenceCollisions.put(kind, Counter.builder(REFERENCE_COLLISION)
                    .description("Claim attempts rolled back because a generated reference was already stored")
                    .tag("reference", kind.tag())
                    .register(registry));
        }
        for (ClaimRetryOutcome outcome : ClaimRetryOutcome.values()) {
            claimRetries.put(outcome, Counter.builder(CLAIM_RETRY)
                    .description("Claim transactions retried after a deadlock or serialization failure")
                    .tag("outcome", outcome.tag())
                    .register(registry));
        }
        this.expirySkipped = Counter.builder(EXPIRY_SKIPPED)
                .description("Lapsed holds the expiry sweep failed to cancel and skipped")
                .register(registry);
        this.expiryExpired = Counter.builder(EXPIRY_EXPIRED)
                .description("Unpaid holds the expiry sweep cancelled")
                .register(registry);
        this.expiryPlacesReleased = Counter.builder(EXPIRY_PLACES_RELEASED)
                .description("Places given back by unpaid holds the expiry sweep cancelled")
                .register(registry);
        this.holdSalesWindowUnchecked = Counter.builder(HOLD_SALES_WINDOW_UNCHECKED)
                .description("Hold extensions allowed because event-service could not say whether sales are open")
                .register(registry);
        for (HoldExtensionRefusal reason : HoldExtensionRefusal.values()) {
            holdExtensionRefusals.put(reason, Counter.builder(HOLD_EXTENSION_REFUSED)
                    .description("Hold extensions refused: the requested hold was past a cap, or the event's sales closed")
                    .tag("reason", reason.tag())
                    .register(registry));
        }
        // Only the reasons a resurrection can be attempted for: a series that
        // can never move would only be noise on the dashboard.
        for (Booking.CancelReason reason : Booking.CancelReason.values()) {
            if (!reason.resurrectable()) {
                continue;
            }
            Map<ResurrectOutcome, Counter> byOutcome = new EnumMap<>(ResurrectOutcome.class);
            for (ResurrectOutcome outcome : ResurrectOutcome.values()) {
                byOutcome.put(outcome, Counter.builder(CONFIRM_RESURRECTED)
                        .description("Cancelled bookings a late payment tried to bring back")
                        .tag("reason", reason.name().toLowerCase(Locale.ROOT))
                        .tag("outcome", outcome.tag())
                        .register(registry));
            }
            resurrections.put(reason, byOutcome);
        }
        this.unpaidPerNumberRefused = Counter.builder(UNPAID_PER_NUMBER_REFUSED)
                .description("New bookings refused because the phone already had too many unpaid ones")
                .register(registry);
        for (EventRefusal reason : EventRefusal.values()) {
            eventRefusals.put(reason, Counter.builder(EVENT_REFUSED)
                    .description("New bookings refused because the event could not be sold right now")
                    .tag("reason", reason.tag())
                    .register(registry));
        }
        for (TicketCheckOutcome outcome : TicketCheckOutcome.values()) {
            ticketChecks.put(outcome, Counter.builder(TICKET_CHECK)
                    .description("Partner ticket checks, by outcome")
                    .tag("outcome", outcome.tag())
                    .register(registry));
        }
        for (TicketLimitRefusal reason : TicketLimitRefusal.values()) {
            ticketLimitRefusals.put(reason, Counter.builder(TICKET_LIMIT_REFUSED)
                    .description("New bookings refused by an event's per-buyer ticket limit (TIC-53)")
                    .tag("reason", reason.tag())
                    .register(registry));
        }
        for (AgentSaleOutcome outcome : AgentSaleOutcome.values()) {
            agentSales.put(outcome, Counter.builder(AGENT_SALE)
                    .description("Sales agents' box office sales, by outcome")
                    .tag("outcome", outcome.tag())
                    .register(registry));
        }
    }

    public void agentSale(AgentSaleOutcome outcome) {
        agentSales.get(outcome).increment();
    }

    public void ticketCheck(TicketCheckOutcome outcome) {
        ticketChecks.get(outcome).increment();
    }

    public void eventRefused(EventRefusal reason) {
        eventRefusals.get(reason).increment();
    }

    public void ticketLimitRefused(TicketLimitRefusal reason) {
        ticketLimitRefusals.get(reason).increment();
    }

    public void unpaidPerNumberRefused() {
        unpaidPerNumberRefused.increment();
    }

    public void referenceCollision(ReferenceKind kind) {
        referenceCollisions.get(kind).increment();
    }

    public void claimRetry(ClaimRetryOutcome outcome) {
        claimRetries.get(outcome).increment();
    }

    public void expirySkipped() {
        expirySkipped.increment();
    }

    /** One unpaid hold cancelled by the expiry sweep, giving back {@code places}. */
    public void holdExpired(int places) {
        expiryExpired.increment();
        expiryPlacesReleased.increment(Math.max(0, places));
    }

    public void holdExtensionRefused(HoldExtensionRefusal reason) {
        holdExtensionRefusals.get(reason).increment();
    }

    public void holdSalesWindowUnchecked() {
        holdSalesWindowUnchecked.increment();
    }

    /** {@code reason} must be resurrectable; anything else is ignored, never thrown. */
    public void resurrected(Booking.CancelReason reason, ResurrectOutcome outcome) {
        Map<ResurrectOutcome, Counter> byOutcome = resurrections.get(reason);
        if (byOutcome != null) {
            byOutcome.get(outcome).increment();
        }
    }
}
