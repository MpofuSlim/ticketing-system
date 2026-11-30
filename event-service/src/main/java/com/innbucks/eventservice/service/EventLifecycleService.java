package com.innbucks.eventservice.service;

import com.innbucks.eventservice.cache.PublicEventCatalog;
import com.innbucks.eventservice.client.BookingCancellationGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.StaffNotificationGateway;
import com.innbucks.eventservice.config.MarketTimeZone;
import com.innbucks.eventservice.dto.OrganizerDTO;
import com.innbucks.eventservice.dto.lifecycle.CancelEventRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.CancelledEventDTO;
import com.innbucks.eventservice.dto.lifecycle.EventCancellationDTO;
import com.innbucks.eventservice.dto.lifecycle.PostponeEventRequestDTO;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventSalesWindowChange;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.mapper.EventMapper;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.repository.EventSalesWindowChangeRepository;
import com.innbucks.eventservice.security.AuthenticatedCaller;
import com.innbucks.eventservice.util.HtmlSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Cancelling and postponing an event (TIC-58). Owner decisions (2026-11-30):
 * the organizer decides, with no InnBucks approval; a cancellation refunds
 * every buyer in full; a postponement moves the SAME event to its new time
 * (tickets, QR codes and numbers stay valid), keeps it selling, and gives
 * buyers a refund window the organizer chooses (0 days = none).
 *
 * <p>Who: the event's organizer, SUPER_ADMIN and PRODUCT_MANAGER, never the
 * read-only PRODUCT_OFFICER (the controllers' {@code @PreAuthorize} keeps it
 * out; this class checks ownership).
 *
 * <p>Shape: every change is one short write transaction that locks the event
 * row; whatever it tells another service runs after the commit, with no
 * transaction open. The bookings of a cancelled event belong to
 * booking-service, which is handed the cancellation at once
 * ({@link BookingCancellationGateway}) and also reads every cancellation
 * through {@link #cancelledSince}, so nothing is lost when the hand-over fails.
 */
@Service
@Slf4j
public class EventLifecycleService {

    public static final String EVENT_CANCELLED = "EVENT_CANCELLED";
    public static final String EVENT_ENDED = "EVENT_ENDED";
    public static final String SERIES_EVENT = "SERIES_EVENT";

    static final String CANCELLED_MESSAGE = "This event has been cancelled. It can't be changed.";
    static final String ENDED_CANCEL_MESSAGE = "This event has already ended. It can't be cancelled.";
    static final String ENDED_POSTPONE_MESSAGE = "This event has already ended. It can't be postponed.";
    static final String SERIES_MESSAGE =
            "This event belongs to a series. Cancelling or postponing a series date is not available yet.";
    static final String START_NOT_FUTURE_MESSAGE = "The new start must be in the future.";
    static final String END_NOT_AFTER_START_MESSAGE = "The event end time must be after the start time.";
    static final String SAME_TIME_MESSAGE = "That is already the event's date and time.";

    static final int MAX_REASON = 1000;

    private static final DateTimeFormatter NOTICE_TIME =
            DateTimeFormatter.ofPattern("EEE d MMM yyyy 'at' HH:mm", Locale.ENGLISH);

    private final EventRepository eventRepository;
    private final MarketTimeZone marketTimeZone;
    private final EventMapper eventMapper;
    private final PublicEventCatalog publicEventCatalog;
    private final BookingCancellationGateway bookingCancellationGateway;
    private final BookingNotificationGateway bookingNotificationGateway;

    private TransactionTemplate transactionTemplate;
    private EventSalesWindowChangeRepository salesWindowChanges;
    private StaffNotificationGateway staffNotificationGateway;
    private OrganizerGateway organizerGateway;

    public EventLifecycleService(EventRepository eventRepository,
                                 MarketTimeZone marketTimeZone,
                                 EventMapper eventMapper,
                                 PublicEventCatalog publicEventCatalog,
                                 BookingCancellationGateway bookingCancellationGateway,
                                 BookingNotificationGateway bookingNotificationGateway) {
        this.eventRepository = eventRepository;
        this.marketTimeZone = marketTimeZone;
        this.eventMapper = eventMapper;
        this.publicEventCatalog = publicEventCatalog;
        this.bookingCancellationGateway = bookingCancellationGateway;
        this.bookingNotificationGateway = bookingNotificationGateway;
    }

    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    @Autowired(required = false)
    public void setSalesWindowChanges(EventSalesWindowChangeRepository salesWindowChanges) {
        this.salesWindowChanges = salesWindowChanges;
    }

    @Autowired(required = false)
    public void setStaffNotificationGateway(StaffNotificationGateway staffNotificationGateway) {
        this.staffNotificationGateway = staffNotificationGateway;
    }

    @Autowired(required = false)
    public void setOrganizerGateway(OrganizerGateway organizerGateway) {
        this.organizerGateway = organizerGateway;
    }

    private record Written(Event event, boolean changed) {}

    // ------------------------------------------------------------------ cancel

    /**
     * Cancels the event for good: it sells nothing from the commit on, and
     * booking-service cancels its bookings and records what each buyer is
     * owed. Calling it again on a cancelled event changes nothing and hands
     * the cancellation to booking-service again (safe: it is idempotent there),
     * so a console that lost the first answer can simply retry.
     */
    public EventCancellationDTO cancel(UUID eventId, CancelEventRequestDTO request) {
        String reason = clean(request == null ? null : request.getReason());
        if (reason == null) {
            throw new BadRequestException("Say why the event is cancelled. The buyers are told.");
        }
        String actor = actorName();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            requireMayChange(event, "cancel");
            requireNotSeries(event);
            if (event.isCancelled()) {
                log.info("Cancel repeated, event already cancelled eventId={}", eventId);
                return new Written(event, false);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_CANCEL_MESSAGE);
            }
            event.setActive(false);
            event.setCancelledAt(now);
            event.setCancellationReason(reason);
            event.setCancelledBy(actor);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event cancelled eventId={} by={}", eventId, actor);
            return new Written(saved, true);
        });

        Event event = written.event();
        Optional<BookingCancellationGateway.Progress> progress = bookingCancellationGateway.cancelBookings(
                event.getEventId(), event.getTenantUserUuid(), event.getTitle(), event.getStartDateTime(),
                event.getCancelledAt(), event.getCancellationReason());
        if (written.changed()) {
            announceCancelled(event);
        }
        EventCancellationDTO.Bookings bookings = progress
                .map(p -> EventCancellationDTO.Bookings.builder()
                        .status(p.complete() ? "DONE" : "IN_PROGRESS")
                        .cancelled(p.bookingsCancelled())
                        .refundsOwed(p.refundsOwed())
                        .build())
                .orElseGet(() -> EventCancellationDTO.Bookings.builder().status("PENDING").build());
        return EventCancellationDTO.builder()
                .event(eventMapper.toDTO(event))
                .bookings(bookings)
                .build();
    }

    // ---------------------------------------------------------------- postpone

    /**
     * Moves the event to its new time in place. It keeps selling; its sales
     * end, when it has one, moves by the same distance as the start (so "sales
     * close an hour before the show" still holds), never past the new end.
     * Buyers are told the new time and, when the organizer offers one, until
     * when they may ask for their money back.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO postpone(UUID eventId, PostponeEventRequestDTO request) {
        int days = request.getRefundWindowDays() == null ? 0 : request.getRefundWindowDays();
        if (days < 0 || days > 365) {
            throw new BadRequestException("The refund window must be between 0 and 365 days.");
        }
        LocalDateTime newStart = marketTimeZone.toUtc(request.getStartDateTime());
        LocalDateTime newEnd = marketTimeZone.toUtc(request.getEndDateTime());
        String reason = clean(request.getReason());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (!newStart.isAfter(now)) {
            throw new BadRequestException(START_NOT_FUTURE_MESSAGE);
        }
        if (!newEnd.isAfter(newStart)) {
            throw new BadRequestException(END_NOT_AFTER_START_MESSAGE);
        }

        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            requireMayChange(event, "postpone");
            requireNotSeries(event);
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_POSTPONE_MESSAGE);
            }
            LocalDateTime oldStart = event.getStartDateTime();
            LocalDateTime oldEnd = event.getEndDateTime();
            if (newStart.equals(oldStart) && newEnd.equals(oldEnd)) {
                throw new BadRequestException(SAME_TIME_MESSAGE);
            }
            LocalDateTime oldSalesStart = event.getSalesStartAt();
            LocalDateTime oldSalesEnd = event.getSalesEndAt();
            LocalDateTime newSalesEnd = movedSalesEnd(oldSalesEnd, oldStart, newStart, newEnd);
            requireSalesWindow(oldSalesStart, newSalesEnd, newEnd);

            if (event.getOriginalStartDateTime() == null) {
                event.setOriginalStartDateTime(oldStart);
                event.setOriginalEndDateTime(oldEnd);
            }
            event.setStartDateTime(newStart);
            event.setEndDateTime(newEnd);
            event.setSalesEndAt(newSalesEnd);
            event.setPostponedAt(now);
            event.setPostponementReason(reason);
            event.setRefundWindowUntil(refundWindowUntil(now, days, newStart));
            Event saved = eventRepository.save(event);
            if (!Objects.equals(oldSalesEnd, newSalesEnd) && salesWindowChanges != null) {
                salesWindowChanges.save(EventSalesWindowChange.builder()
                        .eventId(saved.getEventId())
                        .changeType(EventSalesWindowChange.ChangeType.CHANGED)
                        .oldSalesStartAt(oldSalesStart)
                        .newSalesStartAt(oldSalesStart)
                        .oldSalesEndAt(oldSalesEnd)
                        .newSalesEndAt(newSalesEnd)
                        .build());
            }
            publicEventCatalog.invalidateAll();
            log.info("Event postponed eventId={} from={} to={} refundWindowUntil={}",
                    eventId, oldStart, newStart, saved.getRefundWindowUntil());
            return new Written(saved, true);
        });

        Event event = written.event();
        bookingNotificationGateway.notifyPostponed(event.getEventId(), event.getTitle(),
                inWords(event.getStartDateTime()),
                event.getRefundWindowUntil() == null ? null : inWords(event.getRefundWindowUntil()),
                event.getPostponementReason());
        return eventMapper.toDTO(event);
    }

    /**
     * The refund deadline: {@code days} from now, never past the new start
     * (a refund after the show has happened is not a postponement refund).
     * 0 days = none.
     */
    static LocalDateTime refundWindowUntil(LocalDateTime now, int days, LocalDateTime newStart) {
        if (days <= 0) {
            return null;
        }
        LocalDateTime until = now.plusDays(days);
        return until.isAfter(newStart) ? newStart : until;
    }

    /**
     * A sales end moves with the start, and never past the new end. Null stays
     * null (sales run until the event ends).
     */
    static LocalDateTime movedSalesEnd(LocalDateTime salesEnd, LocalDateTime oldStart, LocalDateTime newStart,
                                       LocalDateTime newEnd) {
        if (salesEnd == null) {
            return null;
        }
        LocalDateTime moved = salesEnd.plus(Duration.between(oldStart, newStart));
        return moved.isAfter(newEnd) ? newEnd : moved;
    }

    private static void requireSalesWindow(LocalDateTime salesStart, LocalDateTime salesEnd, LocalDateTime end) {
        if (salesStart != null && !salesStart.isBefore(end)) {
            throw new BadRequestException("Ticket sales open after the new end. Change the sales start first.");
        }
        if (salesEnd != null && salesStart != null && !salesEnd.isAfter(salesStart)) {
            throw new BadRequestException("Ticket sales would close before they open at the new time. "
                    + "Change the sales window first.");
        }
    }

    // ------------------------------------------------------------- internal

    /**
     * Events cancelled at or after {@code since}, oldest first, at most
     * {@code limit} (1..500): booking-service's catch-up read.
     */
    @Transactional(readOnly = true)
    public List<CancelledEventDTO> cancelledSince(LocalDateTime since, int limit) {
        int size = Math.max(1, Math.min(limit, 500));
        return eventRepository.findCancelledSince(since, PageRequest.of(0, size)).stream()
                .map(e -> CancelledEventDTO.builder()
                        .eventId(e.getEventId())
                        .organizerUuid(e.getTenantUserUuid())
                        .title(e.getTitle())
                        .startDateTime(e.getStartDateTime())
                        .cancelledAt(e.getCancelledAt())
                        .reason(e.getCancellationReason())
                        .build())
                .toList();
    }

    // ------------------------------------------------------------- helpers

    private Event lockedEvent(UUID eventId) {
        Event event = eventRepository.lockById(eventId).orElse(null);
        if (event == null || event.isDeleted()) {
            throw new NotFoundException("Event not found");
        }
        return event;
    }

    /** The organizer, SUPER_ADMIN or PRODUCT_MANAGER. */
    private static void requireMayChange(Event event, String action) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getAuthorities().stream().anyMatch(a ->
                "ROLE_SUPER_ADMIN".equals(a.getAuthority()) || "ROLE_PRODUCT_MANAGER".equals(a.getAuthority()))) {
            return;
        }
        UUID caller = auth == null ? null : AuthenticatedCaller.organizerUuid(auth);
        if (caller == null || !caller.equals(event.getTenantUserUuid())) {
            log.warn("Refused {} of eventId={} by a caller who does not own it", action, event.getEventId());
            throw new ForbiddenException("You are not authorized to " + action + " this event");
        }
    }

    private static void requireNotSeries(Event event) {
        if (event.getSeriesId() != null) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_EVENT, SERIES_MESSAGE);
        }
    }

    private Written inWritePhase(Supplier<Written> write) {
        return transactionTemplate == null ? write.get() : transactionTemplate.execute(status -> write.get());
    }

    private String inWords(LocalDateTime utc) {
        return NOTICE_TIME.format(marketTimeZone.toMarketLocal(utc));
    }

    /** Plain text, one paragraph, at most {@value #MAX_REASON} characters; null when nothing is left. */
    static String clean(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = HtmlSanitizer.stripAll(text).replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() <= MAX_REASON ? cleaned : cleaned.substring(0, MAX_REASON);
    }

    private static String actorName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            return null;
        }
        String name = auth.getName().trim();
        return name.length() <= 254 ? name : name.substring(0, 254);
    }

    /** Tells the event-review staff (best-effort): InnBucks pays the refunds. */
    private void announceCancelled(Event event) {
        if (staffNotificationGateway == null) {
            return;
        }
        try {
            String organizer = organizerName(event.getTenantUserUuid());
            String title = event.getTitle() == null || event.getTitle().isBlank() ? "an event" : event.getTitle().trim();
            String subject = "Event cancelled: " + title;
            staffNotificationGateway.notifyReviewStaff(StaffNotificationGateway.EVENT_CANCELLED,
                    event.getEventId(),
                    subject.length() <= 200 ? subject : subject.substring(0, 197) + "...",
                    organizer + " cancelled \"" + title + "\", which was to start "
                            + inWords(event.getStartDateTime()) + ". Its bookings are being cancelled, and every "
                            + "paid booking is on the refunds owed list. Reason given: " + event.getCancellationReason(),
                    event.getTenantUserUuid(), organizer);
        } catch (RuntimeException ex) {
            log.warn("Cancel staff notice failed eventId={} cause={}", event.getEventId(), ex.toString());
        }
    }

    private String organizerName(UUID organizerUuid) {
        if (organizerGateway != null && organizerUuid != null) {
            try {
                Map<UUID, OrganizerDTO> found = organizerGateway.organizersByUserUuids(List.of(organizerUuid));
                OrganizerDTO organizer = found == null ? null : found.get(organizerUuid);
                if (organizer != null && organizer.getBusinessName() != null
                        && !organizer.getBusinessName().isBlank()) {
                    return organizer.getBusinessName().trim();
                }
            } catch (RuntimeException ex) {
                log.debug("Organizer name unavailable organizerUuid={} cause={}", organizerUuid, ex.toString());
            }
        }
        return "An organizer";
    }
}
