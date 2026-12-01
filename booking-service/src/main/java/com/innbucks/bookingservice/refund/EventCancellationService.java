package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CancelledEventDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.service.StockLedger;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * Cancels the bookings of an event its organizer cancelled (TIC-58) and records
 * what each buyer is owed.
 *
 * <p><b>Two ways in, one job.</b> event-service hands each cancellation over
 * the moment it commits ({@link #handOver}), and this service also reads every
 * cancellation from event-service each minute ({@link #sweep}), so a hand-over
 * that never arrived is still acted on. Both record the event once
 * ({@code event_cancellations}, {@code ON CONFLICT DO NOTHING}) and work
 * through its bookings the same way.
 *
 * <p><b>One booking, one short transaction</b>, never the whole event in one:
 * the booking row is locked (the lock every confirm, cancel and expiry takes
 * first), re-checked, its tickets released to stock
 * ({@link StockLedger#release}), and it is CANCELLED with reason
 * {@link Booking.CancelReason#ORGANIZER_CANCELLED}. A paid booking also gets a
 * refund-owed row ({@link RefundRecorder}) and {@code availabilityReleased},
 * which is what the reports count as a refund; an unpaid hold gets neither.
 * The V5 trigger takes the tickets off the gate. A booking that fails is
 * logged and picked up again by the next run. The cancelled-booking notice
 * goes out after each commit ({@code BookingCancelledNotificationListener}).
 *
 * <p><b>Nothing can sneak in afterwards.</b> New bookings ask event-service
 * live before every sale, and a cancelled event answers CANCELLED. A booking
 * created in the instant before the cancel committed is caught because the
 * job keeps looking at an event for two days after its cancellation; and a
 * payment that lands on a cancelled hold is a refund owed, never a ticket
 * ({@code BookingService.confirmUnderLock}).
 */
@Service
@Slf4j
public class EventCancellationService {

    /** Bookings read per batch; each is then handled in its own transaction. */
    static final int BATCH = 200;
    /** How long an event is looked at again after its cancellation. */
    static final Duration LOOK_AGAIN_FOR = Duration.ofDays(2);
    /** How far back the catch-up read starts when nothing is known yet. */
    static final Duration FIRST_LOOK_BACK = Duration.ofDays(30);

    private final BookingRepository bookings;
    private final EventCancellationRepository cancellations;
    private final RefundRecorder refundRecorder;
    private final StockLedger stockLedger;
    private final ApplicationEventPublisher publisher;
    private final ObjectProvider<EventServiceClient> eventClient;
    private final TransactionTemplate tx;
    private final String internalToken;
    private final Duration sweepBudget;

    public EventCancellationService(BookingRepository bookings,
                                    EventCancellationRepository cancellations,
                                    RefundRecorder refundRecorder,
                                    com.innbucks.bookingservice.repository.CategoryInventoryRepository categoryInventory,
                                    ApplicationEventPublisher publisher,
                                    ObjectProvider<EventServiceClient> eventClient,
                                    PlatformTransactionManager transactionManager,
                                    @Value("${innbucks.internal-api-token:}") String internalToken,
                                    @Value("${app.booking.event-cancellation.sweep-budget:PT40S}") Duration sweepBudget) {
        this.bookings = bookings;
        this.cancellations = cancellations;
        this.refundRecorder = refundRecorder;
        this.stockLedger = new StockLedger(categoryInventory);
        this.publisher = publisher;
        this.eventClient = eventClient;
        this.tx = new TransactionTemplate(transactionManager);
        this.internalToken = internalToken;
        this.sweepBudget = sweepBudget;
    }

    /** Seat sales (TIC-40): seated bookings release their seats too. Absent in hand-built tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeatingSale(com.innbucks.bookingservice.seating.SeatingSale seatingSale) {
        stockLedger.useSeating(seatingSale);
    }

    /** How far an event's bookings got. {@code complete}: none is left to cancel. */
    public record Progress(long bookingsCancelled, long refundsOwed, boolean complete) {}

    private record Handled(boolean cancelled, boolean refundOwed) {
        static final Handled NOTHING = new Handled(false, false);
    }

    /**
     * event-service's hand-over: record the cancellation, then cancel bookings
     * for at most {@code budget} (kept well under the caller's read timeout).
     * Whatever is left, the job finishes within a minute.
     */
    public Progress handOver(CancelledEventDTO notice, Duration budget) {
        register(notice);
        return process(notice.getEventId(), budget);
    }

    /** Records a cancellation once; later calls for the same event change nothing. */
    public void register(CancelledEventDTO notice) {
        if (notice == null || notice.getEventId() == null || notice.getCancelledAt() == null) {
            throw new IllegalArgumentException("eventId and cancelledAt are required");
        }
        tx.executeWithoutResult(status -> cancellations.insertIfAbsent(notice.getEventId(),
                notice.getOrganizerUuid(), clip(notice.getTitle(), 255), notice.getStartDateTime(),
                notice.getCancelledAt(), clip(notice.getReason(), 1000), LocalDateTime.now(ZoneOffset.UTC)));
    }

    /**
     * Cancels the event's active bookings until none is left or the budget is
     * spent. Safe to run any number of times, on any number of replicas: each
     * booking is re-checked under its row lock.
     */
    public Progress process(UUID eventId, Duration budget) {
        EventCancellation cancellation = cancellations.findById(eventId).orElse(null);
        if (cancellation == null) {
            return new Progress(0, 0, false);
        }
        long deadline = System.nanoTime() + budget.toNanos();
        long cancelled = 0;
        long refunds = 0;
        boolean complete = false;
        while (System.nanoTime() < deadline) {
            List<UUID> ids = bookings.findActiveIdsByEvent(eventId, BATCH);
            if (ids.isEmpty()) {
                complete = true;
                break;
            }
            int handled = 0;
            for (UUID bookingId : ids) {
                if (System.nanoTime() >= deadline) {
                    break;
                }
                try {
                    Handled result = cancelOne(bookingId, cancellation);
                    if (result.cancelled()) {
                        cancelled++;
                        handled++;
                    }
                    if (result.refundOwed()) {
                        refunds++;
                    }
                } catch (RuntimeException ex) {
                    log.warn("Event cancellation: booking not cancelled this run eventId={} bookingId={} cause={}",
                            eventId, bookingId, ex.toString());
                }
            }
            if (handled == 0) {
                // Every booking of the batch failed: leave them to the next run
                // rather than spin on them now.
                break;
            }
        }
        long cancelledNow = cancelled;
        long refundsNow = refunds;
        boolean done = complete;
        tx.executeWithoutResult(status -> {
            if (cancelledNow > 0 || refundsNow > 0) {
                cancellations.addProgress(eventId, cancelledNow, refundsNow);
            }
            if (done) {
                cancellations.markCompleted(eventId, LocalDateTime.now(ZoneOffset.UTC));
            }
        });
        EventCancellation after = cancellations.findById(eventId).orElse(cancellation);
        if (cancelledNow > 0) {
            log.info("Event cancellation progress eventId={} cancelledNow={} refundsNow={} complete={}",
                    eventId, cancelledNow, refundsNow, done);
        }
        return new Progress(after.getBookingsCancelled(), after.getRefundsOwed(), done);
    }

    private Handled cancelOne(UUID bookingId, EventCancellation cancellation) {
        return tx.execute(status -> {
            Booking booking = bookings.lockById(bookingId).orElse(null);
            if (booking == null || (booking.getStatus() != Booking.BookingStatus.PENDING
                    && booking.getStatus() != Booking.BookingStatus.CONFIRMED)) {
                return Handled.NOTHING;
            }
            Hibernate.initialize(booking.getItems());
            boolean paid = booking.getStatus() == Booking.BookingStatus.CONFIRMED;
            if (!booking.isAvailabilityReleased()) {
                stockLedger.release(booking, paid);
            }
            boolean refundOwed = false;
            if (paid) {
                // The reports' refund marker (OrganizerReportRepository.findReversed).
                booking.setAvailabilityReleased(true);
                refundOwed = refundRecorder.record(booking, BookingRefund.Reason.EVENT_CANCELLED,
                        cancellation.getTitle(), "event-cancelled") != null;
            }
            booking.setStatus(Booking.BookingStatus.CANCELLED);
            booking.setCancelReason(Booking.CancelReason.ORGANIZER_CANCELLED);
            bookings.save(booking);
            publisher.publishEvent(BookingDomainEvent.BookingCancelled.of(booking));
            return new Handled(true, refundOwed);
        });
    }

    /**
     * Every minute: read the cancellations event-service has that this service
     * may not, then work through every event still being cancelled or
     * cancelled in the last two days, within one budget.
     */
    @Scheduled(fixedDelayString = "${app.booking.event-cancellation.poll-interval-ms:60000}",
            initialDelayString = "${app.booking.event-cancellation.initial-delay-ms:30000}")
    @SchedulerLock(name = "EventCancellationService.sweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT10S")
    public void sweep() {
        catchUp();
        long deadline = System.nanoTime() + sweepBudget.toNanos();
        LocalDateTime lookAgainSince = LocalDateTime.now(ZoneOffset.UTC).minus(LOOK_AGAIN_FOR);
        for (EventCancellation cancellation : cancellations.findToSweep(lookAgainSince)) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                log.info("Event cancellation sweep stopped at its budget; the next run carries on");
                return;
            }
            try {
                process(cancellation.getEventId(), Duration.ofNanos(left));
            } catch (RuntimeException ex) {
                log.warn("Event cancellation sweep failed eventId={} cause={}",
                        cancellation.getEventId(), ex.toString());
            }
        }
    }

    static final int CATCH_UP_PAGE = 500;
    static final int CATCH_UP_MAX_PAGES = 10;

    /** Reads cancellations from event-service since a day before the latest one known here. */
    void catchUp() {
        EventServiceClient client = eventClient.getIfAvailable();
        if (client == null) {
            return;
        }
        LocalDateTime since = cancellations.findTopByOrderByCancelledAtDesc()
                .map(c -> c.getCancelledAt().minusDays(1))
                .orElse(LocalDateTime.now(ZoneOffset.UTC).minus(FIRST_LOOK_BACK));
        // Pages by (cancelledAt, eventId), so many events cancelled at one
        // instant (the rest of a series, TIC-125) are all read, none twice.
        java.util.UUID after = null;
        try {
            for (int page = 0; page < CATCH_UP_MAX_PAGES; page++) {
                ApiResult<List<CancelledEventDTO>> answer = client.cancellations(
                        since.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), after, CATCH_UP_PAGE, internalToken);
                List<CancelledEventDTO> found = answer == null ? null : answer.getData();
                if (found == null) {
                    log.debug("Event cancellation catch-up: event-service could not be asked");
                    return;
                }
                for (CancelledEventDTO notice : found) {
                    if (notice.getEventId() != null && notice.getCancelledAt() != null) {
                        register(notice);
                    }
                }
                if (found.size() < CATCH_UP_PAGE) {
                    return;
                }
                CancelledEventDTO last = found.get(found.size() - 1);
                if (last.getCancelledAt() == null || last.getEventId() == null) {
                    return;
                }
                since = last.getCancelledAt();
                after = last.getEventId();
            }
            log.info("Event cancellation catch-up stopped after {} pages; the next run carries on",
                    CATCH_UP_MAX_PAGES);
        } catch (RuntimeException ex) {
            log.warn("Event cancellation catch-up failed cause={}", ex.toString());
        }
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
