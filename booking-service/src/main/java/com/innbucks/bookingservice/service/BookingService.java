package com.innbucks.bookingservice.service;

import com.innbucks.common.ticket.TicketNumbers;

import com.innbucks.bookingservice.cache.EventLookupCache;
import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.config.BookingMetrics;
import com.innbucks.bookingservice.dto.*;
import com.innbucks.bookingservice.entity.*;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.exception.BookingConflictException;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.util.MsisdnMasking;
import com.innbucks.bookingservice.util.PaymentMethods;
import com.innbucks.bookingservice.repository.*;
import com.innbucks.bookingservice.numbering.TicketNumberAssigner;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
public class BookingService {

    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final CategoryInventoryRepository categoryInventoryRepository;
    // Built here from the inventory repository, not injected, so the many
    // hand-built test instances keep their constructor (same reason as the
    // event-lookup cache's setter below).
    private final StockLedger stockLedger;
    private final SeatServiceClient seatServiceClient;
    private final ApplicationEventPublisher eventPublisher;
    private final QrCodeGenerator qrCodeGenerator;
    // ObjectProvider so unit tests that build the service with `new` and pass
    // null for the event client still work.
    private final ObjectProvider<EventServiceClient> eventClientProvider;
    private volatile EventLookupCache eventLookupCache;
    private volatile BookingMetrics metrics;
    // Ticket and confirmation numbers. A working default, replaced by the
    // Spring bean through its setter, so hand-built test instances keep their
    // constructor and still mint real (SecureRandom) references.
    private volatile BookingReferences references = new BookingReferences();
    private final TransactionTemplate txTemplate;
    // Read-only twin for the list reads (see loadWithItems): the bookings and
    // their LAZY items are read inside it; mapping (QR rendering) and any
    // remote call run after it has closed.
    private final TransactionTemplate readTx;

    // Fuzz tolerance for split-payment math: pointsToUse / redeemRate +
    // cashAmount must equal totalAmount within $0.01.
    private static final BigDecimal SPLIT_TOLERANCE = new BigDecimal("0.01");

    // A generated reference that clashed with one already stored (23505 on
    // one of these two UNIQUE constraints, V1) rolled the whole attempt back,
    // stock claim included, so the claim runs again with FRESH references.
    // Bounded: at 50 bits a ticket clash is not expected to happen at all,
    // and a confirmation clash four times in a row for one booking is
    // (bookings that day / 16.7M)^4. Any other 23505 is not a clash of ours.
    static final String TICKET_NUMBER_CONSTRAINT = "uk_booking_items_ticket_number";
    static final String CONFIRMATION_NUMBER_CONSTRAINT = "uk_bookings_confirmation_number";
    static final int MAX_COLLISION_RETRIES = 3;
    private static final String UNIQUE_VIOLATION = "23505";
    // Postgres' own wording; Hibernate's PostgreSQLDialect parses the same template.
    private static final String UNIQUE_CONSTRAINT_TEMPLATE = "violates unique constraint \"";

    // A deadlock (40P01) or serialization failure (40001) in the claim
    // transaction rolled the whole attempt back, so running it again from the
    // same resolved inputs is safe. Postgres picks one of the waiters as the
    // victim; the survivor has committed by the time the victim retries.
    private static final Set<String> RETRYABLE_SQL_STATES = Set.of("40P01", "40001");

    /** {@code data.errorCode} of the 503 a claim answers when its retry fails the same way. */
    public static final String TRY_AGAIN = "TRY_AGAIN";

    /** {@code data.errorCode} of the 409 a cancel answers while a payment may still land. */
    public static final String PAYMENT_IN_PROGRESS = "PAYMENT_IN_PROGRESS";

    /** The cancel refusal's message; also the Swagger example's. */
    public static final String PAYMENT_IN_PROGRESS_MESSAGE = "A payment for this booking is still open. "
            + "If you don't complete it, the booking is released automatically.";

    /**
     * Confirm's refusal for a booking it cannot confirm: cancelled for good
     * (an admin reversal, or before V25), or cancelled and not resurrectable
     * right now (sold out, category deleted). payment-service reads any 409
     * as "keep the payment and retry", so every one of them is this body.
     */
    static final String NOT_CONFIRMABLE_MESSAGE =
            "Only pending bookings can be confirmed — this one isn't in that state.";

    // Flat per-booking seat ceiling, applied identically to every customer.
    // This replaced a per-tier ladder (tier 2 -> 10, 3 -> 15, 4 -> 20, anything
    // else -> 0, i.e. a hard block); the tier ladder is gone, so everyone now
    // gets what the top rung used to get. The cap itself is NOT a tier check —
    // it's the inventory-abuse guard that stops one request reserving a whole
    // venue, and CreateBookingRequestDTO.seats carries no @Size, so deleting it
    // outright would leave booking unbounded.
    @org.springframework.beans.factory.annotation.Value("${app.booking.max-seats-per-booking:20}")
    private int maxSeatsPerBooking = 20;

    // Per-number cap on unpaid bookings. POST /bookings takes any phone a
    // caller types, and a booking is what POST /payments sends an EcoCash PIN
    // prompt for (and, after a payment attempt, what its expiry notice goes
    // to). Without this, one caller could aim a stream of bookings at
    // someone else's number. A paid booking never counts, so a real buyer is
    // never stopped by their own purchases. Zero or less switches it off.
    @org.springframework.beans.factory.annotation.Value("${app.booking.unpaid-per-number.max:5}")
    private int maxUnpaidPerNumber = 5;

    private Duration unpaidPerNumberWindow = Duration.ofMinutes(15);

    public static final String TOO_MANY_UNPAID_BOOKINGS = "TOO_MANY_UNPAID_BOOKINGS";
    static final String TOO_MANY_UNPAID_BOOKINGS_MESSAGE =
            "This phone number has too many unpaid bookings. Pay for one of them, or try again later.";

    // How long a PENDING booking holds its seats before the expiration
    // scheduler auto-cancels it. Java-side default of 5 means unit tests that
    // construct BookingService with `new` (no Spring) get a sensible value;
    // Spring overrides via @Value at runtime.
    @org.springframework.beans.factory.annotation.Value("${app.booking.hold-ttl-minutes:5}")
    private long holdTtlMinutes = 5;

    // The absolute hold cap (D26): extend-hold refuses a hold that would run
    // past created_at + this, so no payment instrument is minted for it.
    // Without it a client re-minting codes could hold tickets for ever
    // without paying. Refused, never clamped: a hold clamped short under a
    // live instrument is a payment that lands with no ticket. Set through
    // setMaxTotalHold below.
    private Duration maxTotalHold = Duration.ofMinutes(60);

    // Per-call sanity bound on extend-hold: a hold more than this far from
    // NOW is refused. It sits above the longest rail (card, 33 min), so with
    // the configured rails it never fires; when it does, a rail's TTL was
    // raised without raising this (alert HoldExtensionRefused). Set through
    // setMaxHoldExtension below.
    private Duration maxHoldExtension = Duration.ofMinutes(45);

    // Shared secret passed to event-service on the internal
    // PATCH /events/{id}/availability/release call and the internal event
    // lookup. Same value as INTERNAL_API_TOKEN on the event-service end of
    // the wire.
    @org.springframework.beans.factory.annotation.Value("${innbucks.internal-api-token:}")
    private String eventInternalToken;

    // The cell's currency (USD on the ZW cell): every booking that does not
    // ask for ZWG is in it, and a row made before V50 (no currency stored) is
    // read as it.
    @org.springframework.beans.factory.annotation.Value("${innbucks.currency:USD}")
    private String cellCurrency = "USD";

    // Selling in ZWG (TIC-180); absent in hand-built tests, where ZWG is not
    // offered (a ZWG booking is 409 CURRENCY_NOT_OFFERED).
    private volatile com.innbucks.bookingservice.zwg.ZwgCheckout zwgCheckout;

    /** Selling in ZWG (TIC-180). Absent in hand-built tests: ZWG is then never offered. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setZwgCheckout(com.innbucks.bookingservice.zwg.ZwgCheckout zwgCheckout) {
        this.zwgCheckout = zwgCheckout;
    }

    /** The cell's currency, upper case. */
    String cellCurrency() {
        return cellCurrency == null || cellCurrency.isBlank() ? "USD"
                : cellCurrency.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * The currency a request asks for: blank = the cell's; anything else is
     * what bean validation let through (USD or ZWG, any case). USD is the
     * cell's currency.
     */
    private String requestedCurrency(String raw) {
        if (raw == null || raw.isBlank()) {
            return cellCurrency();
        }
        String code = raw.trim().toUpperCase(Locale.ROOT);
        return com.innbucks.bookingservice.zwg.ZwgPrices.ZWG.equals(code) ? code : cellCurrency();
    }

    /** Promo codes (V27); see {@link #setPromoCodeRepository}. */
    private PromoCodeRepository promoCodeRepository;

    public BookingService(BookingRepository bookingRepository,
                          BookingItemRepository bookingItemRepository,
                          CategoryInventoryRepository categoryInventoryRepository,
                          SeatServiceClient seatServiceClient,
                          ApplicationEventPublisher eventPublisher,
                          QrCodeGenerator qrCodeGenerator,
                          ObjectProvider<EventServiceClient> eventClientProvider,
                          PlatformTransactionManager transactionManager) {
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.categoryInventoryRepository = categoryInventoryRepository;
        this.stockLedger = new StockLedger(categoryInventoryRepository);
        this.seatServiceClient = seatServiceClient;
        this.eventPublisher = eventPublisher;
        this.qrCodeGenerator = qrCodeGenerator;
        this.eventClientProvider = eventClientProvider;
        // Programmatic transaction wrapping ONLY the booking writes (see
        // createBooking -> persistBooking). Mirrors the TransactionTemplate
        // pattern in loyalty-service ShopService / user-service AuditService.
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    public BookingResponseDTO createBooking(
            String userEmail,
            String phoneNumber,
            CreateBookingRequestDTO request
    ) {
        return createBooking(userEmail, phoneNumber, request, null);
    }

    /**
     * {@code POST /bookings} with the buyer's admission pass
     * ({@code X-Admission-Pass}), which an event with an on-sale queue
     * requires (TIC-52); null on any other event.
     */
    public BookingResponseDTO createBooking(
            String userEmail,
            String phoneNumber,
            CreateBookingRequestDTO request,
            String admissionPass
    ) {
        return createBooking(userEmail, phoneNumber, request, null, true, admissionPass);
    }

    /**
     * A box office sale's booking (V35, V36): created exactly like an online
     * one, stamped at insert with its {@code seller}, and answered as the
     * seller sees it (never with the buyer's {@code viewToken}).
     *
     * <p>A CASH sale ({@code online} false) skips the buyer's per-number
     * unpaid limit: that limit bounds the EcoCash prompts an unpaid booking can
     * lead to, and this one is paid in cash the moment it exists
     * ({@link #confirmBoxOfficeSale}). An ONLINE sale stays PENDING until the
     * buyer pays through POST /payments, which is exactly what the limit is
     * for, so it is asked: for an agent's sale and the organizer's own alike
     * (a seller account is no reason to let one number be sent unlimited PIN
     * prompts).
     *
     * <p>A sales agent's sale is also refused (403 {@value #NOT_A_SALES_AGENT})
     * when the event's organizer, from the live sales window, is not the one
     * whose team event-service said the agent is on; and its ticket cap is
     * checked inside the claim (see {@link #requireAgentRoom}).
     */
    BookingResponseDTO createBoxOfficeBooking(String userEmail, String phoneNumber, CreateBookingRequestDTO request,
                                              BoxOfficeSeller seller, boolean online) {
        return createBooking(userEmail, phoneNumber, request, Objects.requireNonNull(seller, "seller"), online,
                null);
    }

    private BookingResponseDTO createBooking(
            String userEmail,
            String phoneNumber,
            CreateBookingRequestDTO request,
            BoxOfficeSeller seller,
            boolean askUnpaidLimit,
            String admissionPass
    ) {
        log.info("Creating booking userEmail={} eventId={} seats={}",
                userEmail, request.getEventId(), request.getSeats().size());

        if (request.getSeats().size() > maxSeatsPerBooking) {
            log.warn("Booking rejected, exceeds per-booking seat limit userEmail={} requested={} max={}",
                    userEmail, request.getSeats().size(), maxSeatsPerBooking);
            throw new BadRequestException(
                    "You may book at most " + maxSeatsPerBooking + " seats per booking.");
        }

        // ZWG (TIC-180): with the switch off (or no ZWG wiring) a ZWG booking
        // is refused before anything is read or held. USD goes on exactly as
        // before.
        String currency = requestedCurrency(request.getCurrency());
        boolean zwg = com.innbucks.bookingservice.zwg.ZwgPrices.ZWG.equals(currency)
                && !com.innbucks.bookingservice.zwg.ZwgPrices.ZWG.equals(cellCurrency());
        com.innbucks.bookingservice.zwg.ZwgCheckout zwgSale = zwgCheckout;
        if (zwg && (zwgSale == null || !zwgSale.enabled())) {
            log.info("Booking refused, ZWG is not offered eventId={}", request.getEventId());
            throw com.innbucks.bookingservice.zwg.ZwgCheckout.usdOnly();
        }

        if (askUnpaidLimit) {
            requireUnpaidRoomFor(phoneNumber);
        }

        // === Resolution phase — NO transaction, NO DB connection held. ===
        // Every seat-service / event-service round trip below runs BEFORE the
        // write transaction opens, so a pooled DB connection is never held
        // across a blocking upstream call (that capped throughput at
        // poolSize/callDuration and drained Hikari under load).
        //
        // GA inventory model: tickets in a category are fungible — we work in
        // quantities per category, not specific seats. Capacity is enforced by
        // an atomic per-category counter in persistBooking, NOT by picking a
        // synthetic seat row (which caused the hot-event 409 storm where
        // concurrent bookers randomly collided on the same seat UUIDs even
        // when capacity remained).

        // Defence in depth — the controller resolves this (body, else JWT
        // name) and 400s when neither exists. A caller reaching the service
        // directly without one is a wiring bug, not a booking.
        String customerName = request.getCustomerName() == null ? null : request.getCustomerName().trim();
        if (customerName == null || customerName.isEmpty()) {
            throw new BadRequestException("Please provide your full name.");
        }

        // May this event be sold right now? Asked live of event-service before
        // anything is looked up or held: published, not rejected, past its
        // sales start, not over. Fails CLOSED: no answer is a retryable 503,
        // never a sale. Its answer also names the organizer stamped on the
        // booking, so every new booking now carries one.
        EventSalesWindowDTO salesWindow = requireOnSale(request.getEventId());
        // A sales agent sells only for the organizer whose team they are on:
        // event-service checks that too, and this keeps the two answers from
        // ever disagreeing about whose sale it is.
        if (seller != null && seller.isAgent()
                && !Objects.equals(seller.organizerUuid(), salesWindow.getTenantUserUuid())) {
            log.warn("Agent sale refused, the agent's organizer is not the event's eventId={} agentId={}",
                    request.getEventId(), seller.agentId());
            throw notASalesAgent();
        }
        // A ZWG booking needs an event that sells in ZWG (event-service V36):
        // refused here, before the queue pass is read or anything is held.
        if (zwg && salesWindow.getZwgPricing() == null) {
            log.info("Booking refused, the event sells in USD only eventId={}", request.getEventId());
            throw com.innbucks.bookingservice.zwg.ZwgCheckout.usdOnly();
        }
        // An event with an on-sale queue (TIC-52) sells online only to a buyer
        // the queue let through: the pass must be for this event and this
        // phone. The box office and sales agents never queue.
        if (seller == null && salesWindow.getQueueAdmitPerMinute() != null) {
            com.innbucks.bookingservice.queue.QueueService queue = queueService;
            if (queue == null) {
                throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, TRY_AGAIN, EVENT_UNCHECKED_MESSAGE,
                        Map.of());
            }
            queue.requirePass(request.getEventId(), phoneNumber, admissionPass);
        }
        // The event's terms and booking questions, from the same live answer
        // (event-service V16): refused before anything is looked up or held.
        com.innbucks.bookingservice.answers.BookingAnswers.Checked checked =
                com.innbucks.bookingservice.answers.BookingAnswers.check(salesWindow, request);

        // The event's per-buyer limit (TIC-53), for the Super app and the
        // website only: the box office and sales agents sell in person and are
        // bounded by stock and the agent's cap. A request asking for more than
        // the limit on its own is refused here; what the phone already holds is
        // counted under its lock in the claim.
        Integer buyerLimit = seller == null ? salesWindow.getMaxTicketsPerPhone() : null;

        // Collapse the per-ticket request into a quantity per category (the
        // capacity claim is per category), but ALSO keep the per-ticket order
        // — each request entry may name its own attendee, and the ticket
        // issued for entry i must carry entry i's attendee, not be reshuffled
        // by category grouping.
        //
        // The quantities are keyed in the CANONICAL lock order (StockLedger),
        // not the order the request named them: persistBooking claims in this
        // map's order, and two bookings naming [A,B] and [B,A] used to lock the
        // two counter rows in opposite orders and deadlock.
        Map<UUID, Integer> qtyByCategory = StockLedger.byCategory();
        Set<UUID> requestedCategories = new java.util.TreeSet<>(StockLedger.CATEGORY_ORDER);
        List<TicketSpec> ticketSpecs = new ArrayList<>(request.getSeats().size());
        for (int i = 0; i < request.getSeats().size(); i++) {
            CreateBookingRequestDTO.SeatItemRequest item = request.getSeats().get(i);
            requestedCategories.add(item.getCategoryId());
            ticketSpecs.add(TicketSpec.of(item, checked.forTicket(i)));
        }

        // Resolve each category's capacity + price + owning event from
        // seat-service, and validate the category belongs to the event.
        Map<UUID, CategoryLookupDTO> categoryById = new LinkedHashMap<>();
        for (UUID categoryId : requestedCategories) {
            CategoryLookupDTO category = lookupCategory(categoryId);
            if (!request.getEventId().equals(category.getEventId())) {
                log.warn("Booking rejected, category does not belong to event userEmail={} categoryId={} requestEventId={} actualEventId={}",
                        userEmail, categoryId, request.getEventId(), category.getEventId());
                throw new BadRequestException(
                        "This ticket category does not belong to event '"
                                + request.getEventId() + "'. Please pick a category for the right event.");
            }
            categoryById.put(categoryId, category);
        }

        // How a ZWG booking is priced (TIC-180), decided with no transaction
        // open: at own prices every ticket type must have one; at the official
        // rate InnRewards is asked for it (the one remote call). The ZWG
        // amounts themselves are worked out in the claim, from the USD prices.
        com.innbucks.bookingservice.zwg.ZwgPrices zwgPrices = zwg
                ? zwgSale.resolve(salesWindow, categoryById) : null;

        // Each ticket's add-ons (V33) must be its own category's, each at most
        // once; refused before anything is held. Their limits are counted later,
        // under the stock locks.
        List<List<com.innbucks.bookingservice.dto.BookingAddOnDTO>> addOnsPerTicket =
                BookingAddOns.resolve(request.getSeats(), categoryById);
        for (int i = 0; i < ticketSpecs.size(); i++) {
            ticketSpecs.set(i, ticketSpecs.get(i).withAddOns(addOnsPerTicket.get(i)));
        }

        // Each ticket's fare (TIC-75), one its category offers; an infant on a
        // lap needs another ticket in the booking. Refused before anything is
        // held. An infant takes no place, so it is left out of the quantities
        // claimed and of the seats asked for.
        List<TicketFares.Fare> fares = TicketFares.resolve(request.getSeats(), categoryById);
        for (int i = 0; i < ticketSpecs.size(); i++) {
            TicketSpec spec = ticketSpecs.get(i).withFare(fares.get(i));
            ticketSpecs.set(i, spec);
            if (spec.takesPlace()) {
                qtyByCategory.merge(spec.categoryId(), 1, Integer::sum);
            }
        }
        if (buyerLimit != null) {
            int places = qtyByCategory.values().stream().mapToInt(Integer::intValue).sum();
            if (places > buyerLimit) {
                throw ticketLimitReached(buyerLimit, buyerLimit, BookingMetrics.TicketLimitRefusal.LIMIT,
                        request.getEventId());
            }
        }

        // An event sold on a published seating plan (TIC-40): the plan and its
        // map are read here, with no transaction open, and what the request
        // names is checked against them. Empty for an event with no plan: a
        // category booking, exactly as before.
        com.innbucks.bookingservice.seating.SeatingSale.SalePlan salePlan = null;
        if (seatingSale != null) {
            salePlan = seatingSale.forSale(request.getEventId(), placeWants(ticketSpecs),
                    categoryNames(categoryById))
                    .orElse(null);
        }

        // The total is NOT worked out here: a ticket's price can depend on how
        // many tickets a price tier has already sold, which is only exact once
        // the category's stock row is locked. persistBooking prices every
        // ticket and sums the total inside the claim.

        // The owning organizer's stable cross-service uuid, so the ticket scan
        // path can authorize the redeemer (events.tenant_user_uuid must equal
        // the scanner's JWT organizerUuid) and the organizer's reports find the
        // booking. Taken from the sales window just checked: it used to come
        // from a best-effort lookup that, with event-service down, created the
        // booking with no organizer (unscannable, missing from reports).
        UUID tenantUserUuid = salesWindow.getTenantUserUuid();

        // Answers are deleted a while after the event ends (V32); the retention
        // job re-reads the event's live end before it deletes anything.
        LocalDateTime answersPurgeAfter = checked.anyAnswers() && salesWindow.getEndDateTime() != null
                ? salesWindow.getEndDateTime().plus(answersRetention) : null;
        ClaimInputs inputs = new ClaimInputs(userEmail, customerName, phoneNumber, request.getEventId(),
                tenantUserUuid, qtyByCategory, categoryById, ticketSpecs,
                PromoCodes.normalize(request.getPromoCode()), checked.acceptedTermsVersion(), answersPurgeAfter,
                seller, salePlan, buyerLimit, zwg ? com.innbucks.bookingservice.zwg.ZwgPrices.ZWG : cellCurrency(),
                zwgPrices);

        // === Write phase — the ONLY place a DB connection is held. ===
        return claimWithRetries(inputs);
    }

    /**
     * Everything the claim transaction needs, resolved before it opens. A
     * retry starts again from here, never from the entities the failed attempt
     * built: those were saved into a rolled-back transaction, and saving the
     * same {@link Booking} a second time fails as an optimistic-lock error.
     */
    private record ClaimInputs(String userEmail, String customerName, String phoneNumber, UUID eventId,
                               UUID tenantUserUuid, Map<UUID, Integer> qtyByCategory,
                               Map<UUID, CategoryLookupDTO> categoryById, List<TicketSpec> ticketSpecs,
                               String promoCode, Integer termsVersion, LocalDateTime answersPurgeAfter,
                               BoxOfficeSeller seller,
                               com.innbucks.bookingservice.seating.SeatingSale.SalePlan salePlan,
                               Integer buyerLimit, String currency,
                               com.innbucks.bookingservice.zwg.ZwgPrices zwg) {
    }

    /**
     * Runs the claim transaction, retrying two kinds of failure that rolled
     * the whole attempt back (stock claim included), each on its own budget:
     *
     * <ul>
     *   <li><b>A deadlock or serialization failure</b> — run ONCE more. The
     *       canonical lock order should make it impossible; the retry is the
     *       backstop for a lock taken somewhere this service does not control.
     *       A second one is a 503 the caller can retry, not the 500 a deadlock
     *       used to be.</li>
     *   <li><b>A generated reference that clashed</b> with one already stored
     *       (a ticket or confirmation number, see {@link #collidedReference}) —
     *       run again up to {@value #MAX_COLLISION_RETRIES} times, counted on
     *       {@code booking.claim.reference_collision}. Exhausted, it is the same
     *       503 TRY_AGAIN. A clash used to be a 500.</li>
     * </ul>
     *
     * Neither budget spends the other. Every attempt builds a fresh booking
     * with a fresh confirmation number, hold and ticket numbers. The logs name
     * the kind of reference and the attempt, never a value: a ticket number is
     * an entry credential.
     */
    private BookingResponseDTO claimWithRetries(ClaimInputs inputs) {
        boolean deadlockRetried = false;
        int collisionRetries = 0;
        while (true) {
            try {
                BookingResponseDTO created = claimOnce(inputs);
                if (deadlockRetried) {
                    recordClaimRetry(BookingMetrics.ClaimRetryOutcome.SUCCEEDED);
                }
                return created;
            } catch (RuntimeException failure) {
                BookingMetrics.ReferenceKind collided = collidedReference(failure);
                if (collided != null) {
                    recordReferenceCollision(collided);
                    if (collisionRetries < MAX_COLLISION_RETRIES) {
                        collisionRetries++;
                        log.warn("Claim hit a {} number collision, retrying with fresh references "
                                        + "(collision retry {}/{}) eventId={}",
                                collided.tag(), collisionRetries, MAX_COLLISION_RETRIES, inputs.eventId());
                        continue;
                    }
                    if (deadlockRetried) {
                        // Not FAILED: that means a second deadlock. This 503 is the
                        // collision budget's, and reference_collision counts it.
                        recordClaimRetry(BookingMetrics.ClaimRetryOutcome.REFUSED);
                    }
                    log.warn("Claim hit a {} number collision again after {} collision retries, answering 503 "
                                    + "eventId={}",
                            collided.tag(), MAX_COLLISION_RETRIES, inputs.eventId());
                    throw tryAgain();
                }
                String sqlState = retryableSqlState(failure);
                if (sqlState == null) {
                    if (deadlockRetried) {
                        recordClaimRetry(BookingMetrics.ClaimRetryOutcome.REFUSED);
                    }
                    throw failure;
                }
                if (!deadlockRetried) {
                    deadlockRetried = true;
                    log.warn("Claim transaction failed with SQLState {}, retrying once eventId={} categories={}",
                            sqlState, inputs.eventId(), inputs.qtyByCategory().keySet());
                    continue;
                }
                recordClaimRetry(BookingMetrics.ClaimRetryOutcome.FAILED);
                log.warn("Claim retry failed with SQLState {} too, answering 503 eventId={} categories={}",
                        sqlState, inputs.eventId(), inputs.qtyByCategory().keySet());
                throw tryAgain();
            }
        }
    }

    private static ApiProblemException tryAgain() {
        return new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, TRY_AGAIN,
                "We couldn't reserve your tickets just now. Please try again.");
    }

