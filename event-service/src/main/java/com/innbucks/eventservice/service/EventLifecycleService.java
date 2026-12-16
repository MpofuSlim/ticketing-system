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
import com.innbucks.eventservice.dto.lifecycle.PauseSalesRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.PostponeEventRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.TicketLimitRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.QueueRequestDTO;
import com.innbucks.eventservice.dto.SalesStatus;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventSalesWindowChange;
import com.innbucks.eventservice.entity.SeriesState;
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
    public static final String SERIES_SLOT_TAKEN = "SERIES_SLOT_TAKEN";
    /** A date paused with its whole series: resume the series (TIC-37). */
    public static final String SERIES_PAUSED = "SERIES_PAUSED";

    static final String CANCELLED_MESSAGE = "This event has been cancelled. It can't be changed.";
    static final String ENDED_CANCEL_MESSAGE = "This event has already ended. It can't be cancelled.";
    static final String ENDED_POSTPONE_MESSAGE = "This event has already ended. It can't be postponed.";
    static final String SERIES_TEMPLATE_MESSAGE =
            "This is the series itself. Cancel one of its dates, or cancel the rest of the series.";
    static final String SERIES_GENERATING_MESSAGE =
            "This date is still being set up. Try again in a few minutes.";
    static final String SERIES_SLOT_TAKEN_MESSAGE =
            "Another date in this series already starts at that time. Pick another time.";
    static final String START_NOT_FUTURE_MESSAGE = "The new start must be in the future.";
    static final String END_NOT_AFTER_START_MESSAGE = "The event end time must be after the start time.";
    static final String SAME_TIME_MESSAGE = "That is already the event's date and time.";
    static final String ENDED_PAUSE_MESSAGE = "This event has already ended. Its sales can't be paused.";
    static final String SERIES_TEMPLATE_PAUSE_MESSAGE =
            "This is the series itself. Pause one of its dates, or pause the whole series.";
    static final String SERIES_PAUSED_MESSAGE =
            "This date is paused with its whole series. Resume the series to sell it again.";
    static final int MAX_PAUSE_REASON = 500;
    public static final String SALES_ALREADY_OPEN = "SALES_ALREADY_OPEN";
    static final String SALES_ALREADY_OPEN_MESSAGE = "Ticket sales for this event are already open. The limit can "
            + "be raised or removed now, but not set or lowered.";
    public static final String QUEUE_NEEDS_SALES_START = "QUEUE_NEEDS_SALES_START";
    static final String QUEUE_NEEDS_SALES_START_MESSAGE = "The queue opens when ticket sales open. Set a sales "
            + "start in the future first, then switch the queue on.";
    static final String ENDED_QUEUE_MESSAGE = "This event has already ended. Its queue can't be changed.";
    static final String ENDED_LIMIT_MESSAGE = "This event has already ended. Its ticket limit can't be changed.";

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
            requireNotSeriesSetUp(event);
            if (event.isCancelled()) {
                log.info("Cancel repeated, event already cancelled eventId={}", eventId);
                return new Written(event, false);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_CANCEL_MESSAGE);
            }
            markCancelled(event, now, reason, actor);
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
            requireNotSeriesSetUp(event);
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
            if (event.getSeriesId() != null) {
                // A series date (TIC-125): never onto another date's start, and
                // it keeps the schedule start it was made for, so the generator
                // never makes a second date there.
                if (eventRepository.seriesStartTakenByAnother(event.getSeriesId(), newStart, event.getEventId())) {
                    throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_SLOT_TAKEN, SERIES_SLOT_TAKEN_MESSAGE);
                }
                if (event.getSeriesSlotStart() == null) {
                    event.setSeriesSlotStart(oldStart);
                }
                if (event.getSeriesPausedAt() != null && event.getSeriesPausedSalesEndAt() != null) {
                    // The series paused its sales: the end it puts back moves with the date.
                    event.setSeriesPausedSalesEndAt(
                            movedSalesEnd(event.getSeriesPausedSalesEndAt(), oldStart, newStart, newEnd));
                }
            }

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

    // ------------------------------------------------------- pause and resume sales (TIC-37)

    /**
     * Pauses ticket sales for one event (a one-off or a series date): from the
     * commit it reads SALES_PAUSED and booking-service refuses every NEW
     * booking, on every channel, with 409 SALES_PAUSED. The event stays listed,
     * every ticket stays valid, and a hold made before the pause can still be
     * paid. Already paused = no change (200, the event as it is). Nobody is
     * messaged: the event page says it.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO pauseSales(UUID eventId, PauseSalesRequestDTO request) {
        String reason = clip(clean(request == null ? null : request.getReason()), MAX_PAUSE_REASON);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            requireMayChange(event, "pause sales for");
            requireNotSeriesItself(event);
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_PAUSE_MESSAGE);
            }
            if (event.getSalesPausedAt() != null) {
                return new Written(event, false);
            }
            event.setSalesPausedAt(now);
            event.setSalesPauseReason(reason);
            event.setSalesPausedBy(actorName());
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event sales paused eventId={}", eventId);
            return new Written(saved, true);
        });
        return eventMapper.toDTO(written.event());
    }

    /**
     * Resumes sales the event's own pause stopped. A date paused with its
     * whole series is 409 SERIES_PAUSED (resume the series); a date paused
     * both ways has its own pause lifted and stays paused with its series.
     * Not paused = no change.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO resumeSales(UUID eventId) {
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            requireMayChange(event, "resume sales for");
            requireNotSeriesItself(event);
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (event.getSalesPausedAt() == null) {
                if (event.getSeriesPausedAt() != null) {
                    throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_PAUSED, SERIES_PAUSED_MESSAGE);
                }
                return new Written(event, false);
            }
            event.setSalesPausedAt(null);
            event.setSalesPauseReason(null);
            event.setSalesPausedBy(null);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event sales resumed eventId={}", eventId);
            return new Written(saved, true);
        });
        return eventMapper.toDTO(written.event());
    }

    // ------------------------------------------------------- ticket limit per buyer (TIC-53)

    /**
     * Sets or removes the most tickets one buyer may hold or buy for the event
     * (InnBucks staff only; the controller checks the role). booking-service
     * reads it live on every sale. A limit is SET or LOWERED only before sales
     * open, so early buyers were never held to a looser rule than later ones;
     * it may be RAISED or REMOVED at any time. A series template's limit is
     * copied to the dates made afterwards. Unchanged = no write.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO setTicketLimit(UUID eventId, TicketLimitRequestDTO request) {
        Integer wanted = request == null ? null : request.getMaxTicketsPerPhone();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_LIMIT_MESSAGE);
            }
            Integer current = event.getMaxTicketsPerPhone();
            if (Objects.equals(current, wanted)) {
                return new Written(event, false);
            }
            if (tightens(current, wanted) && salesOpen(event, now)) {
                throw new ApiProblemException(HttpStatus.CONFLICT, SALES_ALREADY_OPEN, SALES_ALREADY_OPEN_MESSAGE);
            }
            event.setMaxTicketsPerPhone(wanted);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event ticket limit changed eventId={} from={} to={} by={}", eventId, current, wanted,
                    actorName());
            return new Written(saved, true);
        });
        return eventMapper.toDTO(written.event());
    }

    // ------------------------------------------------------- ZWG pricing (TIC-180)

    static final String ENDED_ZWG_MESSAGE = "This event has already ended. Its currencies can't be changed.";
    static final String ZWG_PRICING_INVALID = "Use NONE, OFFICIAL_RATE or OWN_PRICES.";

    /**
     * Sets whether the event also sells in ZWG and how its ZWG prices are set
     * (TIC-180): the event's organizer, SUPER_ADMIN or PRODUCT_MANAGER. NONE /
     * null = USD only. It may change at any time before the event ends: a
     * booking already made keeps the currency and price fixed on it. A series
     * template's setting is copied to the dates made afterwards. Unchanged =
     * no write.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO setZwgPricing(
            UUID eventId, com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO request) {
        com.innbucks.eventservice.entity.ZwgPricing wanted = parseZwgPricing(
                request == null ? null : request.getZwgPricing());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            requireMayChange(event, "change the currencies of");
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_ZWG_MESSAGE);
            }
            com.innbucks.eventservice.entity.ZwgPricing current = event.getZwgPricing();
            if (current == wanted) {
                return new Written(event, false);
            }
            event.setZwgPricing(wanted);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event ZWG pricing changed eventId={} from={} to={} by={}", eventId, current, wanted,
                    actorName());
            return new Written(saved, true);
        });
        return eventMapper.toDTO(written.event());
    }

    /** NONE, blank or null = USD only; any letter case; anything else is a 400 on {@code zwgPricing}. */
    static com.innbucks.eventservice.entity.ZwgPricing parseZwgPricing(String value) {
        if (value == null || value.isBlank() || "NONE".equalsIgnoreCase(value.trim())) {
            return null;
        }
        try {
            return com.innbucks.eventservice.entity.ZwgPricing.valueOf(
                    value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new com.innbucks.eventservice.exception.FieldErrorsException(
                    java.util.Map.of("zwgPricing", ZWG_PRICING_INVALID));
        }
    }

    // ------------------------------------------------------- on-sale queue (TIC-52)

    /**
     * Switches the event's on-sale queue on, changes its admission rate, or
     * switches it off (InnBucks staff only; the controller checks the role).
     * The queue opens when ticket sales open, so switching it ON needs a sales
     * start still in the future (409 {@value #QUEUE_NEEDS_SALES_START}):
     * everyone who joins before it is put in a random order at the open. The
     * rate may change, and the queue may be switched off, at any time.
     * Unchanged = no write.
     */
    public com.innbucks.eventservice.dto.EventResponseDTO setQueue(UUID eventId, QueueRequestDTO request) {
        Integer wanted = request == null ? null : request.getAdmitPerMinute();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Written written = inWritePhase(() -> {
            Event event = lockedEvent(eventId);
            if (event.isCancelled()) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_CANCELLED, CANCELLED_MESSAGE);
            }
            if (!now.isBefore(event.getEndDateTime())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, EVENT_ENDED, ENDED_QUEUE_MESSAGE);
            }
            Integer current = event.getQueueAdmitPerMinute();
            if (Objects.equals(current, wanted)) {
                return new Written(event, false);
            }
            if (current == null && (event.getSalesStartAt() == null || !now.isBefore(event.getSalesStartAt()))) {
                throw new ApiProblemException(HttpStatus.CONFLICT, QUEUE_NEEDS_SALES_START,
                        QUEUE_NEEDS_SALES_START_MESSAGE);
            }
            event.setQueueAdmitPerMinute(wanted);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event queue changed eventId={} from={} to={} by={}", eventId, current, wanted, actorName());
            return new Written(saved, true);
        });
        return eventMapper.toDTO(written.event());
    }

    /** Setting a limit where there was none, or lowering one. Raising or removing loosens. */
    static boolean tightens(Integer current, Integer wanted) {
        if (wanted == null) {
            return false;
        }
        return current == null || wanted < current;
    }

    /** Whether ticket sales have opened: on sale now, paused, or closed early. */
    static boolean salesOpen(Event event, LocalDateTime now) {
        SalesStatus status = SalesStatus.of(event.isActive(), event.isRejected(), event.isCancelled(),
                event.isSalesPaused(), event.getSalesStartAt(), event.getSalesEndAt(), event.getEndDateTime(), now);
        return status == SalesStatus.ON_SALE || status == SalesStatus.SALES_PAUSED
                || status == SalesStatus.SALES_CLOSED;
    }

    /** The series' template and a date still being set up are not paused one at a time. */
    private static void requireNotSeriesItself(Event event) {
        if (SeriesState.isTemplate(event)) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_EVENT, SERIES_TEMPLATE_PAUSE_MESSAGE);
        }
        if (SeriesState.GENERATING.equals(event.getSeriesState())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_EVENT, SERIES_GENERATING_MESSAGE);
        }
    }

    private static String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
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

    // --------------------------------------------------- the rest of a series

    /** How long cancelling the rest of a series hands dates over inline; the rest is caught up within a minute. */
    static final Duration SERIES_HAND_OVER_BUDGET = Duration.ofSeconds(20);

    /**
     * After the rest of a series was cancelled and committed (TIC-125): hands
     * each date to booking-service while the budget lasts (the rest are found
     * by booking-service's catch-up within a minute), then tells the staff
     * once for the whole series. Best-effort: never throws.
     */
    public void afterSeriesCancelled(List<Event> dates, String seriesTitle, UUID organizerUuid) {
        if (dates.isEmpty()) {
            return;
        }
        long deadline = System.nanoTime() + SERIES_HAND_OVER_BUDGET.toNanos();
        int handed = 0;
        for (Event date : dates) {
            if (System.nanoTime() >= deadline) {
                log.info("Series cancellation hand-over stopped at its budget handed={} left={}; "
                        + "booking-service catches up", handed, dates.size() - handed);
                break;
            }
            try {
                bookingCancellationGateway.cancelBookings(date.getEventId(), date.getTenantUserUuid(),
                        date.getTitle(), date.getStartDateTime(), date.getCancelledAt(),
                        date.getCancellationReason());
                handed++;
            } catch (RuntimeException ex) {
                log.warn("Series date hand-over failed eventId={} cause={}", date.getEventId(), ex.toString());
            }
        }
        announceSeriesCancelled(dates, seriesTitle, organizerUuid);
    }

    private void announceSeriesCancelled(List<Event> dates, String seriesTitle, UUID organizerUuid) {
        if (staffNotificationGateway == null) {
            return;
        }
        try {
            Event first = dates.get(0);
            String organizer = organizerName(organizerUuid);
            String title = seriesTitle == null || seriesTitle.isBlank() ? first.getTitle() : seriesTitle.trim();
            title = title == null || title.isBlank() ? "a series" : title.trim();
            String subject = "Series cancelled: " + title;
            staffNotificationGateway.notifyReviewStaff(StaffNotificationGateway.EVENT_CANCELLED,
                    first.getEventId(),
                    subject.length() <= 200 ? subject : subject.substring(0, 197) + "...",
                    organizer + " cancelled " + dates.size() + (dates.size() == 1 ? " date" : " dates")
                            + " of \"" + title + "\", from " + inWords(first.getStartDateTime())
                            + ". Their bookings are being cancelled, and every paid booking is on the refunds "
                            + "owed list. Reason given: " + first.getCancellationReason(),
                    organizerUuid, organizer);
        } catch (RuntimeException ex) {
            log.warn("Series cancel staff notice failed cause={}", ex.toString());
        }
    }

    // ------------------------------------------------------------- internal

    /**
     * Events cancelled at or after {@code since}, oldest first, at most
     * {@code limit} (1..500): booking-service's catch-up read.
     */
    @Transactional(readOnly = true)
    public List<CancelledEventDTO> cancelledSince(LocalDateTime since, int limit) {
        return cancelledSince(since, null, limit);
    }

    /**
     * The same, continuing after {@code afterId} at {@code since} when given
     * (TIC-125): the caller passes the last row it read, so a page of many
     * events cancelled at one instant never repeats or skips one.
     */
    @Transactional(readOnly = true)
    public List<CancelledEventDTO> cancelledSince(LocalDateTime since, UUID afterId, int limit) {
        int size = Math.max(1, Math.min(limit, 500));
        List<Event> page = afterId == null
                ? eventRepository.findCancelledSince(since, PageRequest.of(0, size))
                : eventRepository.findCancelledAfter(since, afterId, PageRequest.of(0, size));
        return page.stream()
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

    /**
     * A made series date is cancelled or postponed like any event (TIC-125);
     * the series' template and a date still being set up are not.
     */
    private static void requireNotSeriesSetUp(Event event) {
        if (SeriesState.isTemplate(event)) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_EVENT, SERIES_TEMPLATE_MESSAGE);
        }
        if (SeriesState.GENERATING.equals(event.getSeriesState())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SERIES_EVENT, SERIES_GENERATING_MESSAGE);
        }
    }

    /**
     * Marks an event cancelled (the one place it is done): unpublished for
     * good, and out of any series pause, so a resume never touches it. A series
     * date keeps the schedule start it was made for (TIC-125), so the series'
     * later time moves carry that start along and the generator never makes a
     * new date there.
     */
    public static void markCancelled(Event event, LocalDateTime now, String reason, String actor) {
        event.setActive(false);
        event.setCancelledAt(now);
        event.setCancellationReason(reason);
        event.setCancelledBy(actor);
        if (event.getSeriesId() != null && event.getSeriesSlotStart() == null) {
            event.setSeriesSlotStart(event.getStartDateTime());
        }
        if (event.getSeriesPausedAt() != null) {
            event.setSeriesPausedAt(null);
            event.setSeriesPausedSalesEndAt(null);
        }
        // Its own sales pause (TIC-37) too: a cancelled event sells nothing anyway.
        event.setSalesPausedAt(null);
        event.setSalesPauseReason(null);
        event.setSalesPausedBy(null);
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
