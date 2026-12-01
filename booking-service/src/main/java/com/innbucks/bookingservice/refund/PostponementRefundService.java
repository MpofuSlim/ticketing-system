package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import com.innbucks.bookingservice.service.LinkTokens;
import com.innbucks.bookingservice.service.StockLedger;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A buyer's refund after their event was postponed (TIC-58). The organizer
 * chose the window when they postponed (0 days = none); inside it, a buyer who
 * bought before the postponement gets their booking cancelled, its seats back
 * on sale, and a refund-owed row ({@link RefundRecorder}, reason
 * {@link BookingRefund.Reason#EVENT_POSTPONED}).
 *
 * <p>Who: the buyer, by their session ({@code POST /bookings/{id}/postponement-refund},
 * the booking's email or phone must be the caller's) or by their booking link
 * token ({@code POST /bookings/view/{viewToken}/postponement-refund}, which only
 * the buyer is ever given); SUPER_ADMIN on a buyer's behalf. Anyone else gets
 * the 404 an unknown booking gets.
 *
 * <p>Shape, like the admin reversal: read with no lock, ask event-service
 * (live, no transaction open) whether the window is still open, then one write
 * transaction that locks the booking and its tickets, re-checks that nothing
 * changed and that no ticket was scanned, and cancels. A second request for
 * the same booking answers the first one's result.
 */
@Service
@Slf4j
public class PostponementRefundService {

    public static final String NOT_REFUNDABLE = "NOT_REFUNDABLE";
    public static final String TICKET_SCANNED = "TICKET_SCANNED";
    public static final String NOT_POSTPONED = "NOT_POSTPONED";
    public static final String NO_REFUND_OFFERED = "NO_REFUND_OFFERED";
    public static final String REFUND_WINDOW_CLOSED = "REFUND_WINDOW_CLOSED";
    public static final String BOUGHT_AFTER_POSTPONEMENT = "BOUGHT_AFTER_POSTPONEMENT";
    public static final String EVENT_CANCELLED = "EVENT_CANCELLED";
    public static final String TRY_AGAIN = "TRY_AGAIN";

    static final String NOT_REFUNDABLE_MESSAGE = "Only a paid booking can be refunded.";
    static final String TICKET_SCANNED_MESSAGE = "A ticket on this booking has already been used, so it can't be refunded.";
    static final String NOT_POSTPONED_MESSAGE = "This event hasn't been postponed, so there is no refund to ask for.";
    static final String NO_REFUND_OFFERED_MESSAGE = "The organiser isn't offering refunds for this postponement.";
    static final String REFUND_WINDOW_CLOSED_MESSAGE = "The time to ask for a refund has passed.";
    static final String BOUGHT_AFTER_MESSAGE =
            "This booking was made after the event was postponed, so the postponement refund doesn't apply.";
    static final String EVENT_CANCELLED_MESSAGE =
            "This event has been cancelled. Your refund is already on its way, there is nothing to ask for.";
    static final String TRY_AGAIN_MESSAGE = "We couldn't check the event just now. Please try again.";

    private final BookingRepository bookings;
    private final BookingItemRepository items;
    private final RefundRecorder refundRecorder;
    private final StockLedger stockLedger;
    private final ApplicationEventPublisher publisher;
    private final ObjectProvider<EventServiceClient> eventClient;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;
    private final String internalToken;

    public PostponementRefundService(BookingRepository bookings,
                                     BookingItemRepository items,
                                     RefundRecorder refundRecorder,
                                     CategoryInventoryRepository categoryInventory,
                                     ApplicationEventPublisher publisher,
                                     ObjectProvider<EventServiceClient> eventClient,
                                     PlatformTransactionManager transactionManager,
                                     @Value("${innbucks.internal-api-token:}") String internalToken) {
        this.bookings = bookings;
        this.items = items;
        this.refundRecorder = refundRecorder;
        this.stockLedger = new StockLedger(categoryInventory);
        this.publisher = publisher;
        this.eventClient = eventClient;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.internalToken = internalToken;
    }

    /** Seat sales (TIC-40): seated bookings release their seats too. Absent in hand-built tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeatingSale(com.innbucks.bookingservice.seating.SeatingSale seatingSale) {
        stockLedger.useSeating(seatingSale);
    }

    /** The answer: the booking, now cancelled, and what the buyer is owed. */
    public record Result(String confirmationNumber, String status, BookingRefund refund) {}

    /** The buyer by session: their email or (canonical) phone must be the booking's, unless staff. */
    public Result refundForCaller(UUID bookingId, String callerEmail, String callerPhoneE164, boolean isAdmin) {
        Booking snapshot = readTx.execute(status -> bookings.findByIdWithItems(bookingId).orElse(null));
        if (snapshot == null || (!isAdmin && !ownedBy(snapshot, callerEmail, callerPhoneE164))) {
            throw new NotFoundException("Booking not found");
        }
        return refund(snapshot, isAdmin ? "staff" : "buyer");
    }

    /** The buyer by their booking link token (only ever given to the buyer). */
    public Result refundByViewToken(String viewToken) {
        if (!LinkTokens.isWellFormed(viewToken)) {
            throw new NotFoundException("Booking not found");
        }
        Booking snapshot = readTx.execute(status -> bookings.findByLinkTokenWithItems(viewToken).orElse(null));
        if (snapshot == null) {
            throw new NotFoundException("Booking not found");
        }
        return refund(snapshot, "buyer-link");
    }

    /**
     * What the buyer's ticket page can offer them right now (TIC-128): the
     * refund deadline, what they would get back and who pays it. Nothing is
     * changed. Built from a snapshot with its items loaded.
     */
    public record Offer(String eventTitle, LocalDateTime refundUntilUtc, BigDecimal amount, String currency,
                        boolean pointsBack, boolean organizerPays) {}

    /**
     * The booking behind a buyer's link token, items loaded, in a read-only
     * transaction of its own (closed before any remote call); null when the
     * token is malformed or unknown.
     */
    public Booking snapshotByViewToken(String viewToken) {
        if (!LinkTokens.isWellFormed(viewToken)) {
            return null;
        }
        return readTx.execute(status -> bookings.findByLinkTokenWithItems(viewToken).orElse(null));
    }

    /**
     * The refund this booking could take now, or the refusal the refund itself
     * would answer (the same {@link ApiProblemException}, code and words). Asks
     * event-service live, so call it with no transaction open.
     */
    public Offer offer(Booking snapshot) {
        requireRefundable(snapshot);
        EventSalesWindowDTO window = salesWindow(snapshot.getEventId());
        requireWindowOpen(snapshot, window, LocalDateTime.now(ZoneOffset.UTC));
        BigDecimal points = snapshot.getPointsUsed();
        return new Offer(window.getTitle(), window.getRefundWindowUntil(), RefundRecorder.amountPaid(snapshot),
                refundRecorder.currency(), points != null && points.signum() > 0,
                RefundRecorder.refundedBy(snapshot) == BookingRefund.RefundedBy.ORGANIZER);
    }

    /**
     * {@link #offer} for a page that must render whatever happens: empty when
     * the refund can't be taken, and empty when event-service can't say (the
     * page then simply shows no refund section). Never throws.
     */
    public Optional<Offer> offerIfAvailable(Booking snapshot) {
        if (snapshot == null || snapshot.getStatus() != Booking.BookingStatus.CONFIRMED) {
            return Optional.empty();
        }
        try {
            return Optional.of(offer(snapshot));
        } catch (ApiProblemException refused) {
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.warn("Postponement refund offer not checked bookingId={} cause={}", snapshot.getId(), ex.toString());
            return Optional.empty();
        }
    }

    /** True when this booking was cancelled by the buyer's own postponement refund. */
    public static boolean refundTaken(Booking booking) {
        return booking != null && booking.getStatus() == Booking.BookingStatus.CANCELLED
                && booking.getCancelReason() == Booking.CancelReason.POSTPONEMENT_REFUND;
    }

    /** The refund recorded for a booking, or null (nothing was charged). */
    public BookingRefund refundOf(Booking booking) {
        return refundRecorder.find(booking.getId());
    }

    private Result refund(Booking snapshot, String actor) {
        if (refundTaken(snapshot)) {
            // Asked twice: answer the first refund.
            return new Result(snapshot.getConfirmationNumber(), snapshot.getStatus().name(),
                    refundRecorder.find(snapshot.getId()));
        }
        requireRefundable(snapshot);

        EventSalesWindowDTO window = salesWindow(snapshot.getEventId());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        requireWindowOpen(snapshot, window, now);

        releaseEventAvailability(snapshot);

        return tx.execute(status -> {
            Booking booking = bookings.lockById(snapshot.getId())
                    .orElseThrow(() -> new NotFoundException("Booking not found"));
            if (!Objects.equals(booking.getVersion(), snapshot.getVersion())) {
                throw new ObjectOptimisticLockingFailureException(Booking.class, booking.getId());
            }
            // The tickets' rows too, so a scan cannot claim one while this
            // cancels the booking (the scan's claim takes the same row).
            List<BookingItem> locked = items.lockByBookingId(booking.getId());
            if (locked.stream().anyMatch(item -> item.getRedeemedAt() != null)) {
                throw problem(HttpStatus.CONFLICT, TICKET_SCANNED, TICKET_SCANNED_MESSAGE);
            }
            Hibernate.initialize(booking.getItems());
            if (!booking.isAvailabilityReleased()) {
                stockLedger.release(booking, true);
            }
            booking.setAvailabilityReleased(true);
            booking.setStatus(Booking.BookingStatus.CANCELLED);
            booking.setCancelReason(Booking.CancelReason.POSTPONEMENT_REFUND);
            bookings.save(booking);
            BookingRefund refund = refundRecorder.record(booking, BookingRefund.Reason.EVENT_POSTPONED,
                    window.getTitle(), actor);
            publisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));
            log.info("Postponement refund taken bookingId={} eventId={} owed={}", booking.getId(),
                    booking.getEventId(), refund == null ? null : refund.getAmount());
            return new Result(booking.getConfirmationNumber(), booking.getStatus().name(), refund);
        });
    }

    private static void requireRefundable(Booking booking) {
        if (booking.getStatus() == Booking.BookingStatus.CANCELLED
                && booking.getCancelReason() == Booking.CancelReason.ORGANIZER_CANCELLED) {
            throw problem(HttpStatus.CONFLICT, EVENT_CANCELLED, EVENT_CANCELLED_MESSAGE);
        }
        if (booking.getStatus() != Booking.BookingStatus.CONFIRMED) {
            throw problem(HttpStatus.CONFLICT, NOT_REFUNDABLE, NOT_REFUNDABLE_MESSAGE);
        }
        if (booking.getItems() != null && booking.getItems().stream().anyMatch(i -> i.getRedeemedAt() != null)) {
            throw problem(HttpStatus.CONFLICT, TICKET_SCANNED, TICKET_SCANNED_MESSAGE);
        }
    }

    /** The organizer's window, read live from event-service. */
    static void requireWindowOpen(Booking booking, EventSalesWindowDTO window, LocalDateTime now) {
        if (EventSalesWindowDTO.CANCELLED.equals(window.getStatus())) {
            throw problem(HttpStatus.CONFLICT, EVENT_CANCELLED, EVENT_CANCELLED_MESSAGE);
        }
        if (window.getPostponedAt() == null) {
            throw problem(HttpStatus.CONFLICT, NOT_POSTPONED, NOT_POSTPONED_MESSAGE);
        }
        if (window.getRefundWindowUntil() == null) {
            throw problem(HttpStatus.CONFLICT, NO_REFUND_OFFERED, NO_REFUND_OFFERED_MESSAGE);
        }
        if (!now.isBefore(window.getRefundWindowUntil())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, REFUND_WINDOW_CLOSED, REFUND_WINDOW_CLOSED_MESSAGE,
                    Map.of("refundWindowUntil", window.getRefundWindowUntil()));
        }
        if (booking.getCreatedAt() != null && !booking.getCreatedAt().isBefore(window.getPostponedAt())) {
            throw problem(HttpStatus.CONFLICT, BOUGHT_AFTER_POSTPONEMENT, BOUGHT_AFTER_MESSAGE);
        }
    }

    private EventSalesWindowDTO salesWindow(UUID eventId) {
        EventServiceClient client = eventClient.getIfAvailable();
        ApiResult<EventSalesWindowDTO> answer = client == null ? null : client.salesWindow(eventId, internalToken);
        EventSalesWindowDTO window = answer == null ? null : answer.getData();
        if (window == null || window.getStatus() == null) {
            throw problem(HttpStatus.SERVICE_UNAVAILABLE, TRY_AGAIN, TRY_AGAIN_MESSAGE);
        }
        return window;
    }

    /**
     * event-service's availability mirror (display only), best-effort: the
     * refund never waits on it. The live count is booking-service's own.
     */
    private void releaseEventAvailability(Booking booking) {
        int count = booking.getItems() == null ? 0 : booking.getItems().size();
        EventServiceClient client = eventClient.getIfAvailable();
        if (client == null || count <= 0 || booking.isAvailabilityReleased()) {
            return;
        }
        try {
            client.releaseAvailability(booking.getEventId(), count, internalToken);
        } catch (RuntimeException ex) {
            log.warn("Postponement refund: event availability mirror not released bookingId={} cause={}",
                    booking.getId(), ex.toString());
        }
    }

    private static boolean ownedBy(Booking booking, String callerEmail, String callerPhoneE164) {
        if (callerEmail != null && !callerEmail.isBlank() && callerEmail.equals(booking.getUserEmail())) {
            return true;
        }
        return callerPhoneE164 != null && !callerPhoneE164.isBlank()
                && callerPhoneE164.equals(booking.getPhoneNumber());
    }

    private static ApiProblemException problem(HttpStatus status, String code, String message) {
        return new ApiProblemException(status, code, message, Map.of());
    }
}