    private BookingResponseDTO claimOnce(ClaimInputs inputs) {
        // Tickets are held for holdTtlMinutes; if no /confirm (= payment) lands
        // by then, the expiration scheduler flips the booking to CANCELLED and
        // releases the held tickets back to the category counter.
        //
        // A box office sale is stamped with its seller here, at insert (V36):
        // an agent's ticket cap counts the agent's bookings that are not
        // CANCELLED, PENDING ones included, so the row must name its agent
        // from the moment it exists.
        BoxOfficeSeller seller = inputs.seller();
        Booking booking = Booking.builder()
                .soldByUserUuid(seller == null ? null : seller.userUuid())
                .soldByName(seller == null ? null : seller.name())
                .soldByAgentId(seller == null ? null : seller.agentId())
                .agentCommissionPercent(seller == null || !seller.isAgent() ? null : seller.commissionPercent())
                .userEmail(inputs.userEmail())
                .customerName(inputs.customerName())
                .phoneNumber(inputs.phoneNumber())
                .eventId(inputs.eventId())
                .tenantUserUuid(inputs.tenantUserUuid())
                .confirmationNumber(references.nextConfirmationNumber())
                .status(Booking.BookingStatus.PENDING)
                .expiresAt(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(holdTtlMinutes))
                .termsVersion(inputs.termsVersion())
                .termsAcceptedAt(inputs.termsVersion() == null ? null : LocalDateTime.now(ZoneOffset.UTC))
                .answersPurgeAfter(inputs.answersPurgeAfter())
                // The currency and, for ZWG, how it was priced (V50, TIC-180),
                // fixed now: a later change to the event or the rate never
                // reprices this booking.
                .currency(inputs.currency())
                .zwgPricing(inputs.zwg() == null ? null : inputs.zwg().mode())
                .fxRate(inputs.zwg() == null ? null : inputs.zwg().ratePerUsd())
                .fxRateId(inputs.zwg() == null ? null : inputs.zwg().rateId())
                .build();
        return txTemplate.execute(status -> persistBooking(booking, inputs.qtyByCategory(),
                inputs.categoryById(), inputs.ticketSpecs(), inputs.userEmail(), inputs.promoCode(), seller,
                inputs.salePlan(), inputs.buyerLimit(), inputs.zwg()));
    }

    /** The SQLState that makes {@code ex} worth one retry (40P01 / 40001), else null. */
    static String retryableSqlState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql && RETRYABLE_SQL_STATES.contains(sql.getSQLState())) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    /**
     * Which generated reference {@code ex} reports a clash of — a unique
     * violation (23505) on {@value #TICKET_NUMBER_CONSTRAINT} or
     * {@value #CONFIRMATION_NUMBER_CONSTRAINT} — else null, including for any
     * other 23505. The constraint is read from the driver's own exception
     * first (its message starts with Postgres' text; a batch wrapper's message
     * starts with the statement, whose bound values a caller chose), then from
     * Hibernate's parse of it. Walks the cause chain and each
     * {@link SQLException#getNextException()}.
     */
    static BookingMetrics.ReferenceKind collidedReference(Throwable ex) {
        String constraint = violatedUniqueConstraint(ex);
        if (TICKET_NUMBER_CONSTRAINT.equalsIgnoreCase(constraint)) {
            return BookingMetrics.ReferenceKind.TICKET;
        }
        if (CONFIRMATION_NUMBER_CONSTRAINT.equalsIgnoreCase(constraint)) {
            return BookingMetrics.ReferenceKind.CONFIRMATION;
        }
        return null;
    }

    private static String violatedUniqueConstraint(Throwable ex) {
        String fromHibernate = null;
        Deque<Throwable> pending = new ArrayDeque<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (ex != null) {
            pending.add(ex);
        }
        while (!pending.isEmpty() && seen.size() < 32) {
            Throwable t = pending.poll();
            if (!seen.add(t)) {
                continue;
            }
            if (t instanceof SQLException sql) {
                if (!(sql instanceof BatchUpdateException) && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                    String named = constraintNamedIn(sql.getMessage());
                    if (named != null) {
                        return named;
                    }
                }
                if (sql.getNextException() != null) {
                    pending.add(sql.getNextException());
                }
            }
            if (fromHibernate == null && t instanceof org.hibernate.exception.ConstraintViolationException cve
                    && UNIQUE_VIOLATION.equals(cve.getSQLState())) {
                fromHibernate = cve.getConstraintName();
            }
            if (t.getCause() != null) {
                pending.add(t.getCause());
            }
        }
        return fromHibernate;
    }

    private static String constraintNamedIn(String message) {
        if (message == null) {
            return null;
        }
        int start = message.indexOf(UNIQUE_CONSTRAINT_TEMPLATE);
        if (start < 0) {
            return null;
        }
        start += UNIQUE_CONSTRAINT_TEMPLATE.length();
        int end = message.indexOf('"', start);
        return end < 0 ? null : message.substring(start, end);
    }

    private void recordClaimRetry(BookingMetrics.ClaimRetryOutcome outcome) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.claimRetry(outcome);
        }
    }

    private void recordReferenceCollision(BookingMetrics.ReferenceKind kind) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.referenceCollision(kind);
        }
    }

    /**
     * One requested ticket, in request order: its category plus the optional
     * attendee the purchaser named for it. Resolved from the request BEFORE
     * the write transaction so persistBooking is pure writes.
     */
    private record TicketSpec(UUID categoryId, String attendeeName, String attendeeEmail, String attendeePhone,
                              List<com.innbucks.bookingservice.dto.BookingAnswerDTO> answers,
                              List<com.innbucks.bookingservice.dto.BookingAddOnDTO> addOns,
                              String sectionCode, String seatKey, TicketFares.Fare fare) {
        static TicketSpec of(CreateBookingRequestDTO.SeatItemRequest item,
                             List<com.innbucks.bookingservice.dto.BookingAnswerDTO> answers) {
            CreateBookingRequestDTO.AttendeeRequest a = item.getAttendee();
            String section = blankToNull(item.getSectionCode());
            String seat = blankToNull(item.getSeatKey());
            if (a == null) {
                return new TicketSpec(item.getCategoryId(), null, null, null, answers, List.of(), section, seat,
                        null);
            }
            return new TicketSpec(item.getCategoryId(),
                    blankToNull(a.getFullName()), blankToNull(a.getEmail()), blankToNull(a.getPhoneNumber()),
                    answers, List.of(), section, seat, null);
        }

        TicketSpec withAddOns(List<com.innbucks.bookingservice.dto.BookingAddOnDTO> chosen) {
            return new TicketSpec(categoryId, attendeeName, attendeeEmail, attendeePhone, answers,
                    chosen == null ? List.of() : List.copyOf(chosen), sectionCode, seatKey, fare);
        }

        TicketSpec withFare(TicketFares.Fare chosen) {
            return new TicketSpec(categoryId, attendeeName, attendeeEmail, attendeePhone, answers, addOns,
                    sectionCode, seatKey, chosen);
        }

        /** False only for an infant on a lap (TIC-75): no seat, no place in the stock. */
        boolean takesPlace() {
            return TicketFares.takesPlace(fare);
        }

        com.innbucks.bookingservice.seating.SeatingSale.TicketWant want() {
            return new com.innbucks.bookingservice.seating.SeatingSale.TicketWant(categoryId, sectionCode, seatKey);
        }

        private static String blankToNull(String v) {
            if (v == null) return null;
            String t = v.trim();
            return t.isEmpty() ? null : t;
        }
    }

    /** The seats asked for: one per ticket that takes a place, in request order (an infant takes none). */
    private static List<com.innbucks.bookingservice.seating.SeatingSale.TicketWant> placeWants(
            List<TicketSpec> specs) {
        return specs.stream().filter(TicketSpec::takesPlace).map(TicketSpec::want).toList();
    }

    /**
     * Persists a fully-resolved booking and its per-seat items in one short
     * transaction. Extracted from {@link #createBooking} so the DB connection
     * is acquired only for these writes — never across the upstream seat- and
     * event-service calls made during the resolution phase. Runs inside
     * {@link #claimOnce}'s {@code txTemplate.execute} callback, once per
     * attempt. {@code qtyByCategory} is in the canonical lock order, so the
     * counter rows are claimed in it.
     *
     * <p>Lock order inside the claim: the event's seating lock, SHARED
     * (TIC-36; a plan save takes it exclusive and nothing else), then a sales
     * agent's (agent, event) advisory
     * lock (V36, only for an agent with a ticket cap), then the
     * category_inventory rows in {@link StockLedger} order, then the promo
     * code row. The agent lock is taken by nothing else, and a booking never
     * takes it with a booking row held, so it closes no cycle.
     */
    private BookingResponseDTO persistBooking(Booking booking,
                                              Map<UUID, Integer> qtyByCategory,
                                              Map<UUID, CategoryLookupDTO> categoryById,
                                              List<TicketSpec> ticketSpecs,
                                              String userEmail,
                                              String promoCode,
                                              BoxOfficeSeller seller,
                                              com.innbucks.bookingservice.seating.SeatingSale.SalePlan salePlan,
                                              Integer buyerLimit,
                                              com.innbucks.bookingservice.zwg.ZwgPrices zwg) {
        // The event's seating lock, shared (TIC-36). It holds until this
        // booking commits, so a plan saved at the same moment waits for it and
        // then sees it; and the plan this booking was priced against must be
        // the one still in force (TIC-40: 409 SEATING_PLAN_CHANGED otherwise,
        // including a plan that appeared on a category event).
        if (seatingSale != null) {
            seatingSale.lockForBooking(booking.getEventId(), salePlan);
        } else if (seatingPlans != null) {
            seatingPlans.requireNoPlanForBooking(booking.getEventId());
        }

        // The event's per-buyer limit (TIC-53), counted under the buyer's lock
        // before anything is claimed: one unpaid booking per phone, and no more
        // than the limit across the phone's bookings. A refusal rolls the
        // claim back: nothing is held. Never taken with the agent's lock
        // (agents are not limited), so the two add no cycle.
        if (buyerLimit != null) {
            requireBuyerRoom(booking.getPhoneNumber(), booking.getEventId(), buyerLimit,
                    (int) ticketSpecs.stream().filter(TicketSpec::takesPlace).count());
        }

        // A sales agent's ticket cap (V36), counted under the agent's lock
        // before anything is claimed. A refusal rolls the claim back: nothing
        // is held.
        if (seller != null && seller.isAgent() && seller.ticketCap() != null) {
            requireAgentRoom(seller, booking.getEventId(),
                    (int) ticketSpecs.stream().filter(TicketSpec::takesPlace).count());
        }

        // On a seating plan (TIC-40), the plan's places are the stock: each
        // ticket gets a place under its ticket type's seating lock, and
        // category_inventory is never used. Everything after this (tiers,
        // promo codes, add-ons) counts under those locks exactly as it counts
        // under the category rows below.
        com.innbucks.bookingservice.seating.SeatingSale sale = seatingSale;
        List<com.innbucks.bookingservice.seating.SeatingSale.Seat> seats = salePlan == null || sale == null ? null
                : sale.hold(salePlan, placeWants(ticketSpecs), categoryNames(categoryById));

        // Claim capacity atomically, per category, in THIS transaction. The
        // per-category counter — not a seat row — is the oversell guard now.
        // Seed the counter once per category (remaining = total_seats −
        // existing active items) then decrement by the requested quantity under
        // the row lock. A failed claim (sold out) throws, rolling back the
        // whole transaction and releasing any categories already claimed in
        // this same request — no manual compensation needed within a request.
        for (Map.Entry<UUID, Integer> e : (seats == null ? qtyByCategory : Map.<UUID, Integer>of()).entrySet()) {
            UUID categoryId = e.getKey();
            int qty = e.getValue();
            CategoryLookupDTO category = categoryById.get(categoryId);

            // Seed is exact, not racy: seeding precedes the booking_items
            // insert below, so the active-item count is a stable committed
            // baseline. INSERT ... ON CONFLICT DO NOTHING means only the first
            // booking for a category sets the value; everyone after uses the
            // existing row + the atomic decrement.
            long activeItems = bookingItemRepository.countActiveByCategoryId(
                    categoryId, Booking.BookingStatus.CANCELLED);
            int totalSeats = category.getTotalSeats() == null ? 0 : category.getTotalSeats();
            int seed = Math.max(0, totalSeats - (int) activeItems);
            categoryInventoryRepository.seedIfAbsent(categoryId, seed);

            int claimed = categoryInventoryRepository.tryClaim(categoryId, qty);
            if (claimed == 0) {
                log.warn("Booking rejected, category sold out userEmail={} categoryId={} qty={}",
                        userEmail, categoryId, qty);
                throw new BookingConflictException(
                        "Not enough tickets left in \"" + category.getName() + "\". Please choose fewer tickets or a different category.");
            }
        }

        // Price every ticket, now that each category's stock row is locked by
        // this transaction: a price tier's quantity and per-customer cap are
        // counted from the items other bookings committed, and none can
        // commit, cancel, expire or reverse a ticket of these categories until
        // this transaction ends. The counts are asked only for tiers that are
        // open and limited.
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Map<UUID, Iterator<PriceTierAllocator.TicketPrice>> pricesByCategory = new HashMap<>();
        for (Map.Entry<UUID, Integer> e : qtyByCategory.entrySet()) {
            CategoryLookupDTO category = categoryById.get(e.getKey());
            PriceTierAllocator.Counts toCount = PriceTierAllocator.toCount(category, now);
            Map<UUID, Long> counted = new HashMap<>();
            Map<UUID, Long> customer = new HashMap<>();
            if (!toCount.none()) {
                countTiers(e.getKey(), toCount, booking, counted, customer);
            }
            pricesByCategory.put(e.getKey(),
                    PriceTierAllocator.allocate(category, e.getValue(), counted, customer, now).iterator());
        }
        // One price per ticket of the category, in request order: the
        // allocator returned exactly qtyByCategory's count for it.
        // A fare (TIC-75) is priced from the price after the tier, and a
        // child's ticket takes its place in the tier like any other. An infant
        // on a lap takes no place: no tier, nothing to pay.
        List<PriceTierAllocator.TicketPrice> ticketPrices = new ArrayList<>(ticketSpecs.size());
        for (TicketSpec spec : ticketSpecs) {
            if (!spec.takesPlace()) {
                ticketPrices.add(new PriceTierAllocator.TicketPrice(null, null, TicketFares.priceOf(spec.fare(), null)));
                continue;
            }
            PriceTierAllocator.TicketPrice tiered = pricesByCategory.get(spec.categoryId()).next();
            ticketPrices.add(spec.fare() == null ? tiered : new PriceTierAllocator.TicketPrice(tiered.tierId(),
                    tiered.tierName(), TicketFares.priceOf(spec.fare(), tiered.price())));
        }

        // A promo code (V27) takes its discount off each eligible ticket's
        // price, after the tier. Its row is locked here, after the category
        // locks, so its uses are counted exactly.
        PromoCode code = promoCode == null ? null : lockUsablePromoCode(booking, promoCode, now);
        List<BigDecimal> discounts = new ArrayList<>(ticketSpecs.size());
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        for (int i = 0; i < ticketSpecs.size(); i++) {
            BigDecimal price = ticketPrices.get(i).price();
            BigDecimal discount = code != null && ticketSpecs.get(i).takesPlace()
                    && PromoCodes.appliesTo(code, ticketSpecs.get(i).categoryId())
                    ? PromoCodes.discountOn(code, price) : null;
            discounts.add(discount);
            total = total.add(discount == null ? price : price.subtract(discount));
            discountTotal = discount == null ? discountTotal : discountTotal.add(discount);
        }
        if (code != null) {
            if (discountTotal.signum() == 0) {
                throw PromoCodes.notApplicable();
            }
            booking.setPromoCodeId(code.getId());
            booking.setPromoCode(code.getCode());
            booking.setDiscountAmount(discountTotal);
        }

        // Add-ons (V33), at their listed price (no tier, no promo code). An
        // add-on's limit is counted now, under the categories' stock locks:
        // every booking, cancellation and expiry of these categories takes the
        // same locks first, so the count cannot move until this commits. A
        // refusal rolls the whole claim back.
        List<List<com.innbucks.bookingservice.dto.BookingAddOnDTO>> addOnsPerTicket =
                ticketSpecs.stream().map(TicketSpec::addOns).toList();
        requireAddOnRoom(addOnsPerTicket, categoryById);
        BigDecimal addOnsTotal = BookingAddOns.total(addOnsPerTicket);
        if (addOnsTotal != null) {
            total = total.add(addOnsTotal);
            booking.setAddOnsAmount(addOnsTotal);
        }
        booking.setTotalAmount(total);

        // A ZWG booking (TIC-180): every USD rule above has run (tiers under
        // the stock lock, fares, the promo code, add-on limits); each amount is
        // now carried into ZWG by its ticket type's ratio (own prices) or the
        // official rate, rounded to whole ZiG. What is stored is in ZWG.
        com.innbucks.bookingservice.zwg.ZwgPrices.Converted inZwg = null;
        if (zwg != null) {
            List<com.innbucks.bookingservice.zwg.ZwgPrices.Line> lines = new ArrayList<>(ticketSpecs.size());
            for (int i = 0; i < ticketSpecs.size(); i++) {
                lines.add(new com.innbucks.bookingservice.zwg.ZwgPrices.Line(ticketSpecs.get(i).categoryId(),
                        ticketPrices.get(i).price(), discounts.get(i), ticketSpecs.get(i).addOns()));
            }
            inZwg = zwg.convert(lines, categoryById);
            booking.setTotalAmount(inZwg.total());
            if (code != null) {
                booking.setDiscountAmount(inZwg.discountTotal());
            }
            booking.setAddOnsAmount(inZwg.addOnsTotal());
        }

        bookingRepository.save(booking);

        // One booking_item per ticket — each carries its own unique ticket
        // number (the QR credential a gate scanner validates). GA tickets have
        // no assigned seat, so seatId is a synthetic per-ticket UUID (keeps the
        // column non-null and the legacy uq_active_booking_item_per_seat index
        // trivially satisfied) and row/seat labels are GA placeholders.
        //
        // Issued in REQUEST order (not grouped by category) so ticket i is the
        // one the purchaser described at seats[i] — that is the only way the
        // attendee they named for it lands on the right ticket.
        List<BookingItem> items = new ArrayList<>(ticketSpecs.size());
        int ticketIndex = 1;
        int placeIndex = 0;
        for (int i = 0; i < ticketSpecs.size(); i++) {
            TicketSpec spec = ticketSpecs.get(i);
            CategoryLookupDTO category = categoryById.get(spec.categoryId());
            PriceTierAllocator.TicketPrice price = ticketPrices.get(i);
            BigDecimal discount = discounts.get(i);
            BigDecimal paid = discount == null ? price.price() : price.price().subtract(discount);
            List<com.innbucks.bookingservice.dto.BookingAddOnDTO> addOns = spec.addOns();
            if (inZwg != null) {
                paid = inZwg.paid().get(i);
                discount = inZwg.discounts().get(i);
                addOns = inZwg.addOns().get(i);
            }
            // The seats are one per ticket that takes a place, in request order.
            com.innbucks.bookingservice.seating.SeatingSale.Seat seat =
                    seats == null || !spec.takesPlace() ? null : seats.get(placeIndex);
            if (spec.takesPlace()) {
                placeIndex++;
            }
            items.add(BookingItem.builder()
                    .booking(booking)
                    .seatId(UUID.randomUUID())
                    .categoryId(spec.categoryId())
                    .rowLabel(!spec.takesPlace() ? "LAP" : seat == null ? "GA" : seat.rowLabel())
                    .seatingBlockId(seat == null ? null : seat.blockId())
                    .seatingSection(seat == null ? null : seat.sectionCode())
                    .seatKey(seat == null ? null : seat.seatKey())
                    .seatLabel(seat == null ? null : seat.label())
                    .seatingGates(seat == null || seat.gates() == null ? List.of() : seat.gates())
                    .seatNumber(ticketIndex++)
                    .categoryName(category.getName())
                    .priceAtBooking(paid)
                    .discountAmount(discount)
                    .priceTierId(price.tierId())
                    .priceTierName(price.tierName())
                    .ticketNumber(references.nextTicketNumber())
                    .attendeeName(spec.attendeeName())
                    .attendeeEmail(spec.attendeeEmail())
                    .attendeePhone(spec.attendeePhone())
                    .answersCiphertext(sealAnswers(spec.answers()))
                    .addOns(addOns)
                    .fareType(spec.fare() == null ? null : spec.fare().type())
                    .fareName(spec.fare() == null ? null : spec.fare().name())
                    .placeTaken(spec.takesPlace())
                    .build());
        }
        bookingItemRepository.saveAllAndFlush(items);
        booking.setItems(items);
        bookingRepository.save(booking);
        if (seats != null) {
            sale.recordClaims(booking, items);
        }

        List<UUID> ticketIds = items.stream().map(BookingItem::getSeatId).toList();
        eventPublisher.publishEvent(BookingDomainEvent.BookingCreated.of(booking, ticketIds));

        log.info("Booking created bookingId={} confirmation={} userEmail={} eventId={} total={} currency={} items={}",
                booking.getId(), booking.getConfirmationNumber(), userEmail, booking.getEventId(),
                booking.getTotalAmount(), booking.getCurrency(), items.size());
        return seller == null ? toBuyerDTO(booking) : toSellerDTO(booking);
    }

    // ---- Sales agents (V36) --------------------------------------------------

    /** {@code data.errorCode} of the 403 a sale by someone who may not sell for the event answers. */
    public static final String NOT_A_SALES_AGENT = "NOT_A_SALES_AGENT";
    static final String NOT_A_SALES_AGENT_MESSAGE = "You can't sell tickets for this event.";

    /** {@code data.errorCode} of the 409 a sale past the agent's ticket cap answers. */
    public static final String AGENT_CAP_REACHED = "AGENT_CAP_REACHED";

    /**
     * The advisory-lock namespace of the per-(agent, event) cap lock: "AGNT".
     * The two-integer form keeps the key apart from any one-integer key.
     */
    static final int AGENT_LOCK_NAMESPACE = 0x41474E54;
    /** Namespace of the buyer lock (TIC-53): "BUYR". */
    static final int BUYER_LOCK_NAMESPACE = 0x42555952;
    public static final String TICKET_LIMIT_REACHED = "TICKET_LIMIT_REACHED";
    public static final String OPEN_BOOKING_EXISTS = "OPEN_BOOKING_EXISTS";
    private static final java.time.format.DateTimeFormatter HOLD_TIME_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ENGLISH);

    static ApiProblemException notASalesAgent() {
        return new ApiProblemException(HttpStatus.FORBIDDEN, NOT_A_SALES_AGENT, NOT_A_SALES_AGENT_MESSAGE);
    }

    /** The cap lock's key for one (agent, event) pair; a key two pairs share only makes them queue. */
    static int agentLockKey(UUID agentId, UUID eventId) {
        return 31 * agentId.hashCode() + eventId.hashCode();
    }

    /**
     * Refuses (409 {@value #AGENT_CAP_REACHED}, {@code data.cap},
     * {@code data.remaining}) a sale that would take the agent past their
     * ticket cap for the event. Runs FIRST inside the claim transaction: the
     * per-(agent, event) advisory lock, then the count of the agent's tickets
     * for the event on bookings that are not CANCELLED (a voided or expired
     * sale frees its tickets). Every sale of that agent for that event takes
     * the same lock first and inserts its rows before it commits, so the count
     * cannot move under this one: the cap is exact on any number of replicas.
     *
     * <p>One way past it, stated rather than hidden: a CANCELLED online sale
     * that a late payment resurrects (H2) takes its tickets back without this
     * lock, so the agent can end up over the cap by that booking. The buyer
     * paid; the same holds for promo codes and price tiers.
     */
    private void requireAgentRoom(BoxOfficeSeller seller, UUID eventId, int requested) {
        bookingRepository.lockAgentSales(AGENT_LOCK_NAMESPACE, agentLockKey(seller.agentId(), eventId));
        long held = bookingItemRepository.countActiveByAgentAndEvent(seller.agentId(), eventId,
                Booking.BookingStatus.CANCELLED);
        int cap = seller.ticketCap();
        long remaining = Math.max(0L, cap - held);
        if (requested <= remaining) {
            return;
        }
        BookingMetrics m = metrics;
        if (m != null) {
            m.agentSale(BookingMetrics.AgentSaleOutcome.CAP_REACHED);
        }
        log.info("Agent sale refused, past the agent's ticket cap agentId={} eventId={} cap={} held={} requested={}",
                seller.agentId(), eventId, cap, held, requested);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("cap", cap);
        extra.put("remaining", remaining);
        throw new ApiProblemException(HttpStatus.CONFLICT, AGENT_CAP_REACHED, agentCapMessage(cap, remaining),
                extra);
    }

    /** The buyer lock's key for one (phone, event) pair; a key two pairs share only makes them queue. */
    static int buyerLockKey(String phone, UUID eventId) {
        return 31 * phone.hashCode() + eventId.hashCode();
    }

    /**
     * Refuses a booking past the event's per-buyer limit (TIC-53): 409
     * {@value #OPEN_BOOKING_EXISTS} while the phone has an unpaid booking for
     * the event, else 409 {@value #TICKET_LIMIT_REACHED} when the phone's
     * tickets for the event that are not CANCELLED, plus these, would pass
     * the limit. Runs first in the claim, under the (phone, event) advisory
     * lock every limited booking of that phone takes, so the count cannot
     * move under it on any number of replicas. A cancelled or expired booking
     * frees its tickets. Like the agent cap, a CANCELLED booking a late
     * payment resurrects (H2) can take a buyer over the limit: they paid.
     */
    private void requireBuyerRoom(String phone, UUID eventId, int limit, int requested) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        bookingRepository.lockBuyer(BUYER_LOCK_NAMESPACE, buyerLockKey(phone, eventId));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime openUntil = bookingRepository.findOpenBookingExpiry(phone, eventId,
                Booking.BookingStatus.PENDING, now);
        if (openUntil != null) {
            countTicketLimitRefusal(BookingMetrics.TicketLimitRefusal.OPEN_BOOKING);
            log.info("Booking refused, the phone already has an unpaid booking for the event phone={} eventId={}",
                    MsisdnMasking.mask(phone), eventId);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("holdExpiresAt", openUntil);
            throw new ApiProblemException(HttpStatus.CONFLICT, OPEN_BOOKING_EXISTS, openBookingMessage(openUntil),
                    extra);
        }
        long held = bookingItemRepository.countActiveByPhoneAndEvent(phone, eventId,
                Booking.BookingStatus.CANCELLED);
        long remaining = Math.max(0L, limit - held);
        if (requested > remaining) {
            log.info("Booking refused, past the event's per-buyer limit phone={} eventId={} limit={} held={} "
                    + "requested={}", MsisdnMasking.mask(phone), eventId, limit, held, requested);
            throw ticketLimitReached(limit, remaining, BookingMetrics.TicketLimitRefusal.LIMIT, eventId);
        }
    }

    private ApiProblemException ticketLimitReached(int limit, long remaining,
                                                   BookingMetrics.TicketLimitRefusal reason, UUID eventId) {
        countTicketLimitRefusal(reason);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("limit", limit);
        extra.put("remaining", remaining);
        return new ApiProblemException(HttpStatus.CONFLICT, TICKET_LIMIT_REACHED,
                ticketLimitMessage(limit, remaining), extra);
    }

    private void countTicketLimitRefusal(BookingMetrics.TicketLimitRefusal reason) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.ticketLimitRefused(reason);
        }
    }

    public static String ticketLimitMessage(int limit, long remaining) {
        String tickets = limit == 1 ? "1 ticket" : limit + " tickets";
        if (remaining <= 0) {
            return "This phone number already has the most tickets allowed for this event (" + tickets + ").";
        }
        if (remaining >= limit) {
            return "You can book at most " + tickets + " for this event.";
        }
        return "You can book only " + remaining + " more " + (remaining == 1 ? "ticket" : "tickets")
                + " for this event with this phone number (the limit is " + tickets + ").";
    }

    /** "…Pay for it, or book again after 14:30.", in the market's own time. */
    String openBookingMessage(LocalDateTime holdUntilUtc) {
        com.innbucks.bookingservice.config.MarketTimeZone zone = marketTimeZone;
        String when = zone == null
                ? HOLD_TIME_FORMAT.format(holdUntilUtc) + " UTC"
                : HOLD_TIME_FORMAT.format(zone.atMarketFromUtc(holdUntilUtc));
        return "This phone number already has an unpaid booking for this event. Pay for it, or book again "
                + "after " + when + ".";
    }

    public static String agentCapMessage(int cap, long remaining) {
        if (remaining <= 0) {
            return "You have sold all " + cap + " tickets you may sell for this event.";
        }
        return "You may sell only " + remaining + " more " + (remaining == 1 ? "ticket" : "tickets")
                + " for this event (your limit is " + cap + ").";
    }

    /**
     * A box office sale as its seller reads it: the staff view (masked ticket
     * numbers and no QR, the seller named). Never the buyer's
     * {@code viewToken}: once paid it opens every ticket's QR, and the buyer's
     * token goes to the buyer alone. An ONLINE sale's screen follows the
     * payment through {@code GET /payments/{transactionId}} and the seller's
     * own {@code my-sales}. A sales agent's answer is cut further in
     * {@code BoxOfficeService.withoutEntryCredentials}.
     */
    private BookingResponseDTO toSellerDTO(Booking booking) {
        return toDTO(booking, true, false);
    }

    /**
     * The counts a category's open, limited tiers need, read under its stock
     * lock (see persistBooking): tickets counting against each tier's quantity
     * (held or sold, plus refunded where refunds do not reopen), and the
     * tickets this buyer already holds at each capped tier, by the purchaser's
     * phone, else email.
     */
    private void countTiers(UUID categoryId, PriceTierAllocator.Counts toCount, Booking booking,
                            Map<UUID, Long> counted, Map<UUID, Long> customer) {
        if (!toCount.quantityTiers().isEmpty()) {
            bookingItemRepository.countActiveByCategoryAndPriceTiers(
                            categoryId, toCount.quantityTiers(), Booking.BookingStatus.CANCELLED)
                    .forEach(row -> counted.merge(row.getPriceTierId(), nz(row.getCount()), Long::sum));
        }
        if (!toCount.keepRefundedTiers().isEmpty()) {
            bookingItemRepository.countRefundedByCategoryAndPriceTiers(categoryId, toCount.keepRefundedTiers())
                    .forEach(row -> counted.merge(row.getPriceTierId(), nz(row.getCount()), Long::sum));
        }
        if (!toCount.customerCappedTiers().isEmpty()) {
            List<BookingItemRepository.TierActiveItemCount> rows;
            if (booking.getPhoneNumber() != null && !booking.getPhoneNumber().isBlank()) {
                rows = bookingItemRepository.countActiveForPhoneByCategoryAndPriceTiers(categoryId,
                        toCount.customerCappedTiers(), booking.getPhoneNumber(), Booking.BookingStatus.CANCELLED);
            } else if (booking.getUserEmail() != null && !booking.getUserEmail().isBlank()) {
                rows = bookingItemRepository.countActiveForEmailByCategoryAndPriceTiers(categoryId,
                        toCount.customerCappedTiers(), booking.getUserEmail(), Booking.BookingStatus.CANCELLED);
            } else {
                rows = List.of();
            }
            rows.forEach(row -> customer.put(row.getPriceTierId(), nz(row.getCount())));
        }
    }

    /**
     * The booking's promo code, row-locked, refused unless it can be used now:
     * it exists for this event and is active, its window is open, and it has
     * uses left overall and for this buyer (phone, else email). Uses are
     * bookings not CANCELLED, counted under the lock, so a cancelled or
     * expired booking frees its use.
     */
    private PromoCode lockUsablePromoCode(Booking booking, String promoCode, LocalDateTime nowUtc) {
        if (promoCodeRepository == null) {
            throw PromoCodes.invalid();
        }
        PromoCode code = promoCodeRepository.lockByEventIdAndCode(booking.getEventId(), promoCode)
                .filter(PromoCode::isActive)
                .orElseThrow(PromoCodes::invalid);
        PromoCodes.requireOpen(code, nowUtc);
        if (code.getMaxUses() != null && bookingRepository.countByPromoCodeIdAndStatusNot(
                code.getId(), Booking.BookingStatus.CANCELLED) >= code.getMaxUses()) {
            throw PromoCodes.usedUp();
        }
        if (code.getMaxUsesPerCustomer() != null) {
            long mine = 0;
            if (booking.getPhoneNumber() != null && !booking.getPhoneNumber().isBlank()) {
                mine = bookingRepository.countByPromoCodeIdAndPhoneNumberAndStatusNot(
                        code.getId(), booking.getPhoneNumber(), Booking.BookingStatus.CANCELLED);
            } else if (booking.getUserEmail() != null && !booking.getUserEmail().isBlank()) {
                mine = bookingRepository.countByPromoCodeIdAndUserEmailAndStatusNot(
                        code.getId(), booking.getUserEmail(), Booking.BookingStatus.CANCELLED);
            }
            if (mine >= code.getMaxUsesPerCustomer()) {
                throw PromoCodes.limitReached();
            }
        }
        return code;
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    /** Fetch a category's capacity + price + owning event from seat-service. */
    private CategoryLookupDTO lookupCategory(UUID categoryId) {
        ApiResult<CategoryLookupDTO> envelope = seatServiceClient.getCategory(categoryId);
        if (envelope == null || envelope.getData() == null) {
            log.warn("Category lookup returned no data categoryId={}", categoryId);
            throw new NotFoundException("This ticket category is no longer available.");
        }
        return envelope.getData();
    }

    /**
     * The booking row's write lock, then its items, in the caller's
     * transaction. The lock is taken before anything else so a path that goes
     * on to release stock takes the booking row before any counter row (the
     * order {@link StockLedger} documents). The items are one more query:
     * {@code lockById} cannot fetch-join them (Postgres refuses FOR UPDATE on
     * the nullable side of an outer join).
     */
    private Booking lockWithItems(UUID bookingId, String operation) {
        Booking booking = bookingRepository.lockById(bookingId)
                .orElseThrow(() -> {
                    log.warn("{} failed, booking not found bookingId={}", operation, bookingId);
                    return new NotFoundException("Booking not found");
                });
        Hibernate.initialize(booking.getItems());
        return booking;
    }

    // Returns one DTO per booked seat in the category, regardless of booking
    // status. Consumers (e.g. seat-service analytics) decide whether to
    // exclude CANCELLED themselves.
    //
    // Ownership: callers other than SUPER_ADMIN must own the event the category
    // belongs to. We resolve ownership from the first booking's eventId — every
    // BookingItem in the same category points at the same event, so this is
    // safe. If there are no bookings yet we still verify the category's event
    // by going to event-service via the category's eventId on the booking item
    // (best-effort). When no bookings exist we just return an empty list (no
    // data to leak).
    public List<CategoryBookingDTO> getBookingsByCategory(UUID categoryId,
                                                          UUID requesterOrganizerUuid,
                                                          boolean isAdmin) {
        log.debug("Fetching bookings by category categoryId={} requesterOrganizerUuid={} isAdmin={}",
                categoryId, requesterOrganizerUuid, isAdmin);
        var items = bookingItemRepository.findByCategoryIdWithBooking(categoryId);
        if (items.isEmpty()) {
            return List.of();
        }
        if (!isAdmin) {
            UUID eventId = items.get(0).getBooking().getEventId();
            requireEventOwnership(eventId, requesterOrganizerUuid);
        }
        return items.stream()
                .map(this::toCategoryBookingDTO)
                .collect(Collectors.toList());
    }

    // Returns the count of active (PENDING + CONFIRMED, i.e. anything not
    // CANCELLED) booking items per eventId. event-service uses this to compute
    // availableTickets on read so its responses tally with seat-service's
    // category counter (which drops the instant a booking goes PENDING — the
    // seat is LOCKED at that point). Counting only CONFIRMED here let the
    // event card stay at "12 left" while the per-category card already said
    // "10 left", confusing the customer.
    public List<EventActiveCountDTO> getActiveItemCountsByEvents(Collection<UUID> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return List.of();
        }
        return bookingItemRepository
                .countActiveItemsByEventIds(eventIds, Booking.BookingStatus.CANCELLED)
                .stream()
                .map(p -> EventActiveCountDTO.builder()
                        .eventId(p.getEventId())
                        .count(p.getCount() == null ? 0L : p.getCount())
                        .build())
                .collect(Collectors.toList());
    }

    // Per-category sibling of getActiveItemCountsByEvents. seat-service calls
    // this to surface a live availableSeats on every category read
    // (availableSeats = totalSeats − count), mirroring how event-service uses
    // the event-level counts. Categories with no active (PENDING + CONFIRMED)
    // items are absent from the result — the caller reads a missing category
    // as "full capacity remaining".
    public List<CategoryActiveCountDTO> getActiveItemCountsByCategories(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return List.of();
        }
        return bookingItemRepository
                .countActiveItemsByCategoryIds(categoryIds, Booking.BookingStatus.CANCELLED)
                .stream()
                .map(p -> CategoryActiveCountDTO.builder()
                        .categoryId(p.getCategoryId())
                        .count(p.getCount() == null ? 0L : p.getCount())
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * Active tickets per price tier, for seat-service's display of each tier's
     * sold / remaining. Display only: a booking counts its tiers itself, under
     * the category's stock lock (persistBooking).
     */
    public List<CategoryTierCountDTO> getActiveTierCountsByCategories(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return List.of();
        }
        Map<List<UUID>, CategoryTierCountDTO> rows = new LinkedHashMap<>();
        for (BookingItemRepository.CategoryTierActiveItemCount p : bookingItemRepository
                .countActiveItemsByCategoryAndPriceTier(categoryIds, Booking.BookingStatus.CANCELLED)) {
            rows.computeIfAbsent(List.of(p.getCategoryId(), p.getPriceTierId()), k -> CategoryTierCountDTO.builder()
                    .categoryId(p.getCategoryId()).priceTierId(p.getPriceTierId()).build())
                    .setCount(nz(p.getCount()));
        }
        for (BookingItemRepository.CategoryTierActiveItemCount p : bookingItemRepository
                .countRefundedItemsByCategoryAndPriceTier(categoryIds)) {
            rows.computeIfAbsent(List.of(p.getCategoryId(), p.getPriceTierId()), k -> CategoryTierCountDTO.builder()
                    .categoryId(p.getCategoryId()).priceTierId(p.getPriceTierId()).build())
                    .setRefunded(nz(p.getCount()));
        }
        return new ArrayList<>(rows.values());
    }

    // Same shape as getBookingsByCategory but scoped to a whole event. Lets
    // seat-service build event-level analytics in one round trip instead of
    // calling per-category.
    //
    // Ownership: callers other than SUPER_ADMIN must own the event.
    public List<CategoryBookingDTO> getBookingsByEvent(UUID eventId,
                                                       UUID requesterOrganizerUuid,
                                                       boolean isAdmin) {
        log.debug("Fetching bookings by event eventId={} requesterOrganizerUuid={} isAdmin={}",
                eventId, requesterOrganizerUuid, isAdmin);
        if (!isAdmin) {
            requireEventOwnership(eventId, requesterOrganizerUuid);
        }
        return bookingItemRepository.findByEventIdWithBooking(eventId)
                .stream()
                .map(this::toCategoryBookingDTO)
                .collect(Collectors.toList());
    }

    /**
     * The guest-list row of one ticket number a person typed, within one event:
     * the server-side search that replaces filtering the loaded list, which
     * cannot match a masked number. Same scope as {@link #getBookingsByEvent}
     * (ownership first, so a non-owner learns nothing). The typed value is
     * read as issued ({@link TicketNumbers#canonical}: any case, dashes
     * optional, no letter swapped). Empty when it is not a ticket number or the
     * ticket is not this event's.
     */
    public List<CategoryBookingDTO> findInEventByTicketNumber(UUID eventId,
                                                              String typedTicketNumber,
                                                              UUID requesterOrganizerUuid,
                                                              boolean isAdmin) {
        if (!isAdmin) {
            requireEventOwnership(eventId, requesterOrganizerUuid);
        }
        return TicketNumbers.canonical(typedTicketNumber)
                .flatMap(bookingItemRepository::findByTicketNumberWithBooking)
                .filter(item -> eventId.equals(item.getBooking().getEventId()))
                .map(item -> List.of(toCategoryBookingDTO(item)))
                .orElse(List.of());
    }

    /**
     * The guest-list rows of an assigned number (V34) within one event, e.g.
     * "T014", in any letter case. Two categories can each have a 14, so this
     * can be more than one row. Same scope as {@link #getBookingsByEvent}.
     */
    public List<CategoryBookingDTO> findInEventByAssignedNumber(UUID eventId,
                                                                String assignedNumber,
                                                                UUID requesterOrganizerUuid,
                                                                boolean isAdmin) {
        if (!isAdmin) {
            requireEventOwnership(eventId, requesterOrganizerUuid);
        }
        String wanted = assignedNumber == null ? "" : assignedNumber.strip();
        if (wanted.isEmpty() || wanted.length() > 32) {
            return List.of();
        }
        return bookingItemRepository.findByEventIdAndAssignedNumberWithBooking(eventId, wanted).stream()
                .map(this::toCategoryBookingDTO)
                .toList();
    }

    /**
     * Looks up the event in event-service and throws AccessDeniedException if
     * its {@code tenantUserUuid} doesn't match the requester's organizer uuid
     * (the stable cross-service organizer identifier, NOT the email).
     * SUPER_ADMIN callers bypass this check at the controller layer and never
     * reach here.
     *
     * <p>An event whose {@code tenantUserUuid} is still null (pre-V6 row that
     * the backfill runner hasn't caught up on) fails closed — better to make
     * the organizer wait one backfill tick than to silently allow the first
     * EVENT_ORGANIZER through.
     */
    private void requireEventOwnership(UUID eventId, UUID requesterOrganizerUuid) {
        if (requesterOrganizerUuid == null) {
            log.warn("Event ownership check refused: missing organizerUuid on caller token eventId={}", eventId);
            throw new org.springframework.security.access.AccessDeniedException(
                    "Your session is missing organizer information. Please sign in again.");
        }
        EventServiceClient client = eventClientProvider == null
                ? null : eventClientProvider.getIfAvailable();
        if (client == null) {
            log.warn("event-service client unavailable; refusing analytics for eventId={} to non-admin",
                    eventId);
            throw new org.springframework.security.access.AccessDeniedException(
                    "Cannot verify event ownership");
        }
        try {
            // Internal variant — the public endpoint strips tenantUserUuid for
            // anonymous (= server-side) callers, which made this check always
            // see null and 403 every organizer.
            var lookup = client.getEventInternal(eventId, eventInternalToken);
            if (lookup == null || lookup.getData() == null) {
                throw new org.springframework.security.access.AccessDeniedException("Event not found");
            }
            UUID ownerTenantUserUuid = lookup.getData().getTenantUserUuid();
            if (ownerTenantUserUuid == null || !ownerTenantUserUuid.equals(requesterOrganizerUuid)) {
                log.warn("Event ownership check failed eventId={} requesterOrganizerUuid={} ownerTenantUserUuid={}",
                        eventId, requesterOrganizerUuid, ownerTenantUserUuid);
                throw new org.springframework.security.access.AccessDeniedException(
                        "You do not own this event");
            }
        } catch (org.springframework.security.access.AccessDeniedException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Event ownership lookup failed eventId={} cause={}", eventId, e.toString());
            throw new org.springframework.security.access.AccessDeniedException(
                    "Cannot verify event ownership");
        }
    }

    private CategoryBookingDTO toCategoryBookingDTO(BookingItem item) {
        Booking b = item.getBooking();
        return CategoryBookingDTO.builder()
                .bookingId(b.getId())
                .bookingItemId(item.getId())
                .userEmail(b.getUserEmail())
                .customerName(b.getCustomerName())
                .phoneNumber(b.getPhoneNumber())
                .attendeeName(item.getAttendeeName())
                .attendeeEmail(item.getAttendeeEmail())
                .attendeePhone(item.getAttendeePhone())
                .termsVersion(b.getTermsVersion())
                .termsAcceptedAt(b.getTermsAcceptedAt())
                .answers(openAnswers(item))
                .addOns(addOnsOf(item))
                .assignedNumber(item.getAssignedNumber())
                .numberLabel(item.getNumberLabel())
                .soldBy(b.getSoldByName())
                .holderName(item.holderName())
                .eventId(b.getEventId())
                .status(b.getStatus())
                .confirmationNumber(b.getConfirmationNumber())
                .currency(b.currencyOr(cellCurrency()))
                .seatId(item.getSeatId())
                .categoryId(item.getCategoryId())
                .categoryName(item.getCategoryName())
                .rowLabel(item.getRowLabel())
                .seatKey(item.getSeatKey())
                .seatSection(item.getSeatingSection())
                .seatLabel(item.isSeated() ? item.placeText() : null)
                .seatGates(item.isSeated() ? item.getSeatingGates() : null)
                .gateLabel(item.isSeated() ? item.gateText() : null)
                .seatNumber(item.getSeatNumber())
                // Read by organizers and staff only, never the holder.
                .ticketNumber(TicketNumbers.forDisplay(item.getTicketNumber()))
                .priceAtBooking(item.getPriceAtBooking())
                .priceTierName(item.getPriceTierName())
                .fareType(item.getFareType())
                .fareName(item.getFareName())
                .discountAmount(item.getDiscountAmount())
                .promoCode(discounted(item) ? b.getPromoCode() : null)
                .priceBeforeDiscount(discounted(item)
                        ? item.getPriceAtBooking().add(item.getDiscountAmount()) : null)
                .paymentMethod(PaymentMethods.code(b.getPaymentRail()))
                .paymentMethodLabel(PaymentMethods.label(b.getPaymentRail()))
                .bookedAt(b.getCreatedAt())
                .updatedAt(b.getUpdatedAt())
                .expiresAt(b.getExpiresAt())
                .build();
    }

    /** Whether a promo code took money off this ticket (V27): its discount is set and above zero. */
    private static boolean discounted(BookingItem item) {
        return item.getDiscountAmount() != null && item.getDiscountAmount().signum() > 0
                && item.getPriceAtBooking() != null;
    }

    public List<BookingResponseDTO> getMyBookings(String userEmail) {
        log.debug("Fetching bookings userEmail={}", userEmail);
        return loadWithItems(() -> bookingRepository.findByUserEmail(userEmail))
                .stream()
                .map(this::toBuyerDTO)
                .collect(Collectors.toList());
    }

    // Phone-number lookup (most-recent first). One phone may have many
    // bookings; the caller decides how to render the list.
    public List<BookingResponseDTO> getByPhoneNumber(String phoneNumber) {
        log.debug("Fetching bookings phoneNumber={}", MsisdnMasking.mask(phoneNumber));
        return loadWithItems(() -> bookingRepository.findByPhoneNumberOrderByCreatedAtDesc(phoneNumber))
                .stream()
                .map(this::toDTO)
                .collect(Collectors.toList());
    }

    // Returns only CONFIRMED bookings for a phone number — excludes PENDING and
    // CANCELLED so customers see only paid, valid tickets.
    public List<BookingResponseDTO> getActiveByPhoneNumber(String phoneNumber) {
        return getActiveByPhoneNumber(phoneNumber, true);
    }

    /** @param forBuyer false when platform staff read someone else's number: masked, no QR. */
    public List<BookingResponseDTO> getActiveByPhoneNumber(String phoneNumber, boolean forBuyer) {
        log.debug("Fetching confirmed bookings phoneNumber={}", MsisdnMasking.mask(phoneNumber));
        return loadWithItems(() -> bookingRepository.findByPhoneNumberOrderByCreatedAtDesc(phoneNumber))
                .stream()
                .filter(b -> b.getStatus() == Booking.BookingStatus.CONFIRMED)
                .map(b -> toDTO(b, !forBuyer))
                .collect(Collectors.toList());
    }

    /**
     * {@link #getActiveByPhoneNumber} for an EVENT_ORGANIZER looking up someone
     * else's number: only bookings of events they own. Any organizer token used
     * to read every phone's tickets and QR codes, across every organizer.
     */
    public List<BookingResponseDTO> getActiveByPhoneNumberForOrganizer(String phoneNumber,
                                                                       UUID organizerUuid) {
        java.util.Objects.requireNonNull(organizerUuid, "organizerUuid");
        log.debug("Fetching confirmed bookings phoneNumber={} for organizerUuid={}",
                MsisdnMasking.mask(phoneNumber), organizerUuid);
        return loadWithItems(() -> bookingRepository
                        .findByPhoneNumberAndTenantUserUuidOrderByCreatedAtDesc(phoneNumber, organizerUuid))
                .stream()
                .filter(b -> b.getStatus() == Booking.BookingStatus.CONFIRMED)
                .map(b -> toDTO(b, true))
                .collect(Collectors.toList());
    }

    /**
     * The customer's own ticket wallet: CONFIRMED bookings for a phone number,
     * each enriched with its event and classified UPCOMING / LIVE / PAST.
     *
     * <p>Serves the PUBLIC {@code GET /bookings/public/phone/{phoneNumber}}, so
     * it maps to the PII-free {@link CustomerTicketDTO} rather than reusing
     * {@link #toDTO} — see that DTO for what is deliberately withheld.
     *
     * <p><b>One event lookup per DISTINCT event, not per booking.</b> A
     * customer with six tickets to the same festival costs one call, not six.
     * Failures are memoized too (a {@code null} is cached), so an event-service
     * outage costs at most one attempt per event rather than one per row —
     * without that, this endpoint would amplify an outage into a per-booking
     * retry storm against a service that is already struggling.
     *
     * @param filter the bucket to return, or {@code null} for all of them
     */
    public List<CustomerTicketDTO> getPublicTicketsByPhoneNumber(String phoneNumber, TicketWindow filter) {
        // Items loaded in loadWithItems' short transaction; the event lookups
        // below are remote calls and run after it has closed.
        List<Booking> confirmed = loadWithItems(() -> bookingRepository.findByPhoneNumberOrderByCreatedAtDesc(phoneNumber))
                .stream()
                .filter(b -> b.getStatus() == Booking.BookingStatus.CONFIRMED)
                .toList();
        log.debug("Public ticket lookup phoneNumber={} confirmed={} filter={}",
                MsisdnMasking.mask(phoneNumber), confirmed.size(), filter);

        // containsKey/put rather than computeIfAbsent: the latter does not cache
        // a null mapping, so a failed lookup would be retried for every booking
        // on that event.
        Map<UUID, EventLookupDTO> eventCache = new HashMap<>();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        List<CustomerTicketDTO> tickets = new ArrayList<>();
        for (Booking booking : confirmed) {
            UUID eventId = booking.getEventId();
            EventLookupDTO event = null;
            if (eventId != null) {
                if (!eventCache.containsKey(eventId)) {
                    eventCache.put(eventId, lookupEvent(eventId));
                }
                event = eventCache.get(eventId);
            }

            LocalDateTime start = event == null ? null : event.getStartDateTime();
            LocalDateTime end = event == null ? null : event.getEndDateTime();
            TicketWindow window = TicketWindow.classify(start, end, now);
            if (filter != null && window != filter) {
                continue;
            }

            tickets.add(CustomerTicketDTO.builder()
                    .id(booking.getId())
                    .confirmationNumber(booking.getConfirmationNumber())
                    .eventId(eventId)
                    .eventTitle(event == null ? null : event.getTitle())
                    .venue(event == null ? null : event.getVenue())
                    .startDateTime(start)
                    .endDateTime(end)
                    .window(window)
                    .live(window == TicketWindow.LIVE)
                    .totalAmount(booking.getTotalAmount())
                    .currency(booking.currencyOr(cellCurrency()))
                    // PUBLIC surface: attendee NAME only, never their contact.
                    .items(toItemDTOs(booking, false))
                    .createdAt(booking.getCreatedAt())
                    .build());
        }

        tickets.sort(TICKET_ORDER);
        return tickets;
    }

    /**
     * Runs a bookings query in a short read-only transaction and initialises
     * every result's LAZY {@code items} before it closes, so the caller maps
     * (QR rendering) and calls out with no connection held and no lazy load
     * left to fail. The first collection touched loads the items of up to
     * {@code hibernate.default_batch_fetch_size} bookings in ONE query, so a
     * list costs two statements however many bookings it holds (one more per
     * further 100). Not a fetch join, so it stays correct if the query is ever
     * paged.
     */
    private List<Booking> loadWithItems(java.util.function.Supplier<List<Booking>> query) {
        return Objects.requireNonNullElse(readTx.execute(status -> {
            List<Booking> bookings = query.get();
            bookings.forEach(b -> org.hibernate.Hibernate.initialize(b.getItems()));
            return bookings;
        }), List.of());
    }

    /**
     * Reading order for the ticket wallet: what the customer needs RIGHT NOW
     * first. Live events lead, then upcoming ones soonest-first (the next thing
     * you must show at a gate), then past ones most-recent-first (history, read
     * backwards). A ticket whose event could not be resolved has no start time
     * and sorts to the end of its bucket rather than jumping the queue.
     */
    private static final Comparator<CustomerTicketDTO> TICKET_ORDER = (a, b) -> {
        int byBucket = Integer.compare(a.getWindow().ordinal(), b.getWindow().ordinal());
        if (byBucket != 0) {
            // LIVE(1) must lead UPCOMING(0), so invert the declaration order.
            return a.getWindow() == TicketWindow.LIVE ? -1
                    : b.getWindow() == TicketWindow.LIVE ? 1 : byBucket;
        }
        LocalDateTime sa = a.getStartDateTime();
        LocalDateTime sb = b.getStartDateTime();
        if (sa == null || sb == null) {
            return sa == sb ? 0 : (sa == null ? 1 : -1);
        }
        return a.getWindow() == TicketWindow.PAST ? sb.compareTo(sa) : sa.compareTo(sb);
    };

    /**
     * Item projection with the scannable QR.
     *
     * @param includeAttendeeContact true on the AUTHENTICATED booking views
     *        (owner/admin/organizer-scoped), where the attendee's email/phone
     *        belong; false on the PUBLIC ones (magic-link, phone wallet), which
     *        get the attendee NAME only — the name is on the ticket face, the
     *        contact is PII an enumerating caller must not harvest.
     */
    private List<BookingItemDTO> toItemDTOs(Booking booking, boolean includeAttendeeContact) {
        return toItemDTOs(booking, includeAttendeeContact, false);
    }

    /**
     * @param staffView true when the reader is not the booking's buyer (an
     *        organizer or staff member): the ticket number is masked and the
     *        QR left out.
     */
    private List<BookingItemDTO> toItemDTOs(Booking booking, boolean includeAttendeeContact, boolean staffView) {
        return toItemDTOs(booking, includeAttendeeContact, staffView, false);
    }

    /**
     * @param withAnswers true on the reads a person makes of a booking they may
     *        see answers on (the buyer's own, the organizer's and staff's):
     *        never the public views, the S2S read or a confirm/cancel answer.
     */
    private List<BookingItemDTO> toItemDTOs(Booking booking, boolean includeAttendeeContact, boolean staffView,
                                            boolean withAnswers) {
        // A ticket number is the gate credential: anyone but its buyer, holder
        // or the gate (staff, an organizer) gets it masked and no QR.
        boolean masked = staffView;
        return booking.getItems() == null
                ? List.of()
                : booking.getItems().stream()
                        .map(i -> BookingItemDTO.builder()
                                .bookingItemId(includeAttendeeContact ? i.getId() : null)
                                .seatId(i.getSeatId())
                                .categoryId(i.getCategoryId())
                                .categoryName(i.getCategoryName())
                                .rowLabel(i.getRowLabel())
                .seatKey(i.getSeatKey())
                .seatSection(i.getSeatingSection())
                .seatLabel(i.isSeated() ? i.placeText() : null)
                .seatGates(i.isSeated() ? i.getSeatingGates() : null)
                .gateLabel(i.isSeated() ? i.gateText() : null)
                                .seatNumber(i.getSeatNumber())
                                .priceAtBooking(i.getPriceAtBooking())
                                .priceTierName(i.getPriceTierName())
                                .fareType(i.getFareType())
                                .fareName(i.getFareName())
                            .discountAmount(i.getDiscountAmount())
                                .ticketNumber(masked ? TicketNumbers.forDisplay(i.getTicketNumber()) : i.getTicketNumber())
                                .qrCode(masked ? null : qrCodeGenerator.toDataUri(i.getTicketNumber()))
                                .attendeeName(i.getAttendeeName())
                                .attendeeEmail(includeAttendeeContact ? i.getAttendeeEmail() : null)
                                .attendeePhone(includeAttendeeContact ? i.getAttendeePhone() : null)
                                .answers(withAnswers ? openAnswers(i) : null)
                                .addOns(addOnsOf(i))
                                .assignedNumber(i.getAssignedNumber())
                                .numberLabel(i.getNumberLabel())
                                .build())
                        .collect(Collectors.toList());
    }

    public BookingResponseDTO getBookingById(UUID bookingId, String userEmail) {
        return getBookingById(bookingId, userEmail, false);
    }

    public BookingResponseDTO getBookingById(UUID bookingId, String userEmail, boolean isAdmin) {
        log.debug("Fetching booking bookingId={} userEmail={} isAdmin={}", bookingId, userEmail, isAdmin);
        Booking booking = bookingRepository.findByIdWithItems(bookingId)
                .orElseThrow(() -> {
                    log.warn("Booking lookup failed, not found bookingId={}", bookingId);
                    return new NotFoundException("Booking not found");
                });

        boolean owner = booking.getUserEmail() != null && booking.getUserEmail().equals(userEmail);
        if (!isAdmin && !owner) {
            log.warn("Booking access denied bookingId={} requesterEmail={} ownerEmail={}",
                    bookingId, userEmail, booking.getUserEmail());
            throw new org.springframework.security.access.AccessDeniedException("Access denied");
        }

        return toDTO(booking, !owner, true);
    }

    /**
     * A booking for a sibling service ({@code GET /bookings/internal/{id}},
     * behind the internal token): exactly as stored, never masked. Services are
     * not people reading a screen, and a sibling acts on the number itself.
     */
    public BookingResponseDTO getBookingForService(UUID bookingId) {
        Booking booking = bookingRepository.findByIdWithItems(bookingId)
                .orElseThrow(() -> new NotFoundException("Booking not found"));
        return toDTO(booking, false);
    }

    /**
     * Owner-scoped lookup by confirmation number. Mirrors the ownership pattern
     * of {@link #getBookingById(UUID, String, boolean)} but keyed by the
     * confirmation number and fail-quiet: a CUSTOMER who does not own the
     * booking gets a 404 ({@link NotFoundException}), NOT a 403 — the
     * confirmation number is a low-entropy identifier printed on tickets, so a
     * distinct "exists but forbidden" response would let a non-owner confirm
     * that a given confirmation number is real. Platform staff
     * ({@code isAdmin=true}) bypass the ownership check for support.
     *
     * @param callerEmail    the caller's JWT email (principal); may be null
     * @param callerPhoneE164 the caller's JWT phone already canonicalised to
     *                        E.164 by the controller; may be null
     */
    public BookingResponseDTO getByConfirmationNumber(String confirmationNumber,
                                                      String callerEmail,
                                                      String callerPhoneE164,
                                                      boolean isAdmin) {
        return getByConfirmationNumber(confirmationNumber, callerEmail, callerPhoneE164, isAdmin, null);
    }

    /**
     * As above, plus the organizer scope: an EVENT_ORGANIZER
     * ({@code organizerUuid} non-null) also sees a booking of an event they
     * own, matched on the booking's {@code tenantUserUuid}. Any other booking
     * is the same 404 a non-owner customer gets, so an organizer cannot use
     * this to learn which confirmation numbers exist elsewhere.
     */
    public BookingResponseDTO getByConfirmationNumber(String confirmationNumber,
                                                      String callerEmail,
                                                      String callerPhoneE164,
                                                      boolean isAdmin,
                                                      UUID organizerUuid) {
        log.debug("Fetching booking by confirmation confirmation={} isAdmin={} organizer={}",
                confirmationNumber, isAdmin, organizerUuid != null);
        Booking booking = bookingRepository.findByConfirmationNumberWithItems(confirmationNumber)
                .orElseThrow(() -> {
                    log.warn("Booking lookup by confirmation failed, not found confirmation={}",
                            confirmationNumber);
                    return new NotFoundException("Booking not found");
                });

        boolean owner = ownedByCaller(booking, callerEmail, callerPhoneE164);
        if (!isAdmin && !owner && !organizesBookingEvent(booking, organizerUuid)) {
            // 404, not 403: don't reveal that this confirmation number exists to
            // a caller who doesn't own the booking.
            log.warn("Booking confirmation lookup denied — caller not owner confirmation={} bookingId={}",
                    confirmationNumber, booking.getId());
            throw new NotFoundException("Booking not found");
        }

        return toDTO(booking, !owner, true);
    }

    /** True when {@code organizerUuid} owns the booking's event. A null on either side is false. */
    private static boolean organizesBookingEvent(Booking booking, UUID organizerUuid) {
        return organizerUuid != null && organizerUuid.equals(booking.getTenantUserUuid());
    }

    /**
     * True when the JWT-identified caller owns {@code booking}. Email match
     * mirrors {@link #getBookingById(UUID, String, boolean)} (exact equals on
     * the booking's stored userEmail). Phone match is the fallback for guest
     * bookings that carry no email — both sides are compared in canonical E.164
     * (the booking's phone is stored normalised at creation; the caller's is
     * normalised by the controller before it reaches here).
     */
    private boolean ownedByCaller(Booking booking, String callerEmail, String callerPhoneE164) {
        if (callerEmail != null && !callerEmail.isBlank()
                && callerEmail.equals(booking.getUserEmail())) {
            return true;
        }
        return callerPhoneE164 != null && !callerPhoneE164.isBlank()
                && callerPhoneE164.equals(booking.getPhoneNumber());
    }

    /**
     * Public lookup by id — same shape as {@link #getByConfirmationNumber} but
     * keyed by the booking's UUID. NO ownership check (the UUID is the bearer
     * credential, same model as the public {@code GET /bookings/confirmation/}
     * and the hosted ticket-QR endpoint). Distinct from the JWT-gated
     * {@link #getBookingById(UUID, String, boolean)} above which does scope by
     * owner email — that one stays as-is for the authenticated lookup.
     */
    public PublicBookingResponseDTO getBookingByIdPublic(UUID bookingId) {
        log.debug("Public fetch by id bookingId={}", bookingId);
        Booking booking = bookingRepository.findByIdWithItems(bookingId)
                .orElseThrow(() -> {
                    log.warn("Public booking lookup by id failed, not found bookingId={}", bookingId);
                    return new com.innbucks.bookingservice.exception.NotFoundException("Booking not found");
                });
        // Closed behind app.booking.id-links once clients poll by token: the
        // id is on staff screens and in logs. Refused exactly like an unknown id.
        if (!idLinks.allows(booking)) {
            log.info("Public booking lookup by id refused, id links closed for it bookingId={}", bookingId);
            throw new com.innbucks.bookingservice.exception.NotFoundException("Booking not found");
        }
        // A sales agent keeps the id of an online sale (POST /payments takes
        // it), and its tickets are the buyer's alone: by id the view still says
        // how the sale stands, and shows no ticket (IdLinkPolicy.opensTickets).
        return toPublicDTO(booking, booking.getSoldByAgentId() == null);
    }

    /**
     * The same PII-free view, by the booking's link token (V31): the buyer's
     * checkout poll and magic-link view. The token is never logged.
     */
    public PublicBookingResponseDTO getBookingByTokenPublic(String viewToken) {
        if (!com.innbucks.bookingservice.service.LinkTokens.isWellFormed(viewToken)) {
            throw new com.innbucks.bookingservice.exception.NotFoundException("Booking not found");
        }
        return toPublicDTO(bookingRepository.findByLinkTokenWithItems(viewToken)
                .orElseThrow(() -> new com.innbucks.bookingservice.exception.NotFoundException("Booking not found")),
                true);
    }

    /**
     * PII-free projection for the public {@code GET /bookings/public/{id}}
     * lookup. Drops userEmail / phoneNumber / tenantUserUuid / pointsUsed /
     * cashAmount / updatedAt vs {@link #toDTO}; keeps the tickets (+ QR) so a
     * magic-link view can still render the e-tickets.
     *
     * @param withTickets false leaves every ticket number and QR out, as for an
     *        unpaid booking: a sales agent's sale read by its id
     */
    private PublicBookingResponseDTO toPublicDTO(Booking booking, boolean withTickets) {
        // The ticket number + QR are the gate-entry credential. Only a CONFIRMED
        // (paid) booking may expose them: a PENDING (unpaid, still-held) or
        // CANCELLED booking still renders publicly (status, amount, seats) but
        // withholds the scannable credential, so an unpaid/void booking can never
        // produce a live ticket via the by-UUID magic link. Mirrors the CONFIRMED
        // gate already enforced by TicketController / the ticket-scan path.
        boolean showTickets = withTickets && booking.getStatus() == Booking.BookingStatus.CONFIRMED;
        List<BookingItemDTO> itemDTOs = booking.getItems() == null
                ? List.of()
                : booking.getItems().stream()
                  .map(i -> BookingItemDTO.builder()
                            .seatId(i.getSeatId())
                            .categoryId(i.getCategoryId())
                            .categoryName(i.getCategoryName())
                            .rowLabel(i.getRowLabel())
                .seatKey(i.getSeatKey())
                .seatSection(i.getSeatingSection())
                .seatLabel(i.isSeated() ? i.placeText() : null)
                .seatGates(i.isSeated() ? i.getSeatingGates() : null)
                .gateLabel(i.isSeated() ? i.gateText() : null)
                            .seatNumber(i.getSeatNumber())
                            .priceAtBooking(i.getPriceAtBooking())
                            .priceTierName(i.getPriceTierName())
                            .fareType(i.getFareType())
                            .fareName(i.getFareName())
                            .discountAmount(i.getDiscountAmount())
                            .ticketNumber(showTickets ? i.getTicketNumber() : null)
                            .qrCode(showTickets ? qrCodeGenerator.toDataUri(i.getTicketNumber()) : null)
                            // Name only — public view; attendee contact stays server-side.
                            .attendeeName(i.getAttendeeName())
                            .build())
                  .collect(Collectors.toList());

        return PublicBookingResponseDTO.builder()
                .id(booking.getId())
                .eventId(booking.getEventId())
                .confirmationNumber(booking.getConfirmationNumber())
                .status(booking.getStatus())
                .totalAmount(booking.getTotalAmount())
                .currency(booking.currencyOr(cellCurrency()))
                .items(itemDTOs)
                .createdAt(booking.getCreatedAt())
                .expiresAt(booking.getExpiresAt())
                .build();
    }

    @Transactional
    public BookingResponseDTO cancelBooking(UUID bookingId, String userEmail) {
        return cancelBooking(bookingId, userEmail, false);
    }

    @Transactional
    public BookingResponseDTO cancelBooking(UUID bookingId, String userEmail, boolean isAdmin) {
        log.info("Cancelling booking bookingId={} userEmail={} isAdmin={}", bookingId, userEmail, isAdmin);
        Booking booking = lockWithItems(bookingId, "Cancel");

        if (!isAdmin && (booking.getUserEmail() == null || !booking.getUserEmail().equals(userEmail))) {
            log.warn("Cancel rejected, access denied bookingId={} requesterEmail={} ownerEmail={}",
                    bookingId, userEmail, booking.getUserEmail());
            throw new org.springframework.security.access.AccessDeniedException("Access denied");
        }

        if (booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            log.warn("Cancel rejected, booking already confirmed bookingId={}", bookingId);
            throw new BookingConflictException(
                    "We can't cancel this confirmed booking — payment has already been processed. Please contact support if you need a refund."
            );
        }

        if (booking.getStatus() == Booking.BookingStatus.CANCELLED) {
            log.warn("Cancel rejected, booking already cancelled bookingId={}", bookingId);
            throw new BookingConflictException("This booking is already cancelled.");
        }

        // A payment instrument may still be live (extend-hold stamped how long
        // the last one stays payable). Cancelling now would release the
        // tickets under it, and a payment landing afterwards is money taken
        // with the stock gone. Refused until the window closes; the hold then
        // expires by itself if nobody pays. Read under the row lock, which
        // extend-hold takes too, so the stamp cannot move between this check
        // and the write below.
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime paymentOpenUntil = booking.getPaymentOpenUntil();
        if (paymentOpenUntil != null && paymentOpenUntil.isAfter(now)) {
            long retryAfterSeconds = secondsUntil(now, paymentOpenUntil);
            log.warn("Cancel rejected, a payment may still land bookingId={} paymentOpenUntil={} retryAfterSeconds={}",
                    bookingId, paymentOpenUntil, retryAfterSeconds);
            throw new ApiProblemException(HttpStatus.CONFLICT, PAYMENT_IN_PROGRESS, PAYMENT_IN_PROGRESS_MESSAGE,
                    Map.of("retryAfterSeconds", retryAfterSeconds));
        }

        booking.setStatus(Booking.BookingStatus.CANCELLED);
        // A late payment may still resurrect it (CancelReason). A SUPER_ADMIN
        // cancelling someone's PENDING booking here is recorded the same way:
        // nobody has paid, so a payment that does land should get its ticket.
        booking.setCancelReason(Booking.CancelReason.CUSTOMER_CANCELLED);
        booking.setExpiresAt(null); // hold no longer applicable
        bookingRepository.save(booking);

        // Return the held tickets to their category counters. Runs once: a
        // booking can only transition PENDING -> CANCELLED here (the guards
        // above reject an already-CANCELLED booking, read under the row lock),
        // so no double-release.
        stockLedger.release(booking, false);

        eventPublisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));

        log.info("Booking cancelled bookingId={} userEmail={}", bookingId, userEmail);
        return toDTO(booking);
    }

    /**
     * SUPER_ADMIN reversal of a CONFIRMED booking — admin refund, no-show, or
     * (once veengu real payments land) a money-transfer failure that arrives
     * after the booking was already CONFIRMED. Restores the event's stored
     * {@code availableTickets} via event-service so the seats return to the
     * available pool, then flips the booking to CANCELLED.
     *
     * <p>The release call is idempotent per booking via
     * {@link Booking#isAvailabilityReleased()}: a successful release flips the
     * flag, so a retried reversal short-circuits the release and never
     * double-credits. If the release call fails (event-service unreachable
     * mid-call), the booking is NOT marked CANCELLED — the admin retries the
     * same call until release succeeds, then the state transition lands.
     *
     * <p><b>No transaction is open during the event-service call.</b> It used
     * to run inside this method's {@code @Transactional}, holding a pooled
     * connection for as long as event-service took to answer. Now:
     * <ol>
     *   <li>a short read-only transaction loads and validates the booking (404 /
     *       409 exactly as before) and remembers its {@code @Version};</li>
     *   <li>the release call runs with no transaction — on failure nothing has
     *       been written, as before;</li>
     *   <li>one write transaction LOCKS the booking row (before any counter
     *       row, the order {@link StockLedger} documents), refuses with the
     *       same {@code ObjectOptimisticLockingFailureException} the old
     *       commit-time version check threw if ANY change landed since step 1
     *       (a 409 now), then releases the category counters, sets the flag,
     *       flips to CANCELLED and publishes {@code BookingCancelled}.</li>
     * </ol>
     * The version check is what keeps this as strong as the single transaction
     * was: that one read the row without a lock too, and its only protection
     * against a concurrent change between the read and the write was the
     * optimistic version on the UPDATE. Step 3 applies the same comparison
     * against the version step 1 read, so a reversal racing a reversal (or
     * anything else that bumps the version) still loses with the same
     * exception, and the window in which a successful remote release can be
     * left without its local flip is unchanged: the same rare manual-fix case
     * the comment below describes.
     */
    // ---- Box office (V35) ---------------------------------------------------

    static final String NOT_A_CASH_SALE = "NOT_A_CASH_SALE";
    static final String ALREADY_VOIDED = "ALREADY_VOIDED";
    static final String TICKET_SCANNED = "TICKET_SCANNED";
    static final String EVENT_STARTED = "EVENT_STARTED";

    /**
     * The second half of a box office sale: the booking {@link
     * #createBoxOfficeBooking} just made becomes CONFIRMED, paid in CASH,
     * stamped with its seller, under its row lock. {@link #markConfirmed} is
     * the online confirm's own, so the tickets, numbers and messages are
     * exactly an online sale's (and a sales agent's commission is stamped
     * there). Answers the seller's (staff) view. The seller was stamped at
     * insert (V36); a booking that somehow carries none gets this one.
     */
    BookingResponseDTO confirmBoxOfficeSale(UUID bookingId, UUID sellerUserUuid, String sellerName) {
        return Objects.requireNonNull(txTemplate.execute(status -> {
            Booking booking = lockWithItems(bookingId, "Box office sale");
            if (booking.getStatus() != Booking.BookingStatus.PENDING) {
                log.warn("Box office sale not confirmable bookingId={} status={}", bookingId, booking.getStatus());
                throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
            }
            if (booking.getSoldByUserUuid() == null) {
                booking.setSoldByUserUuid(sellerUserUuid);
                booking.setSoldByName(sellerName);
            }
            booking.setPaymentRail(PaymentMethods.CASH);
            markConfirmed(booking, null);
            log.info("Box office sale bookingId={} seller={} total={}", bookingId, sellerUserUuid,
                    booking.getTotalAmount());
            return toDTO(booking, true, false);
        }));
    }

    /**
     * Voids a box office cash sale: CANCELLED with CASH_VOIDED, its tickets no
     * longer admit, its stock, add-ons and promo use go back on sale, and its
     * assigned numbers stay with it (never reused). Only the event's organizer
     * (anyone else gets the same 404 as an unknown booking), only a cash sale,
     * only before the event starts and before any of its tickets is scanned.
     *
     * <p>Shaped like {@link #reverseConfirmedBooking}: read, then the remote
     * calls with no transaction open (the event's start, asked live through
     * {@code eventStart}, which fails CLOSED; event-service's availability
     * release), then one write transaction under the booking row's lock that
     * re-checks what it decided on. The tickets are locked there too, before
     * the scan check, so a scan racing the void either lands first (and the
     * void is refused) or finds the ticket inactive (the scan's claim requires
     * {@code is_active}, which the status change clears).
     */
    BookingResponseDTO voidCashSale(UUID bookingId, UUID callerOrganizerUuid, UUID actorUserUuid,
                                    String actorName, String reason,
                                    java.util.function.Function<UUID, LocalDateTime> eventStart) {
        Booking snapshot = readTx.execute(status -> bookingRepository.findByIdWithItems(bookingId)
                .orElseThrow(() -> new NotFoundException("Booking not found")));
        if (callerOrganizerUuid == null || !callerOrganizerUuid.equals(snapshot.getTenantUserUuid())) {
            throw new NotFoundException("Booking not found");
        }
        requireVoidable(snapshot);
        LocalDateTime start = eventStart.apply(snapshot.getEventId());
        if (start != null && !LocalDateTime.now(ZoneOffset.UTC).isBefore(start)) {
            throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_STARTED,
                    "The event has started, so this sale can't be voided.");
        }
        if (!snapshot.isAvailabilityReleased()) {
            releaseEventAvailability(snapshot);
        }
        BookingResponseDTO voided = txTemplate.execute(status -> {
            Booking booking = bookingRepository.lockById(bookingId)
                    .orElseThrow(() -> new NotFoundException("Booking not found"));
            if (!Objects.equals(booking.getVersion(), snapshot.getVersion())) {
                throw new ObjectOptimisticLockingFailureException(Booking.class, bookingId);
            }
            if (bookingItemRepository.lockByBookingId(bookingId).stream().anyMatch(i -> i.getRedeemedAt() != null)) {
                throw ticketScanned();
            }
            Hibernate.initialize(booking.getItems());
            if (!booking.isAvailabilityReleased()) {
                stockLedger.release(booking, true);
                booking.setAvailabilityReleased(true);
            }
            booking.setStatus(Booking.BookingStatus.CANCELLED);
            booking.setCancelReason(Booking.CancelReason.CASH_VOIDED);
            booking.setVoidedByUserUuid(actorUserUuid);
            booking.setVoidedByName(actorName);
            booking.setVoidedAt(LocalDateTime.now(ZoneOffset.UTC));
            booking.setVoidReason(reason);
            bookingRepository.save(booking);
            eventPublisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));
            return toDTO(booking, true, false);
        });
        log.info("Box office sale voided bookingId={} actor={}", bookingId, actorUserUuid);
        return voided;
    }

    private static void requireVoidable(Booking booking) {
        if (booking.getSoldByUserUuid() == null || !PaymentMethods.CASH.equals(booking.getPaymentRail())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, NOT_A_CASH_SALE,
                    "Only a box office cash sale can be voided.");
        }
        if (booking.getStatus() == Booking.BookingStatus.CANCELLED
                && booking.getCancelReason() == Booking.CancelReason.CASH_VOIDED) {
            throw new ApiProblemException(HttpStatus.CONFLICT, ALREADY_VOIDED, "This sale has already been voided.");
        }
        if (booking.getStatus() != Booking.BookingStatus.CONFIRMED) {
            throw new ApiProblemException(HttpStatus.CONFLICT, NOT_A_CASH_SALE,
                    "Only a box office cash sale can be voided.");
        }
        if (booking.getItems() != null && booking.getItems().stream().anyMatch(i -> i.getRedeemedAt() != null)) {
            throw ticketScanned();
        }
    }

    private static ApiProblemException ticketScanned() {
        return new ApiProblemException(HttpStatus.CONFLICT, TICKET_SCANNED,
                "A ticket of this sale has already been scanned, so the sale can't be voided.");
    }

    public BookingResponseDTO reverseConfirmedBooking(UUID bookingId, String adminEmail) {
        log.info("Reversing confirmed booking bookingId={} adminEmail={}", bookingId, adminEmail);
        Booking snapshot = readTx.execute(status -> {
            Booking booking = bookingRepository.findByIdWithItems(bookingId)
                    .orElseThrow(() -> {
                        log.warn("Reverse failed, booking not found bookingId={}", bookingId);
                        return new NotFoundException("Booking not found");
                    });
            if (booking.getStatus() != Booking.BookingStatus.CONFIRMED) {
                // Caller can only reverse a CONFIRMED booking. PENDING uses /cancel;
                // already-CANCELLED is a no-op the caller shouldn't be hitting.
                log.warn("Reverse rejected, booking not confirmed bookingId={} status={}",
                        bookingId, booking.getStatus());
                throw new BookingConflictException(
                        "This booking can't be reversed at its current stage. Only CONFIRMED bookings can be reversed.");
            }
            return booking;
        });

        if (!snapshot.isAvailabilityReleased()) {
            // Event-service release FIRST (remote, may throw → admin retries
            // with nothing yet mutated), with no transaction open. Then, in the
            // write transaction below, the local category-counter release. Both
            // guarded by the one-shot availabilityReleased flag.
            // Known rare edge: if the write transaction failed after the remote
            // release succeeded, a retry would hit the event-service over-cap
            // clamp; that's a manual-fix case for this rare admin path (a
            // follow-up can add a per-booking release ledger to make both
            // idempotent).
            releaseEventAvailability(snapshot); // throws on failure → admin retries → no partial state
        } else {
            log.info("Skipping release call, already released bookingId={}", bookingId);
        }

        BookingResponseDTO reversed = txTemplate.execute(status -> {
            Booking booking = bookingRepository.lockById(bookingId)
                    .orElseThrow(() -> new NotFoundException("Booking not found"));
            if (!Objects.equals(booking.getVersion(), snapshot.getVersion())) {
                // Changed since the read above — the same refusal the old
                // single transaction's version-checked UPDATE gave. Compared
                // under the row lock, so nothing can change it between this
                // check and the write below.
                log.warn("Reverse lost a race, booking changed during the release call bookingId={}", bookingId);
                throw new ObjectOptimisticLockingFailureException(Booking.class, bookingId);
            }
            Hibernate.initialize(booking.getItems());
            if (!booking.isAvailabilityReleased()) {
                stockLedger.release(booking, true);
                booking.setAvailabilityReleased(true);
            }
            booking.setStatus(Booking.BookingStatus.CANCELLED);
            // Never resurrected: the money is being returned.
            booking.setCancelReason(Booking.CancelReason.ADMIN_REVERSED);
            bookingRepository.save(booking);

            eventPublisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));
            // Rendered before the commit, as it always was, so the response is
            // unchanged (updatedAt is still the value read, not the flush's).
            return toDTO(booking);
        });

        log.info("Booking reversed bookingId={} adminEmail={}", bookingId, adminEmail);
        return reversed;
    }

    private void releaseEventAvailability(Booking booking) {
        EventServiceClient client = eventClientProvider == null
                ? null : eventClientProvider.getIfAvailable();
        if (client == null) {
            throw new DependencyUnavailableException("event-service client unavailable; cannot release availability");
        }
        int count = booking.placeCount();
        if (count <= 0) {
            // Nothing was consumed (no items) — nothing to release. Idempotent no-op.
            return;
        }
        ApiResult<AvailabilityResponseDTO> envelope =
                client.releaseAvailability(booking.getEventId(), count, eventInternalToken);
        AvailabilityResponseDTO data = envelope == null ? null : envelope.getData();
        if (data == null) {
            // Fallback returned null payload (circuit open / event-service down).
            // Do NOT flip the idempotency flag — retry must call event-service again.
            throw new DependencyUnavailableException("event-service rejected/skipped release"
                    + (envelope == null ? "" : ": " + envelope.getMessage()));
        }
        log.info("Released event availability eventId={} released={} remaining={}",
                booking.getEventId(), count, data.getAvailableTickets());
    }

    /**
     * Extend a PENDING booking's seat hold to AT LEAST {@code holdUntil} —
     * called S2S by payment-service just before it mints EVERY payment
     * instrument (an InnBucks code, an EcoCash prompt, a card checkout), so
     * the hold provably outlives what the customer is about to pay with. Never
     * SHORTENS a hold: {@code expiresAt = max(expiresAt, holdUntil)}.
     *
     * <p><b>The payment window.</b> The same call stamps
     * {@code paymentOpenUntil = max(existing, holdUntil)}: because payment-service
     * asks before every instrument, a stamp in the future reliably means "a
     * payment may still land", which is what the customer cancel refuses on.
     *
     * <p><b>Two caps, both refusals, never clamps.</b> A 409 here makes
     * payment-service refuse the payment before anything is minted, so the
     * customer rebooks with no money moved. Clamping the hold and answering 200
     * would let payment-service mint an instrument that outlives the hold —
     * the paid-but-no-ticket hole these caps exist to keep closed.
     * <ul>
     *   <li>{@code holdUntil} more than {@code app.booking.max-hold-extension}
     *       (PT45M) from now: a sanity bound above the longest rail (card, 33
     *       min). Counted {@code max_per_call}, logged at WARN, alerted
     *       ({@code HoldExtensionRefused}): a rail's TTL went up without this.
     *       Checked first, because it is a property of the request alone: a
     *       misconfigured rail on a booking that is also old must still show
     *       up as the config fault it is.</li>
     *   <li>{@code holdUntil} past {@code created_at +
     *       app.booking.max-total-hold} (PT60M, D26): stops a hold being
     *       renewed for ever by re-minting codes without paying. Counted
     *       {@code max_total}.</li>
     * </ul>
     *
     * <p><b>No payment starts once sales have closed</b> (event-service V22).
     * Before the lock, with no transaction open, a PENDING booking's event is
     * asked for its sales window: {@code SALES_CLOSED} is 409
     * {@code SALES_CLOSED} and {@code ENDED} is 409 {@code EVENT_ENDED}, which
     * payment-service shows in words and mints nothing for. A payment already
     * started before the cut-off is honoured: confirm never asks. When
     * event-service cannot answer the extension goes ahead (counted on
     * {@code booking.hold.sales_window_unchecked}): the booking was admitted
     * while on sale, so the most that slips is a payment started within one
     * hold of the cut-off, while failing closed would stop every payment
     * whenever event-service blips.
     *
     * <p>The booking row is then locked ({@link #lockWithItems}), so the
     * extension serialises with the expiry sweep, a cancel and a confirm. A
     * hold whose {@code expiresAt} has passed but which is still PENDING is
     * extended: its tickets stay claimed until the sweep commits, and confirm
     * honours it too. One the sweep has already cancelled is refused as not
     * PENDING (409), as is a CONFIRMED one.
     */
    public BookingResponseDTO extendHold(UUID bookingId, LocalDateTime holdUntil) {
        Objects.requireNonNull(holdUntil, "holdUntil");
        requireSalesStillOpenForPayment(bookingId);
        return TransactionPhases.inTransaction(txTemplate, () -> extendHoldLocked(bookingId, holdUntil));
    }

    /**
     * The sales-window half of {@link #extendHold}, with no transaction open.
     * Only a PENDING booking is asked about: anything else is refused by the
     * locked phase in its own words, and an unknown id is its 404.
     */
    private void requireSalesStillOpenForPayment(UUID bookingId) {
        Booking booking = bookingRepository.findById(bookingId).orElse(null);
        if (booking == null || booking.getStatus() != Booking.BookingStatus.PENDING
                || booking.getEventId() == null) {
            return;
        }
        UUID eventId = booking.getEventId();
        EventSalesWindowDTO window = fetchSalesWindow(eventId);
        if (window == null || window.getStatus() == null) {
            log.warn("Hold extension allowed without the sales window: event-service could not answer "
                    + "bookingId={} eventId={}", bookingId, eventId);
            BookingMetrics m = metrics;
            if (m != null) {
                m.holdSalesWindowUnchecked();
            }
            return;
        }
        switch (window.getStatus()) {
            case EventSalesWindowDTO.SALES_CLOSED -> {
                log.info("Hold extension refused, ticket sales have closed bookingId={} eventId={} salesEndUtc={}",
                        bookingId, eventId, window.getSalesEndDateTime());
                recordHoldExtensionRefused(BookingMetrics.HoldExtensionRefusal.SALES_CLOSED);
                throw salesClosed(window);
            }
            case EventSalesWindowDTO.CANCELLED -> {
                // No payment starts for a cancelled event (TIC-58): it would only
                // become a refund owed.
                log.info("Hold extension refused, the event was cancelled bookingId={} eventId={}", bookingId, eventId);
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, EVENT_CANCELLED_MESSAGE, Map.of());
            }
            case EventSalesWindowDTO.ENDED -> {
                log.info("Hold extension refused, the event has ended bookingId={} eventId={}", bookingId, eventId);
                recordHoldExtensionRefused(BookingMetrics.HoldExtensionRefusal.EVENT_ENDED);
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, EVENT_ENDED_MESSAGE, Map.of());
            }
            default -> {
                // ON_SALE, and everything else: a booking made while on sale
                // keeps its chance to pay unless sales have closed or the event
                // is over (an unpublished event's holds simply lapse). That
                // includes SALES_PAUSED (TIC-37): a pause stops NEW bookings,
                // and a buyer already holding tickets may still pay for them.
            }
        }
    }

    private BookingResponseDTO extendHoldLocked(UUID bookingId, LocalDateTime holdUntil) {
        Booking booking = lockWithItems(bookingId, "Extend hold");
        if (booking.getStatus() != Booking.BookingStatus.PENDING) {
            log.warn("Hold extension refused, booking not pending bookingId={} status={}",
                    bookingId, booking.getStatus());
            throw new BookingConflictException(
                    "This booking's seat hold can no longer be extended — it's not in a PENDING state.");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        // Defence-in-depth on top of the DTO's @Future. Bean validation runs
        // only on the @Valid-bound controller call; a past timestamp from any
        // other caller is a bug to fail loudly on, not a quiet no-op.
        if (holdUntil.isBefore(now)) {
            throw new BadRequestException("holdUntil must be in the future.");
        }
        LocalDateTime perCallBound = now.plus(maxHoldExtension);
        if (holdUntil.isAfter(perCallBound)) {
            log.warn("Hold extension refused, more than {} from now — has a payment rail's TTL been raised "
                            + "above app.booking.max-hold-extension? bookingId={} holdUntil={} bound={}",
                    maxHoldExtension, bookingId, holdUntil, perCallBound);
            recordHoldExtensionRefused(BookingMetrics.HoldExtensionRefusal.MAX_PER_CALL);
            throw holdNoLongerExtendable();
        }
        // created_at is stamped by @PrePersist on every booking; a row without
        // one cannot be measured against the cap, so it fails closed.
        LocalDateTime totalCap = booking.getCreatedAt() == null ? null : booking.getCreatedAt().plus(maxTotalHold);
        if (totalCap == null || holdUntil.isAfter(totalCap)) {
            log.info("Hold extension refused, past {} from booking bookingId={} createdAt={} holdUntil={}",
                    maxTotalHold, bookingId, booking.getCreatedAt(), holdUntil);
            recordHoldExtensionRefused(BookingMetrics.HoldExtensionRefusal.MAX_TOTAL);
            throw holdNoLongerExtendable();
        }

        boolean changed = false;
        if (booking.getExpiresAt() == null || booking.getExpiresAt().isBefore(holdUntil)) {
            log.info("Extending seat hold bookingId={} from={} to={}{}", bookingId, booking.getExpiresAt(),
                    holdUntil, booking.getExpiresAt() != null && booking.getExpiresAt().isBefore(now)
                            ? " (the hold had lapsed; the sweep had not cancelled it)" : "");
            booking.setExpiresAt(holdUntil);
            changed = true;
        }
        if (booking.getPaymentOpenUntil() == null || booking.getPaymentOpenUntil().isBefore(holdUntil)) {
            booking.setPaymentOpenUntil(holdUntil);
            changed = true;
        }
        if (changed) {
            booking = bookingRepository.save(booking);
        }
        return toDTO(booking);
    }

    /**
     * The 409 every refused extension answers. payment-service maps a 409
     * here to "Your booking has expired" and mints nothing; the wording is
     * the one the lapsed-hold refusal always used.
     */
    private BookingConflictException holdNoLongerExtendable() {
        return new BookingConflictException(
                "Your seat reservation has expired. Please start a new booking and complete payment within "
                        + holdTtlMinutes + " minutes.");
    }

    private void recordHoldExtensionRefused(BookingMetrics.HoldExtensionRefusal reason) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.holdExtensionRefused(reason);
        }
    }

    /** Whole seconds from {@code now} until {@code until}, rounded up (until is after now). */
    static long secondsUntil(LocalDateTime now, LocalDateTime until) {
        Duration left = Duration.between(now, until);
        return left.getNano() > 0 ? left.getSeconds() + 1 : left.getSeconds();
    }

    public BookingResponseDTO confirmBooking(UUID bookingId) {
        return confirmBooking(bookingId, null);
    }

    /**
     * Confirm a booking once its payment has landed (S2S, payment-service).
     *
     * <p><b>No method-level transaction.</b> A confirm that finds the booking
     * cancelled may resurrect it, and resurrecting asks seat-service first —
     * with no transaction open, so a pooled connection is never held across
     * that call. Each phase therefore runs in a transaction of its own:
     * <ol>
     *   <li>under the booking row's lock: a PENDING booking is confirmed and
     *       committed right there (one transaction, exactly as before); a
     *       CONFIRMED one is replayed; a CANCELLED one whose
     *       {@link Booking.CancelReason} is resurrectable is handed on, with
     *       the tickets it needs; any other CANCELLED one is refused 409;</li>
     *   <li>with no transaction: seat-service is asked whether each of those
     *       categories still exists. One answered with no data is refused
     *       (409); seat-service unreachable is a 503 — and so, today, is a
     *       deleted category, whose 404 the Feign fallback reports as an
     *       outage (see {@link #requireCategoriesStillExist}). Either way
     *       payment-service keeps the payment and retries the confirm;</li>
     *   <li>under the booking row's lock again: the tickets are re-claimed
     *       with the same guarded claim a new booking uses, in the canonical
     *       category order ({@link StockLedger}), and the booking is
     *       CONFIRMED. A claim that fails (sold out since) rolls the whole
     *       thing back and answers 409. A booking another confirm resurrected
     *       in the meantime is replayed (no second claim, no second
     *       {@code BookingConfirmed}); one that changed in any other way —
     *       resurrected and then reversed — is refused 409 with nothing
     *       claimed. Pinned by {@code BookingResurrectRecheckTest} and the two
     *       races in {@code BookingPaymentWindowPostgresIT}.</li>
     * </ol>
     * Every phase publishes inside its transaction ({@code BookingConfirmed}
     * listeners are {@code AFTER_COMMIT}, and drop an event published with
     * none open).
     */
    public BookingResponseDTO confirmBooking(UUID bookingId, ConfirmBookingRequestDTO confirmRequest) {
        log.info("Confirming booking bookingId={} pointsToUse={} cashAmount={}",
                bookingId,
                confirmRequest == null ? null : confirmRequest.getPointsToUse(),
                confirmRequest == null ? null : confirmRequest.getCashAmount());

        // Defence-in-depth on top of the DTO's @DecimalMin(0). Bean validation
        // fires only on the @Valid-bound controller call, so an S2S caller (or
        // a direct service caller in a future code path) could otherwise sneak
        // a negative cashAmount or pointsToUse through. The split-math check
        // in applyLoyalty re-validates the SUM but not the individual signs —
        // a negative cash + a positive points still passes when the math adds
        // up to totalAmount, but it isn't a payment we should accept.
        if (confirmRequest != null) {
            if (confirmRequest.getPointsToUse() != null
                    && confirmRequest.getPointsToUse().signum() < 0) {
                throw new BadRequestException("pointsToUse must be >= 0.");
            }
            if (confirmRequest.getCashAmount() != null
                    && confirmRequest.getCashAmount().signum() < 0) {
                throw new BadRequestException("cashAmount must be >= 0.");
            }
        }

        ConfirmStep step = Objects.requireNonNull(
                txTemplate.execute(status -> confirmUnderLock(bookingId, confirmRequest)));
        if (step.resurrection() == null) {
            return step.response();
        }
        return resurrect(bookingId, confirmRequest, step.resurrection());
    }

    /**
     * Phase 1 of a confirm: what the booking row says, under its lock. Either
     * the confirm's answer, or a {@link Resurrection} still to attempt.
     */
    private record ConfirmStep(BookingResponseDTO response, Resurrection resurrection) {
        static ConfirmStep answered(BookingResponseDTO response) {
            return new ConfirmStep(response, null);
        }
    }

    /**
     * A cancelled booking a late payment may bring back: why it was
     * cancelled, and its tickets per category in the canonical lock order.
     * Record equality is what phase 3 re-checks against the locked row.
     */
    private record Resurrection(Booking.CancelReason reason, SortedMap<UUID, Integer> ticketsByCategory) {
        static Resurrection of(Booking booking) {
            SortedMap<UUID, Integer> tickets = StockLedger.byCategory();
            if (booking.getItems() != null) {
                for (BookingItem item : booking.getItems()) {
                    tickets.merge(item.getCategoryId(), 1, Integer::sum);
                }
            }
            return new Resurrection(booking.getCancelReason(), Collections.unmodifiableSortedMap(tickets));
        }
    }

    private ConfirmStep confirmUnderLock(UUID bookingId, ConfirmBookingRequestDTO confirmRequest) {
        // The row lock serialises confirm with the expiry sweep, a cancel and
        // a second confirm: whoever holds it decides, and the others see what
        // it decided once it commits.
        Booking booking = lockWithItems(bookingId, "Confirm");

        // CONFIRMED: idempotent replay. payment-service's Idempotency-Key cache
        // holds the original response for 24h, but a retry that lands beyond
        // that window — or arrives from a different replica that lost its
        // in-memory cache — would otherwise see status != PENDING and 409 even
        // though the booking IS confirmed. False-rejection surfaces to the
        // customer as "your booking failed" right after a successful confirm.
        // Returning the existing DTO is the correct retry semantics.
        if (booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            log.info("Confirm idempotent replay (already CONFIRMED) bookingId={}", bookingId);
            recordPaymentRail(booking, confirmRequest);
            return ConfirmStep.answered(toDTO(booking));
        }
        // CANCELLED: the payment landed after the booking was cancelled — by
        // the expiry sweep, the buyer, or an admin. The first two (and a buyer
        // release) may come back if the stock is still there; refusing them
        // leaves a buyer who paid with no ticket. An admin reversal never
        // does, and neither does a booking cancelled before V25, whose reason
        // nobody recorded.
        if (booking.getStatus() == Booking.BookingStatus.CANCELLED
                && booking.getCancelReason() == Booking.CancelReason.ORGANIZER_CANCELLED) {
            // A payment landed after the organizer cancelled the event (TIC-58):
            // the money is real and there is no event, so it is a refund owed,
            // never a ticket. Answered 200 (with the CANCELLED booking) so
            // payment-service records the payment as taken instead of retrying
            // a confirm that can never succeed; the buyer is told the money
            // comes back. A replay finds the refund already recorded.
            return ConfirmStep.answered(recordPaidAfterCancel(booking, confirmRequest));
        }
        if (booking.getStatus() == Booking.BookingStatus.CANCELLED) {
            Booking.CancelReason reason = booking.getCancelReason();
            if (reason != null && reason.resurrectable()) {
                log.info("Confirm found a cancelled booking a late payment may resurrect bookingId={} reason={}",
                        bookingId, reason);
                return new ConfirmStep(null, Resurrection.of(booking));
            }
            log.warn("Confirm rejected, booking cancelled for good bookingId={} cancelReason={}",
                    bookingId, reason);
            throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
        }
        if (booking.getStatus() != Booking.BookingStatus.PENDING) {
            log.warn("Confirm rejected, booking not pending bookingId={} status={}",
                    bookingId, booking.getStatus());
            throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
        }

        // A hold whose expiresAt has passed but which is still PENDING is
        // HONOURED. Its tickets stay claimed until the sweep commits the
        // cancellation, and the sweep takes this same row lock (skipping a row
        // that is held), so confirming here cannot oversell: either the sweep
        // committed first and the booking is CANCELLED above, or this confirm
        // holds the row and the sweep leaves it alone. Refusing it used to
        // strand a customer who paid a few seconds late with money taken and
        // no ticket.
        if (booking.getExpiresAt() != null
                && booking.getExpiresAt().isBefore(LocalDateTime.now(ZoneOffset.UTC))) {
            log.info("Confirming a lapsed hold the sweep has not cancelled bookingId={} expiredAt={}",
                    bookingId, booking.getExpiresAt());
        }
        return ConfirmStep.answered(markConfirmed(booking, confirmRequest));
    }

    private BookingResponseDTO recordPaidAfterCancel(Booking booking, ConfirmBookingRequestDTO confirmRequest) {
        if (refundRecorder == null) {
            throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
        }
        boolean already = refundRecorder.exists(booking.getId());
        recordPaymentRail(booking, confirmRequest);
        if (!already) {
            String title = eventCancellations == null ? null
                    : eventCancellations.findById(booking.getEventId())
                            .map(com.innbucks.bookingservice.refund.EventCancellation::getTitle).orElse(null);
            refundRecorder.record(booking, com.innbucks.bookingservice.refund.BookingRefund.Reason.PAID_AFTER_CANCEL,
                    title, "payment-after-cancel");
            booking.setAvailabilityReleased(true);
            bookingRepository.save(booking);
            eventPublisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));
            log.warn("Payment landed after the event was cancelled; recorded as a refund owed bookingId={} eventId={}",
                    booking.getId(), booking.getEventId());
        } else {
            bookingRepository.save(booking);
            log.info("Confirm replay on a cancelled event's booking, refund already recorded bookingId={}",
                    booking.getId());
        }
        return toDTO(booking);
    }

    private com.innbucks.bookingservice.refund.RefundRecorder refundRecorder;
    private com.innbucks.bookingservice.refund.EventCancellationRepository eventCancellations;
    private com.innbucks.bookingservice.seating.SeatingPlanService seatingPlans;

    /**
     * Seating plans (TIC-36): a category booking on an event that sells by
     * seat is refused, under the event's seating lock. Absent in hand-built
     * tests, where no event has a plan.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeatingPlans(com.innbucks.bookingservice.seating.SeatingPlanService seatingPlans) {
        this.seatingPlans = seatingPlans;
    }

    private com.innbucks.bookingservice.queue.QueueService queueService;

    /** The on-sale queue (TIC-52). Absent in hand-built tests, where no event has a queue. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQueueService(com.innbucks.bookingservice.queue.QueueService queueService) {
        this.queueService = queueService;
    }

    /**
     * The event's live sales window, or null when event-service did not
     * answer: for the queue (TIC-52), which decides nothing on a null.
     */
    public EventSalesWindowDTO liveSalesWindow(UUID eventId) {
        return fetchSalesWindow(eventId);
    }

    private com.innbucks.bookingservice.seating.SeatingSale seatingSale;

    /**
     * Seat sales (TIC-40): a booking on an event with a published seating
     * plan takes its places from the plan, and a seated booking's confirm,
     * release and resurrect move its seats. Absent in hand-built tests, where
     * no event has a plan.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeatingSale(com.innbucks.bookingservice.seating.SeatingSale seatingSale) {
        this.seatingSale = seatingSale;
        stockLedger.useSeating(seatingSale);
    }

    private static Map<UUID, String> categoryNames(Map<UUID, CategoryLookupDTO> categoryById) {
        Map<UUID, String> names = new HashMap<>();
        categoryById.forEach((id, c) -> {
            if (c != null && c.getName() != null) {
                names.put(id, c.getName());
            }
        });
        return names;
    }

    /** Refunds owed (V37, TIC-58); absent in hand-built tests, where no event is ever cancelled. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRefundRecorder(com.innbucks.bookingservice.refund.RefundRecorder refundRecorder) {
        this.refundRecorder = refundRecorder;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEventCancellations(com.innbucks.bookingservice.refund.EventCancellationRepository eventCancellations) {
        this.eventCancellations = eventCancellations;
    }

    /**
     * Phases 2 and 3 of a confirm (see {@link #confirmBooking}). Counted on
     * {@code booking.confirm.resurrected{reason,outcome}}: {@code failed} for
     * every refusal and error after the decision to try — the buyer has paid
     * and has no ticket until a retry succeeds — and {@code succeeded} once
     * the booking is CONFIRMED. A replay (another confirm got there first) is
     * neither.
     */
    private BookingResponseDTO resurrect(UUID bookingId, ConfirmBookingRequestDTO confirmRequest,
                                         Resurrection resurrection) {
        Booking.CancelReason reason = resurrection.reason();
        try {
            requireCategoriesStillExist(bookingId, resurrection);
            Resurrected result = Objects.requireNonNull(txTemplate.execute(status ->
                    resurrectUnderLock(bookingId, confirmRequest, resurrection)));
            if (!result.replay()) {
                recordResurrect(reason, BookingMetrics.ResurrectOutcome.SUCCEEDED);
            }
            return result.response();
        } catch (RuntimeException refused) {
            recordResurrect(reason, BookingMetrics.ResurrectOutcome.FAILED);
            throw refused;
        }
    }

    private record Resurrected(BookingResponseDTO response, boolean replay) {
    }

    /**
     * Phase 2: seat-service still lists every category the booking needs. No
     * transaction is open (pinned by {@code RemoteCallsOutsideTransactionTest}).
     * A category answered with no data is gone — refused 409, like any booking
     * that cannot be confirmed.
     *
     * <p>Note what the Feign client makes of seat-service's own 404 for a
     * soft-deleted category: its fallback discards the status and raises
     * {@link com.innbucks.bookingservice.exception.SeatServiceUnavailableException},
     * exactly as for an outage. That propagates as a 503, which payment-service
     * also retries, and the refusal is counted the same way; telling "deleted"
     * from "down" apart needs a fallback factory that keeps the status, a
     * change to every seat-service call.
     */
    private void requireCategoriesStillExist(UUID bookingId, Resurrection resurrection) {
        for (UUID categoryId : resurrection.ticketsByCategory().keySet()) {
            ApiResult<CategoryLookupDTO> envelope = seatServiceClient.getCategory(categoryId);
            if (envelope == null || envelope.getData() == null) {
                log.warn("Resurrect refused, category no longer exists bookingId={} categoryId={} reason={}",
                        bookingId, categoryId, resurrection.reason());
                throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
            }
        }
    }

    /**
     * Phase 3, under the booking row's lock: re-claim the tickets and confirm.
     * Takes the booking row, then the counter rows in ascending category
     * order — the global lock order — and touches nothing else. Uses confirm's
     * guard (capacity only), not the claim's: the buyer has already paid.
     */
    private Resurrected resurrectUnderLock(UUID bookingId, ConfirmBookingRequestDTO confirmRequest,
                                           Resurrection resurrection) {
        Booking booking = lockWithItems(bookingId, "Confirm");
        if (booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            log.info("Confirm idempotent replay (resurrected by a concurrent confirm) bookingId={}", bookingId);
            recordPaymentRail(booking, confirmRequest);
            return new Resurrected(toDTO(booking), true);
        }
        if (booking.getStatus() != Booking.BookingStatus.CANCELLED
                || !resurrection.equals(Resurrection.of(booking))) {
            // Changed since phase 1 read it: another confirm resurrected it
            // and an admin reversed it (a refund) while this one asked
            // seat-service. Claim nothing on a row phase 1 did not decide on;
            // a retry starts afresh and is refused for the reversal.
            log.warn("Resurrect refused, booking changed since it was read bookingId={} status={} cancelReason={}",
                    bookingId, booking.getStatus(), booking.getCancelReason());
            throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
        }
        SortedMap<UUID, Integer> categoryTickets = StockLedger.byCategory();
        for (BookingItem item : booking.getItems()) {
            if (!item.isSeated() && item.takesPlace()) {
                categoryTickets.merge(item.getCategoryId(), 1, Integer::sum);
            }
        }
        for (Map.Entry<UUID, Integer> tickets : categoryTickets.entrySet()) {
            // The counter row exists: this booking's own claim created or used
            // it, and rows are never deleted. A missing one claims nothing and
            // is refused, never seeded.
            if (categoryInventoryRepository.tryClaim(tickets.getKey(), tickets.getValue()) == 0) {
                log.warn("Resurrect refused, not enough tickets left bookingId={} categoryId={} qty={} reason={}",
                        bookingId, tickets.getKey(), tickets.getValue(), resurrection.reason());
                // Rolls back every claim made above for this booking.
                throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
            }
        }
        // Seats and count places (TIC-40) come back the same way: every seat
        // still free and still on the plan, every count block with room, or
        // nothing is taken and the confirm is refused.
        if (booking.getItems().stream().anyMatch(BookingItem::isSeated)
                && (seatingSale == null || !seatingSale.reclaimSold(booking))) {
            log.warn("Resurrect refused, the booking's seats are no longer free bookingId={} reason={}",
                    bookingId, resurrection.reason());
            throw new BookingConflictException(NOT_CONFIRMABLE_MESSAGE);
        }
        // CONFIRMED with its reason cleared: the row reads as if the payment
        // had landed in time. The V5 trigger (sync_booking_items_is_active)
        // re-activates the items on the CANCELLED -> CONFIRMED status change.
        booking.setCancelReason(null);
        BookingResponseDTO confirmed = markConfirmed(booking, confirmRequest);
        log.info("Booking resurrected bookingId={} reason={} tickets={}",
                bookingId, resurrection.reason(), resurrection.ticketsByCategory());
        return new Resurrected(confirmed, false);
    }

    private void recordResurrect(Booking.CancelReason reason, BookingMetrics.ResurrectOutcome outcome) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.resurrected(reason, outcome);
        }
    }

    /**
     * The PENDING (or resurrected) booking becomes CONFIRMED, in the caller's
     * transaction, under the row lock the caller holds.
     */
    private BookingResponseDTO markConfirmed(Booking booking, ConfirmBookingRequestDTO confirmRequest) {
        // A held seated booking's places become sold (TIC-40); a resurrected
        // one took them back as sold already.
        boolean wasHeld = booking.getStatus() == Booking.BookingStatus.PENDING;
        // Default to pure-cash if the caller didn't pass a payload. This
        // preserves the legacy contract where PATCH /confirm has no body.
        BigDecimal pointsToUse = confirmRequest == null || confirmRequest.getPointsToUse() == null
                ? BigDecimal.ZERO : confirmRequest.getPointsToUse();
        BigDecimal cashAmount = confirmRequest == null || confirmRequest.getCashAmount() == null
                ? booking.getTotalAmount() : confirmRequest.getCashAmount();

        applyLoyalty(booking, pointsToUse, cashAmount);

        booking.setPointsUsed(pointsToUse.signum() > 0 ? pointsToUse : null);
        booking.setCashAmount(cashAmount);
        recordPaymentRail(booking, confirmRequest);
        stampAgentCommission(booking);
        booking.setStatus(Booking.BookingStatus.CONFIRMED);
        booking.setExpiresAt(null); // paid — hold no longer applicable
        bookingRepository.save(booking);

        // Seats (TIC-40): taken after the booking row, before the number
        // series rows, like the counter rows on a resurrect.
        if (wasHeld && seatingSale != null) {
            seatingSale.confirmHeld(booking);
        }

        // Assigned numbers (V34) are given here, at payment, under the booking
        // row's lock this method's callers hold: the series rows are taken
        // after it (and after the counter rows on a resurrect), never before.
        TicketNumberAssigner assigner = ticketNumberAssigner;
        if (assigner != null) {
            assigner.assignOnConfirm(booking);
        }

        // The event-service availableTickets decrement used to be a Feign call
        // made here, inside this transaction — a pooled connection held across
        // a remote call for a best-effort mirror. It now runs AFTER COMMIT,
        // off this thread, from EventAvailabilityConsumeListener on the event
        // below; publishing only here (never on a replay) is what keeps it to
        // one decrement per real confirmation. A resurrected booking was never
        // decremented: only a confirm decrements, and the cancellation that
        // preceded it was of an unpaid booking.
        eventPublisher.publishEvent(BookingDomainEvent.BookingConfirmed.of(booking));

        log.info("Booking confirmed bookingId={} userEmail={} pointsUsed={} cashAmount={}",
                booking.getId(), booking.getUserEmail(), booking.getPointsUsed(), booking.getCashAmount());
        return toDTO(booking);
    }

    /**
     * A sales agent's commission on the sale (V36): what the buyer paid
     * ({@code totalAmount}, tickets and add-ons) times the percentage stamped
     * at the sale, HALF_UP to the cent. Stamped once, when the booking becomes
     * CONFIRMED (a cash sale at once, an online one at payment-service's
     * confirm, a resurrect too), never on any other booking.
     */
    private static void stampAgentCommission(Booking booking) {
        if (booking.getSoldByAgentId() == null || booking.getAgentCommissionAmount() != null) {
            return;
        }
        booking.setAgentCommissionAmount(
                BoxOfficeSeller.commissionOn(booking.getTotalAmount(), booking.getAgentCommissionPercent()));
    }

    /**
     * Records the rail that paid (V29), once: a confirm never overwrites one
     * already recorded, so a replay can fill a gap (a booking confirmed before
     * payment-service sent it) but never change what paid. A malformed value
     * is ignored rather than refused, because the money has already moved.
     * On a replay the CONFIRMED row is written by the caller's transaction at
     * commit, like every other change made under the row lock.
     */
    private static void recordPaymentRail(Booking booking, ConfirmBookingRequestDTO confirmRequest) {
        if (booking.getPaymentRail() != null || confirmRequest == null) return;
        String rail = PaymentMethods.cleanRail(confirmRequest.getPaymentRail());
        // CASH is the box office's alone: a confirm from payment-service never
        // makes a booking look like a cash sale.
        if (rail != null && !PaymentMethods.CASH.equals(rail)) {
            booking.setPaymentRail(rail);
        }
    }

    // Loyalty is DECOUPLED from booking (product decision): a ticket purchase
    // NEVER earns loyalty points and can NOT be paid for with points. Points
    // accrue ONLY via shop-checkout / guest-shop-checkout in loyalty-service.
    //
    // This used to validate a points/cash split and call redeem+earn on
    // loyalty-service (which is what awarded points — and fired the "points
    // earned" WhatsApp notification — on every ticket purchase). All of that
    // linkage is removed. The only remaining job is to reject an attempt to pay
    // with points, so a booking is never confirmed for points that were never
    // actually redeemed (which would hand out a ticket for nothing).
    private void applyLoyalty(Booking booking, BigDecimal pointsToUse, BigDecimal cashAmount) {
        if (pointsToUse != null && pointsToUse.signum() > 0) {
            throw new BadRequestException("Paying for tickets with loyalty points isn't available.");
        }
        // Cash-only: no loyalty earn on ticket purchases. Nothing to do.
    }

    /**
     * Best-effort event lookup. Returns the {@link EventLookupDTO} verbatim
     * so callers can read every field we care about (tenantUserUuid for both
     * loyalty attribution and scan authorization) without a second
     * cross-service call. Returns null on any failure — every consumer
     * treats null as "feature degrades gracefully" rather than blocking
     * booking creation.
     */
    /**
     * The event's static fields for booking creation (organizer uuid capture)
     * and the public ticket list. Served from {@link EventLookupCache} when one
     * is wired — see it for what may be stale and for how long. NOT the path
     * for an ownership check ({@link #requireEventOwnership} calls
     * event-service itself, every time).
     */
    private EventLookupDTO lookupEvent(UUID eventId) {
        EventLookupCache cache = eventLookupCache;
        return cache == null ? fetchEventLookup(eventId) : cache.get(eventId, () -> fetchEventLookup(eventId));
    }

    /**
     * The reference generator ({@link BookingReferences}). A setter for the
     * same reason as the cache below; without it the instance's own default
     * (SecureRandom, UTC clock) mints them.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReferences(BookingReferences references) {
        this.references = Objects.requireNonNull(references, "references");
    }

    /**
     * Setter, not a constructor argument, so the many hand-built instances in
     * tests keep their constructor; without it every lookup goes live.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEventLookupCache(EventLookupCache eventLookupCache) {
        this.eventLookupCache = eventLookupCache;
    }

    /** Setter for the same reason; without it a booking naming a promo code is refused as invalid. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPromoCodeRepository(PromoCodeRepository promoCodeRepository) {
        this.promoCodeRepository = promoCodeRepository;
    }

    private volatile IdLinkPolicy idLinks = IdLinkPolicy.OPEN;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIdLinkPolicy(IdLinkPolicy idLinks) {
        this.idLinks = Objects.requireNonNull(idLinks, "idLinks");
    }

    private volatile TicketNumberAssigner ticketNumberAssigner;

    /** Setter for the same reason; without it a confirm gives no assigned number (V34). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTicketNumberAssigner(TicketNumberAssigner ticketNumberAssigner) {
        this.ticketNumberAssigner = ticketNumberAssigner;
    }

    /** Setter for the same reason; without it the claim retry is simply not counted. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMetrics(BookingMetrics metrics) {
        this.metrics = metrics;
    }

    // The two hold caps are parsed here rather than injected as Duration: a
    // @Value Duration needs Spring Boot's conversion service on the bean
    // factory, which a context built without SpringApplication (several tests
    // build one) does not have. Both ISO-8601 (PT60M) and the simple form
    // (60m) are accepted, as for any Boot Duration property.
    @org.springframework.beans.factory.annotation.Value("${app.booking.max-total-hold:PT60M}")
    void setMaxTotalHold(String value) {
        this.maxTotalHold = org.springframework.boot.convert.DurationStyle.detectAndParse(value);
    }

    @org.springframework.beans.factory.annotation.Value("${app.booking.max-hold-extension:PT45M}")
    void setMaxHoldExtension(String value) {
        this.maxHoldExtension = org.springframework.boot.convert.DurationStyle.detectAndParse(value);
    }

    @org.springframework.beans.factory.annotation.Value("${app.booking.unpaid-per-number.window:PT15M}")
    void setUnpaidPerNumberWindow(String value) {
        this.unpaidPerNumberWindow = org.springframework.boot.convert.DurationStyle.detectAndParse(value);
    }

    /**
     * Refuses a new booking when the purchaser's phone already has
     * {@code maxUnpaidPerNumber} unpaid bookings made in the window: 429
     * {@code TOO_MANY_UNPAID_BOOKINGS}, with {@code retryAfterSeconds} until the
     * oldest of them leaves the window. Runs before anything is looked up or
     * held. Two requests for one number at the same instant can both pass the
     * count; the gateway's per-caller limit on POST /bookings bounds that.
     */
    private void requireUnpaidRoomFor(String phoneNumber) {
        if (maxUnpaidPerNumber <= 0 || phoneNumber == null || phoneNumber.isBlank()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime since = now.minus(unpaidPerNumberWindow);
        long unpaid = bookingRepository.countUnpaidSince(phoneNumber, Booking.BookingStatus.CONFIRMED, since);
        if (unpaid < maxUnpaidPerNumber) {
            return;
        }
        LocalDateTime oldest = bookingRepository.oldestUnpaidSince(phoneNumber, Booking.BookingStatus.CONFIRMED, since);
        long retryAfterSeconds = oldest == null
                ? unpaidPerNumberWindow.toSeconds()
                : Math.max(1, secondsUntil(now, oldest.plus(unpaidPerNumberWindow)));
        if (metrics != null) {
            metrics.unpaidPerNumberRefused();
        }
        log.warn("Booking rejected, too many unpaid bookings for the number phone={} unpaid={} max={} retryAfterSeconds={}",
                MsisdnMasking.mask(phoneNumber), unpaid, maxUnpaidPerNumber, retryAfterSeconds);
        throw new ApiProblemException(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_UNPAID_BOOKINGS,
                TOO_MANY_UNPAID_BOOKINGS_MESSAGE, Map.of("retryAfterSeconds", retryAfterSeconds));
    }

    // ---- Add-ons (V33) ------------------------------------------------------------

    private static List<com.innbucks.bookingservice.dto.BookingAddOnDTO> addOnsOf(BookingItem item) {
        return item.getAddOns() == null ? List.of() : item.getAddOns();
    }

    /** Refuses (409 ADD_ON_SOLD_OUT) an add-on past its limit; runs under the stock locks. */
    private void requireAddOnRoom(List<List<com.innbucks.bookingservice.dto.BookingAddOnDTO>> addOnsPerTicket,
                                  Map<UUID, CategoryLookupDTO> categoryById) {
        Map<UUID, Integer> wanted = BookingAddOns.requested(addOnsPerTicket);
        if (wanted.isEmpty()) {
            return;
        }
        Map<UUID, CategoryLookupDTO.AddOn> terms = new HashMap<>();
        java.util.Set<UUID> limitedCategories = new java.util.HashSet<>();
        for (CategoryLookupDTO category : categoryById.values()) {
            if (category.getAddOns() == null) {
                continue;
            }
            for (CategoryLookupDTO.AddOn a : category.getAddOns()) {
                terms.put(a.getId(), a);
                if (a.getMaxQuantity() != null && wanted.containsKey(a.getId())) {
                    limitedCategories.add(category.getSeatCategoryId());
                }
            }
        }
        if (limitedCategories.isEmpty()) {
            return;
        }
        Map<UUID, Long> sold = new HashMap<>();
        for (BookingItemRepository.CategoryAddOnCount row
                : bookingItemRepository.countActiveAddOnsByCategories(limitedCategories)) {
            if (row.getAddOnId() != null) {
                sold.merge(UUID.fromString(row.getAddOnId()), row.getCount() == null ? 0L : row.getCount(), Long::sum);
            }
        }
        BookingAddOns.requireRoom(wanted, terms, sold);
    }

    /** Add-ons held or sold per category and add-on: seat-service's display counts (internal endpoint). */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getActiveAddOnCountsByCategories(List<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (BookingItemRepository.CategoryAddOnCount row
                : bookingItemRepository.countActiveAddOnsByCategories(categoryIds)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("categoryId", row.getCategoryId());
            out.put("addOnId", row.getAddOnId() == null ? null : UUID.fromString(row.getAddOnId()));
            out.put("count", row.getCount() == null ? 0L : row.getCount());
            rows.add(out);
        }
        return rows;
    }

    // ---- Terms and booking answers (V32) ---------------------------------------

    private static final com.fasterxml.jackson.databind.ObjectMapper ANSWERS_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();
    private static final com.fasterxml.jackson.core.type.TypeReference<List<com.innbucks.bookingservice.dto.BookingAnswerDTO>>
            ANSWER_LIST = new com.fasterxml.jackson.core.type.TypeReference<>() { };

    private volatile com.innbucks.bookingservice.answers.BookingAnswersCipher answersCipher;
    private java.time.Duration answersRetention = java.time.Duration.ofDays(90);

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAnswersCipher(com.innbucks.bookingservice.answers.BookingAnswersCipher answersCipher) {
        this.answersCipher = answersCipher;
    }

    // An ISO-8601 string parsed here, not a Duration binding: slim test
    // contexts (no Boot conversion service) build this bean too.
    @org.springframework.beans.factory.annotation.Value("${app.booking.answers-retention:P90D}")
    public void setAnswersRetention(String answersRetention) {
        this.answersRetention = java.time.Duration.parse(answersRetention.strip());
    }

    /** The ticket's answers sealed for its row; null when it gave none. */
    private String sealAnswers(List<com.innbucks.bookingservice.dto.BookingAnswerDTO> answers) {
        if (answers == null || answers.isEmpty()) {
            return null;
        }
        com.innbucks.bookingservice.answers.BookingAnswersCipher cipher = answersCipher;
        if (cipher == null) {
            throw new IllegalStateException("Booking answers cannot be stored: no BookingAnswersCipher is wired");
        }
        try {
            return cipher.encrypt(ANSWERS_JSON.writeValueAsString(answers));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Could not write booking answers", e);
        }
    }

    /**
     * The ticket's answers, opened; [] when it has none or they were deleted.
     * One that cannot be opened (a rotated key) is logged without its content
     * and read as none: a booking read never fails over its answers.
     */
    List<com.innbucks.bookingservice.dto.BookingAnswerDTO> openAnswers(BookingItem item) {
        String sealed = item.getAnswersCiphertext();
        com.innbucks.bookingservice.answers.BookingAnswersCipher cipher = answersCipher;
        if (sealed == null || cipher == null) {
            return List.of();
        }
        try {
            List<com.innbucks.bookingservice.dto.BookingAnswerDTO> answers =
                    ANSWERS_JSON.readValue(cipher.decrypt(sealed), ANSWER_LIST);
            return answers == null ? List.of() : answers;
        } catch (Exception e) {
            log.warn("Booking answers could not be read bookingItemId={} reason={}", item.getId(),
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    // ---- The sales window (event-service V15) --------------------------------

    public static final String EVENT_NOT_FOUND = "EVENT_NOT_FOUND";
    public static final String SALES_NOT_STARTED = "SALES_NOT_STARTED";
    public static final String SALES_CLOSED = "SALES_CLOSED";
    public static final String EVENT_ENDED = "EVENT_ENDED";
    public static final String EVENT_NOT_ON_SALE = "EVENT_NOT_ON_SALE";
    /** Sales are paused for now (event-service V30, TIC-37): no new booking; holds made before still pay. */
    public static final String SALES_PAUSED = "SALES_PAUSED";
    static final String SALES_PAUSED_MESSAGE = "Ticket sales for this event are paused. Please check back soon.";
    /** The organizer cancelled the event (event-service V26, TIC-58). */
    public static final String EVENT_CANCELLED = "EVENT_CANCELLED";
    static final String EVENT_CANCELLED_MESSAGE = "This event has been cancelled, so tickets are no longer on sale.";
    static final String EVENT_NOT_FOUND_MESSAGE = "Event not found";
    static final String EVENT_ENDED_MESSAGE = "This event has ended, so tickets are no longer on sale.";
    static final String SALES_CLOSED_MESSAGE = "Ticket sales for this event have closed.";
    static final String EVENT_NOT_ON_SALE_MESSAGE = "Tickets for this event are not on sale.";
    static final String EVENT_UNCHECKED_MESSAGE = "We couldn't check this event just now. Please try again.";
    private static final java.time.format.DateTimeFormatter SALES_START_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy 'at' HH:mm", java.util.Locale.ENGLISH);

    private volatile com.innbucks.bookingservice.config.MarketTimeZone marketTimeZone;

    /** Renders the sales start in the refusal message; without it the time is printed in UTC. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMarketTimeZone(com.innbucks.bookingservice.config.MarketTimeZone marketTimeZone) {
        this.marketTimeZone = marketTimeZone;
    }

    /**
     * Refuses a booking unless event-service says the event is on sale right
     * now, and returns its answer (which names the organizer).
     *
     * <ul>
     *   <li>draft, rejected, deleted or unknown: 404 {@code EVENT_NOT_FOUND},
     *       the same answer for all four, so a draft's existence never leaks;</li>
     *   <li>before its sales start: 409 {@code SALES_NOT_STARTED}, with the
     *       time in the message and as {@code data.salesStartDateTime};</li>
     *   <li>at or after its sales end (event-service V22): 409
     *       {@code SALES_CLOSED}, with the time as {@code data.salesEndDateTime};</li>
     *   <li>paused by its organizer, InnBucks or its series (event-service
     *       V30, TIC-37): 409 {@code SALES_PAUSED};</li>
     *   <li>at or after its end: 409 {@code EVENT_ENDED};</li>
     *   <li>a status this build does not know: 409 {@code EVENT_NOT_ON_SALE}
     *       (fail closed against a newer event-service);</li>
     *   <li>no answer at all: 503 {@code TRY_AGAIN}. Nothing has been looked up
     *       or held, so the same request can simply be sent again.</li>
     * </ul>
     * Read live on every call (never the event-lookup cache): it decides a sale.
     */
    private EventSalesWindowDTO requireOnSale(UUID eventId) {
        EventSalesWindowDTO window = fetchSalesWindow(eventId);
        if (window == null || window.getStatus() == null) {
            countEventRefusal(BookingMetrics.EventRefusal.UNAVAILABLE);
            log.warn("Booking refused, event-service could not say whether the event is on sale eventId={}", eventId);
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, TRY_AGAIN, EVENT_UNCHECKED_MESSAGE,
                    Map.of());
        }
        switch (window.getStatus()) {
            case EventSalesWindowDTO.ON_SALE -> {
                return window;
            }
            case EventSalesWindowDTO.NOT_YET_ON_SALE -> {
                countEventRefusal(BookingMetrics.EventRefusal.NOT_STARTED);
                log.info("Booking refused, sales not open yet eventId={} salesStartUtc={}",
                        eventId, window.getSalesStartDateTime());
                Map<String, Object> extra = new LinkedHashMap<>();
                if (window.getSalesStartDateTime() != null) {
                    extra.put("salesStartDateTime", window.getSalesStartDateTime());
                }
                throw new ApiProblemException(HttpStatus.CONFLICT, SALES_NOT_STARTED,
                        salesNotStartedMessage(window.getSalesStartDateTime()), extra);
            }
            case EventSalesWindowDTO.SALES_CLOSED -> {
                countEventRefusal(BookingMetrics.EventRefusal.SALES_CLOSED);
                log.info("Booking refused, ticket sales have closed eventId={} salesEndUtc={}",
                        eventId, window.getSalesEndDateTime());
                throw salesClosed(window);
            }
            case EventSalesWindowDTO.SALES_PAUSED -> {
                countEventRefusal(BookingMetrics.EventRefusal.SALES_PAUSED);
                log.info("Booking refused, ticket sales are paused eventId={}", eventId);
                throw new ApiProblemException(HttpStatus.CONFLICT, SALES_PAUSED, SALES_PAUSED_MESSAGE, Map.of());
            }
            case EventSalesWindowDTO.ENDED -> {
                countEventRefusal(BookingMetrics.EventRefusal.ENDED);
                log.info("Booking refused, event has ended eventId={}", eventId);
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, EVENT_ENDED_MESSAGE, Map.of());
            }
            case EventSalesWindowDTO.CANCELLED -> {
                countEventRefusal(BookingMetrics.EventRefusal.NOT_ON_SALE);
                log.info("Booking refused, the event was cancelled eventId={}", eventId);
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, EVENT_CANCELLED_MESSAGE, Map.of());
            }
            case EventSalesWindowDTO.NOT_PUBLISHED, EventSalesWindowDTO.NOT_FOUND -> {
                countEventRefusal(BookingMetrics.EventRefusal.NOT_FOUND);
                log.info("Booking refused, event not published or unknown eventId={} status={}",
                        eventId, window.getStatus());
                throw new ApiProblemException(HttpStatus.NOT_FOUND, EVENT_NOT_FOUND, EVENT_NOT_FOUND_MESSAGE,
                        Map.of());
            }
            default -> {
                countEventRefusal(BookingMetrics.EventRefusal.NOT_ON_SALE);
                log.warn("Booking refused, unknown sales status eventId={} status={}", eventId, window.getStatus());
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_NOT_ON_SALE, EVENT_NOT_ON_SALE_MESSAGE,
                        Map.of());
            }
        }
    }

    /** 409 {@code SALES_CLOSED}, naming when sales closed when event-service said. */
    private static ApiProblemException salesClosed(EventSalesWindowDTO window) {
        Map<String, Object> extra = new LinkedHashMap<>();
        if (window.getSalesEndDateTime() != null) {
            extra.put("salesEndDateTime", window.getSalesEndDateTime());
        }
        return new ApiProblemException(HttpStatus.CONFLICT, SALES_CLOSED, SALES_CLOSED_MESSAGE, extra);
    }

    private EventSalesWindowDTO fetchSalesWindow(UUID eventId) {
        EventServiceClient client = eventClientProvider == null ? null : eventClientProvider.getIfAvailable();
        if (client == null) {
            return null;
        }
        try {
            ApiResult<EventSalesWindowDTO> envelope = client.salesWindow(eventId, eventInternalToken);
            return envelope == null ? null : envelope.getData();
        } catch (Exception ex) {
            log.warn("Sales window lookup failed eventId={} reason={}", eventId, ex.getMessage());
            return null;
        }
    }

    /** "Tickets for this event go on sale on 14 Nov 2026 at 10:00.", in the market's own time. */
    String salesNotStartedMessage(LocalDateTime salesStartUtc) {
        if (salesStartUtc == null) {
            return EVENT_NOT_ON_SALE_MESSAGE;
        }
        com.innbucks.bookingservice.config.MarketTimeZone zone = marketTimeZone;
        String when = zone == null
                ? SALES_START_FORMAT.format(salesStartUtc) + " UTC"
                : SALES_START_FORMAT.format(zone.atMarketFromUtc(salesStartUtc));
        return "Tickets for this event go on sale on " + when + ".";
    }

    private void countEventRefusal(BookingMetrics.EventRefusal reason) {
        BookingMetrics m = metrics;
        if (m != null) {
            m.eventRefused(reason);
        }
    }

    private EventLookupDTO fetchEventLookup(UUID eventId) {
        EventServiceClient event = eventClientProvider == null ? null : eventClientProvider.getIfAvailable();
        if (event == null) {
            return null;
        }
        try {
            // Internal variant: the public GET /events/{id} strips tenantUserUuid
            // for anonymous callers, and this server-side call is anonymous — the
            // whole point of this lookup is capturing that field onto the booking.
            ApiResult<EventLookupDTO> envelope = event.getEventInternal(eventId, eventInternalToken);
            return envelope == null ? null : envelope.getData();
        } catch (Exception ex) {
            log.warn("Failed to fetch event lookup eventId={} reason={}", eventId, ex.getMessage());
            return null;
        }
    }

    private BookingResponseDTO toDTO(Booking booking) {
        return toDTO(booking, false);
    }

    /**
     * A booking as its BUYER reads it, with {@code viewToken}: the create
     * response (what checkout polls with) and the buyer's own list. Only
     * those. {@link #toDTO(Booking)} also builds the confirm, cancel and
     * reverse answers, which go to payment-service and to staff, so the token
     * is never set there.
     */
    private BookingResponseDTO toBuyerDTO(Booking booking) {
        BookingResponseDTO dto = toDTO(booking, false, true);
        dto.setViewToken(booking.getLinkToken());
        return dto;
    }

    /**
     * A booking as its buyer reads it ({@code staffView} false), or as an
     * organizer or staff member reads someone else's ({@code staffView} true:
     * ticket numbers masked and no QR).
     */
    private BookingResponseDTO toDTO(Booking booking, boolean staffView) {
        return toDTO(booking, staffView, false);
    }

    /** @param withAnswers see {@link #toItemDTOs(Booking, boolean, boolean, boolean)}. */
    private BookingResponseDTO toDTO(Booking booking, boolean staffView, boolean withAnswers) {
        // Authenticated/owner view: the full attendee record travels.
        List<BookingItemDTO> itemDTOs = toItemDTOs(booking, true, staffView, withAnswers);

        return BookingResponseDTO.builder()
                .id(booking.getId())
                .userEmail(booking.getUserEmail())
                .customerName(booking.getCustomerName())
                .phoneNumber(booking.getPhoneNumber())
                .eventId(booking.getEventId())
                .tenantUserUuid(booking.getTenantUserUuid())
                .termsVersion(booking.getTermsVersion())
                .termsAcceptedAt(booking.getTermsAcceptedAt())
                .addOnsAmount(booking.getAddOnsAmount())
                .confirmationNumber(booking.getConfirmationNumber())
                .status(booking.getStatus())
                .totalAmount(booking.getTotalAmount())
                .currency(booking.currencyOr(cellCurrency()))
                .pointsUsed(booking.getPointsUsed())
                .cashAmount(booking.getCashAmount())
                .promoCode(booking.getPromoCode())
                .discountAmount(booking.getDiscountAmount())
                .paymentMethod(PaymentMethods.code(booking.getPaymentRail()))
                .paymentMethodLabel(PaymentMethods.label(booking.getPaymentRail()))
                // Who sold or voided a cash sale (V35): the organizer's own
                // account, for the organizer and staff only, never the buyer.
                .soldBy(staffView ? booking.getSoldByName() : null)
                .voidedBy(staffView ? booking.getVoidedByName() : null)
                .voidedAt(staffView ? booking.getVoidedAt() : null)
                .voidReason(staffView ? booking.getVoidReason() : null)
                .items(itemDTOs)
                .createdAt(booking.getCreatedAt())
                .updatedAt(booking.getUpdatedAt())
                .expiresAt(booking.getExpiresAt())
                .build();
    }
}
