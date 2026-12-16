package com.innbucks.eventservice.service;

import com.innbucks.eventservice.cache.PublicEventCatalog;
import com.innbucks.eventservice.client.BookingCancellationGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.StaffNotificationGateway;
import com.innbucks.eventservice.config.MarketTimeZone;
import com.innbucks.eventservice.dto.EventResponseDTO;
import com.innbucks.eventservice.dto.SalesStatus;
import com.innbucks.eventservice.dto.lifecycle.CancelEventRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.EventCancellationDTO;
import com.innbucks.eventservice.dto.lifecycle.PauseSalesRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.TicketLimitRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.QueueRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.PostponeEventRequestDTO;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.mapper.EventMapper;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EventLifecycleServiceTest {

    private static final UUID ORGANIZER = UUID.randomUUID();
    private static final MarketTimeZone ZW = new MarketTimeZone("ZW");

    private EventRepository repo;
    private BookingCancellationGateway cancellations;
    private BookingNotificationGateway notices;
    private StaffNotificationGateway staff;
    private EventLifecycleService service;

    @BeforeEach
    void setUp() {
        repo = mock(EventRepository.class);
        cancellations = mock(BookingCancellationGateway.class);
        notices = mock(BookingNotificationGateway.class);
        staff = mock(StaffNotificationGateway.class);
        EventMapper mapper = new EventMapper();
        service = new EventLifecycleService(repo, ZW, mapper, PublicEventCatalog.uncached(mapper),
                cancellations, notices);
        service.setStaffNotificationGateway(staff);
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));
        signedInAs(ORGANIZER, "ROLE_EVENT_ORGANIZER");
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signedInAs(UUID organizer, String role) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "organizer@example.com", null, List.of(new SimpleGrantedAuthority(role)));
        Map<String, Object> details = new HashMap<>();
        details.put(AuthDetailsKeys.ORGANIZER_UUID, organizer);
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private Event liveEvent(int daysAhead) {
        LocalDateTime start = LocalDateTime.now(ZoneOffset.UTC).plusDays(daysAhead).withNano(0);
        Event event = Event.builder()
                .eventId(UUID.randomUUID()).tenantUserUuid(ORGANIZER).title("Jazz Night")
                .venue("Reps Theatre").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(start).endDateTime(start.plusHours(4))
                .totalCapacity(100).availableTickets(100).deleted(false).active(true)
                .approvedAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(5))
                .build();
        when(repo.lockById(event.getEventId())).thenReturn(Optional.of(event));
        return event;
    }

    private static CancelEventRequestDTO reason(String text) {
        return new CancelEventRequestDTO(text);
    }

    // ------------------------------------------------------------------ cancel

    @Test
    void cancel_stopsSales_recordsWhyAndWho_andHandsTheBookingsOver() {
        Event event = liveEvent(5);
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new BookingCancellationGateway.Progress(12, 9, true)));

        EventCancellationDTO result = service.cancel(event.getEventId(), reason("  The act is <b>ill</b>.  "));

        assertFalse(event.isActive());
        assertNotNull(event.getCancelledAt());
        assertEquals("The act is ill.", event.getCancellationReason(), "plain text, trimmed");
        assertEquals("organizer@example.com", event.getCancelledBy());
        assertEquals(SalesStatus.CANCELLED, result.getEvent().getSalesStatus());
        assertEquals("DONE", result.getBookings().getStatus());
        assertEquals(12L, result.getBookings().getCancelled());
        assertEquals(9L, result.getBookings().getRefundsOwed());
        verify(cancellations).cancelBookings(eq(event.getEventId()), eq(ORGANIZER), eq("Jazz Night"),
                eq(event.getStartDateTime()), eq(event.getCancelledAt()), eq("The act is ill."));
        verify(staff).notifyReviewStaff(eq(StaffNotificationGateway.EVENT_CANCELLED), eq(event.getEventId()),
                anyString(), anyString(), eq(ORGANIZER), anyString());
    }

    @Test
    void cancel_whenBookingServiceIsBusy_isStillDone_andSaysTheBookingsArePending() {
        Event event = liveEvent(5);
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());

        EventCancellationDTO result = service.cancel(event.getEventId(), reason("Storm"));

        assertTrue(event.isCancelled());
        assertEquals("PENDING", result.getBookings().getStatus());
        assertNull(result.getBookings().getCancelled());
    }

    @Test
    void cancel_again_changesNothing_butHandsTheBookingsOverAgain() {
        Event event = liveEvent(5);
        LocalDateTime first = LocalDateTime.now(ZoneOffset.UTC).minusHours(1);
        event.setActive(false);
        event.setCancelledAt(first);
        event.setCancellationReason("Storm");
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new BookingCancellationGateway.Progress(3, 2, true)));

        service.cancel(event.getEventId(), reason("Another reason"));

        assertEquals(first, event.getCancelledAt());
        assertEquals("Storm", event.getCancellationReason());
        verify(repo, never()).save(any());
        verify(cancellations).cancelBookings(any(), any(), any(), any(), eq(first), eq("Storm"));
        verifyNoInteractions(staff);
    }

    @Test
    void cancel_refusesAnEndedEvent_theSeriesItself_aDateBeingMade_andAStranger() {
        Event ended = liveEvent(-1);
        ApiProblemException endedEx = assertThrows(ApiProblemException.class,
                () -> service.cancel(ended.getEventId(), reason("x")));
        assertEquals(EventLifecycleService.EVENT_ENDED, endedEx.getErrorCode());

        Event template = liveEvent(5);
        template.setSeriesId(UUID.randomUUID());
        template.setSeriesState("TEMPLATE");
        ApiProblemException templateEx = assertThrows(ApiProblemException.class,
                () -> service.cancel(template.getEventId(), reason("x")));
        assertEquals(EventLifecycleService.SERIES_EVENT, templateEx.getErrorCode());
        assertEquals(EventLifecycleService.SERIES_TEMPLATE_MESSAGE, templateEx.getMessage());

        Event generating = liveEvent(5);
        generating.setSeriesId(UUID.randomUUID());
        generating.setSeriesState("GENERATING");
        ApiProblemException generatingEx = assertThrows(ApiProblemException.class,
                () -> service.cancel(generating.getEventId(), reason("x")));
        assertEquals(EventLifecycleService.SERIES_EVENT, generatingEx.getErrorCode());

        Event other = liveEvent(5);
        signedInAs(UUID.randomUUID(), "ROLE_EVENT_ORGANIZER");
        assertThrows(ForbiddenException.class, () -> service.cancel(other.getEventId(), reason("x")));

        verify(repo, never()).save(any());
        verifyNoInteractions(cancellations);
    }

    @Test
    void cancel_byStaff_isAllowed_withoutOwningTheEvent() {
        Event event = liveEvent(5);
        signedInAs(null, "ROLE_PRODUCT_MANAGER");
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());

        service.cancel(event.getEventId(), reason("Licence withdrawn"));

        assertTrue(event.isCancelled());
    }

    @Test
    void cancel_withABlankReason_isRefused() {
        Event event = liveEvent(5);
        assertThrows(BadRequestException.class, () -> service.cancel(event.getEventId(), reason("  <p> </p> ")));
        assertFalse(event.isCancelled());
    }

    // ---------------------------------------------------------------- postpone

    private static PostponeEventRequestDTO postpone(LocalDateTime localStart, int hours, Integer days, String why) {
        return new PostponeEventRequestDTO(localStart, localStart.plusHours(hours), days, why);
    }

    @Test
    void postpone_movesTheEventInPlace_keepsTheOriginal_andOpensTheRefundWindow() {
        Event event = liveEvent(5);
        LocalDateTime oldStart = event.getStartDateTime();
        LocalDateTime oldEnd = event.getEndDateTime();
        LocalDateTime newLocal = ZW.toMarketLocal(oldStart.plusDays(14));

        EventResponseDTO result = service.postpone(event.getEventId(), postpone(newLocal, 4, 7, "Flooded"));

        assertEquals(oldStart.plusDays(14), event.getStartDateTime(), "market-local in, UTC stored");
        assertEquals(oldStart.plusDays(14).plusHours(4), event.getEndDateTime());
        assertEquals(oldStart, event.getOriginalStartDateTime());
        assertEquals(oldEnd, event.getOriginalEndDateTime());
        assertTrue(event.isActive(), "a postponed event keeps selling");
        assertEquals(SalesStatus.ON_SALE, result.getSalesStatus());
        assertNotNull(event.getRefundWindowUntil());
        assertTrue(event.getRefundWindowUntil().isBefore(LocalDateTime.now(ZoneOffset.UTC).plusDays(7).plusMinutes(1)));
        verify(notices).notifyPostponed(eq(event.getEventId()), eq("Jazz Night"), anyString(), anyString(),
                eq("Flooded"));
    }

    @Test
    void postpone_twice_keepsTheFirstOriginalDate() {
        Event event = liveEvent(5);
        LocalDateTime first = event.getStartDateTime();
        service.postpone(event.getEventId(), postpone(ZW.toMarketLocal(first.plusDays(7)), 4, 0, null));
        service.postpone(event.getEventId(), postpone(ZW.toMarketLocal(first.plusDays(21)), 4, 0, null));

        assertEquals(first, event.getOriginalStartDateTime());
        assertEquals(first.plusDays(21), event.getStartDateTime());
    }

    @Test
    void postpone_withZeroDays_offersNoRefund() {
        Event event = liveEvent(5);
        service.postpone(event.getEventId(), postpone(ZW.toMarketLocal(event.getStartDateTime().plusDays(7)), 4, 0, null));

        assertNull(event.getRefundWindowUntil());
        verify(notices).notifyPostponed(any(), any(), anyString(), isNull(), isNull());
    }

    @Test
    void refundWindow_neverRunsPastTheNewStart() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 30, 8, 0);
        LocalDateTime newStart = now.plusDays(3);
        assertEquals(newStart, EventLifecycleService.refundWindowUntil(now, 14, newStart));
        assertEquals(now.plusDays(2), EventLifecycleService.refundWindowUntil(now, 2, newStart));
        assertNull(EventLifecycleService.refundWindowUntil(now, 0, newStart));
    }

    @Test
    void salesEnd_movesWithTheStart_neverPastTheNewEnd() {
        LocalDateTime oldStart = LocalDateTime.of(2026, 12, 5, 17, 0);
        LocalDateTime newStart = oldStart.plusDays(14);
        assertEquals(oldStart.minusHours(1).plusDays(14),
                EventLifecycleService.movedSalesEnd(oldStart.minusHours(1), oldStart, newStart, newStart.plusHours(4)));
        assertEquals(newStart.plusHours(1),
                EventLifecycleService.movedSalesEnd(oldStart.plusHours(3), oldStart, newStart, newStart.plusHours(1)),
                "capped at the new end");
        assertNull(EventLifecycleService.movedSalesEnd(null, oldStart, newStart, newStart.plusHours(4)));
    }

    @Test
    void postpone_refusesThePast_theSameTime_aCancelledEvent_andAnEndedOne() {
        Event event = liveEvent(5);
        assertThrows(BadRequestException.class, () -> service.postpone(event.getEventId(),
                postpone(ZW.toMarketLocal(LocalDateTime.now(ZoneOffset.UTC).minusHours(1)), 4, 3, null)));
        assertThrows(BadRequestException.class, () -> service.postpone(event.getEventId(),
                new PostponeEventRequestDTO(ZW.toMarketLocal(event.getStartDateTime()),
                        ZW.toMarketLocal(event.getEndDateTime()), 3, null)));

        Event cancelled = liveEvent(5);
        cancelled.setActive(false);
        cancelled.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC));
        ApiProblemException cancelledEx = assertThrows(ApiProblemException.class, () -> service.postpone(
                cancelled.getEventId(), postpone(ZW.toMarketLocal(cancelled.getStartDateTime().plusDays(7)), 4, 3, null)));
        assertEquals(EventLifecycleService.EVENT_CANCELLED, cancelledEx.getErrorCode());

        Event ended = liveEvent(-1);
        ApiProblemException endedEx = assertThrows(ApiProblemException.class, () -> service.postpone(
                ended.getEventId(), postpone(ZW.toMarketLocal(LocalDateTime.now(ZoneOffset.UTC).plusDays(7)), 4, 3, null)));
        assertEquals(EventLifecycleService.EVENT_ENDED, endedEx.getErrorCode());

        verify(repo, never()).save(any());
        verifyNoInteractions(notices);
    }

    // ---------------------------------------------------- series dates (TIC-125)

    private Event seriesDate(int daysAhead) {
        Event date = liveEvent(daysAhead);
        date.setSeriesId(UUID.randomUUID());
        date.setSeriesState("READY");
        return date;
    }

    @Test
    void cancel_aSeriesDate_cancelsItOnItsOwn_andKeepsTheStartItWasMadeFor() {
        Event date = seriesDate(5);
        date.setSeriesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        date.setSeriesPausedSalesEndAt(date.getStartDateTime().minusHours(1));
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());

        service.cancel(date.getEventId(), reason("Rain"));

        assertNotNull(date.getCancelledAt());
        assertFalse(date.isActive());
        assertEquals(date.getStartDateTime(), date.getSeriesSlotStart(),
                "the series counts this start as made, so it is never made again");
        assertNull(date.getSeriesPausedAt(), "out of the series' pause, so a resume never touches it");
        assertNull(date.getSeriesPausedSalesEndAt());
        verify(cancellations).cancelBookings(eq(date.getEventId()), any(), any(), any(), any(), eq("Rain"));
    }

    @Test
    void postpone_aSeriesDate_keepsTheStartItWasMadeFor_onlyFromTheFirstMove() {
        Event date = seriesDate(5);
        LocalDateTime madeFor = date.getStartDateTime();
        LocalDateTime local = ZW.toMarketLocal(madeFor);

        service.postpone(date.getEventId(), postpone(local.plusDays(3), 4, 7, "Venue flooded"));
        assertEquals(madeFor, date.getSeriesSlotStart());

        service.postpone(date.getEventId(), postpone(local.plusDays(10), 4, 7, null));
        assertEquals(madeFor, date.getSeriesSlotStart(), "a second move keeps the first slot");
        assertEquals(ZW.toUtc(local.plusDays(10)), date.getStartDateTime());
    }

    @Test
    void postpone_aSeriesDate_ontoAnotherDatesTime_isRefused() {
        Event date = seriesDate(5);
        LocalDateTime newLocal = ZW.toMarketLocal(date.getStartDateTime()).plusDays(7);
        when(repo.seriesStartTakenByAnother(date.getSeriesId(), ZW.toUtc(newLocal), date.getEventId()))
                .thenReturn(true);

        ApiProblemException ex = assertThrows(ApiProblemException.class,
                () -> service.postpone(date.getEventId(), postpone(newLocal, 4, 7, null)));

        assertEquals(EventLifecycleService.SERIES_SLOT_TAKEN, ex.getErrorCode());
        assertNull(date.getSeriesSlotStart(), "nothing changed");
        verify(repo, never()).save(any());
        verifyNoInteractions(notices);
    }

    @Test
    void postpone_aPausedSeriesDate_movesTheSalesEndThePauseWillPutBack() {
        Event date = seriesDate(5);
        LocalDateTime ownEnd = date.getStartDateTime().minusHours(1);
        date.setSeriesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(2));
        date.setSeriesPausedSalesEndAt(ownEnd);
        date.setSalesEndAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(2));

        service.postpone(date.getEventId(),
                postpone(ZW.toMarketLocal(date.getStartDateTime()).plusDays(7), 4, 0, null));

        assertEquals(ownEnd.plusDays(7), date.getSeriesPausedSalesEndAt());
    }

    @Test
    void afterSeriesCancelled_handsEachDateOver_andTellsStaffOnce() {
        Event first = seriesDate(3);
        Event second = seriesDate(10);
        for (Event date : List.of(first, second)) {
            EventLifecycleService.markCancelled(date, LocalDateTime.now(ZoneOffset.UTC), "Closing", "o@example.com");
        }
        when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());

        service.afterSeriesCancelled(List.of(first, second), "Friday Comedy Night", ORGANIZER);

        verify(cancellations).cancelBookings(eq(first.getEventId()), any(), any(), any(), any(), eq("Closing"));
        verify(cancellations).cancelBookings(eq(second.getEventId()), any(), any(), any(), any(), eq("Closing"));
        verify(staff, times(1)).notifyReviewStaff(eq(StaffNotificationGateway.EVENT_CANCELLED),
                eq(first.getEventId()), eq("Series cancelled: Friday Comedy Night"),
                org.mockito.ArgumentMatchers.contains("2 dates"), eq(ORGANIZER), anyString());
    }

    @Test
    void cancelledStatus_beatsEveryOtherStatus() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 30, 8, 0);
        assertEquals(SalesStatus.CANCELLED, SalesStatus.of(false, false, true, false, null, null, now.plusDays(1), now));
        assertEquals(SalesStatus.CANCELLED, SalesStatus.of(false, true, true, false, null, null, now.minusDays(1), now));
    }

    // ------------------------------------------------------- pause and resume sales (TIC-37)

    @Test
    void pauseSales_readsSalesPaused_withTheReason_andKeepsTheEventListed() {
        Event event = liveEvent(5);

        EventResponseDTO dto = service.pauseSales(event.getEventId(),
                new PauseSalesRequestDTO("  Adding <b>seats</b>.  "));

        assertTrue(event.isActive(), "still listed");
        assertNotNull(event.getSalesPausedAt());
        assertEquals("Adding seats.", event.getSalesPauseReason());
        assertEquals("organizer@example.com", event.getSalesPausedBy());
        assertEquals(SalesStatus.SALES_PAUSED, dto.getSalesStatus());
        assertEquals(event.getSalesPausedAt(), dto.getSalesPausedAt());
        assertEquals("Adding seats.", dto.getSalesPauseReason());
        assertNull(dto.getSalesPausedWithSeries());
    }

    @Test
    void pauseSales_again_changesNothing_andNeedsNoBody() {
        Event event = liveEvent(5);
        LocalDateTime first = LocalDateTime.now(ZoneOffset.UTC).minusHours(1);
        event.setSalesPausedAt(first);

        EventResponseDTO dto = service.pauseSales(event.getEventId(), null);

        assertEquals(first, event.getSalesPausedAt());
        assertEquals(SalesStatus.SALES_PAUSED, dto.getSalesStatus());
        verify(repo, never()).save(any());
    }

    @Test
    void resumeSales_sellsAgain_underItsNormalTimes() {
        Event event = liveEvent(5);
        event.setSalesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        event.setSalesPauseReason("Adding seats.");
        event.setSalesPausedBy("organizer@example.com");

        EventResponseDTO dto = service.resumeSales(event.getEventId());

        assertNull(event.getSalesPausedAt());
        assertNull(event.getSalesPauseReason());
        assertNull(event.getSalesPausedBy());
        assertEquals(SalesStatus.ON_SALE, dto.getSalesStatus());
    }

    @Test
    void resumeSales_ofADatePausedWithItsSeries_isRefused_resumeTheSeries() {
        Event event = liveEvent(5);
        event.setSeriesId(UUID.randomUUID());
        event.setSeriesState("READY");
        event.setSeriesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));

        ApiProblemException ex = assertThrows(ApiProblemException.class,
                () -> service.resumeSales(event.getEventId()));
        assertEquals(EventLifecycleService.SERIES_PAUSED, ex.getErrorCode());
        assertEquals(SalesStatus.SALES_PAUSED, new EventMapper().toDTO(event).getSalesStatus());
        assertEquals(Boolean.TRUE, new EventMapper().toDTO(event).getSalesPausedWithSeries());
    }

    @Test
    void pauseSales_refusesACancelledOrEndedEvent_theSeriesItself_andAnotherOrganizer() {
        Event cancelled = liveEvent(5);
        cancelled.setActive(false);
        cancelled.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertEquals(EventLifecycleService.EVENT_CANCELLED, assertThrows(ApiProblemException.class,
                () -> service.pauseSales(cancelled.getEventId(), null)).getErrorCode());

        Event ended = liveEvent(-1);
        assertEquals(EventLifecycleService.EVENT_ENDED, assertThrows(ApiProblemException.class,
                () -> service.pauseSales(ended.getEventId(), null)).getErrorCode());

        Event template = liveEvent(5);
        template.setActive(false);
        template.setSeriesId(UUID.randomUUID());
        template.setSeriesState("TEMPLATE");
        assertEquals(EventLifecycleService.SERIES_EVENT, assertThrows(ApiProblemException.class,
                () -> service.pauseSales(template.getEventId(), null)).getErrorCode());

        Event someoneElses = liveEvent(5);
        signedInAs(UUID.randomUUID(), "ROLE_EVENT_ORGANIZER");
        assertThrows(ForbiddenException.class, () -> service.pauseSales(someoneElses.getEventId(), null));
        signedInAs(UUID.randomUUID(), "ROLE_PRODUCT_MANAGER");
        assertEquals(SalesStatus.SALES_PAUSED, service.pauseSales(someoneElses.getEventId(), null).getSalesStatus());
    }

    @Test
    void cancelling_clearsAPause() {
        Event event = liveEvent(5);
        event.setSalesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        event.setSalesPauseReason("x");

        EventLifecycleService.markCancelled(event, LocalDateTime.now(ZoneOffset.UTC), "Storm", "a@b.c");

        assertNull(event.getSalesPausedAt());
        assertNull(event.getSalesPauseReason());
    }

    // ------------------------------------------------------- ticket limit per buyer (TIC-53)

    private Event notYetOnSale() {
        Event event = liveEvent(10);
        event.setSalesStartAt(LocalDateTime.now(ZoneOffset.UTC).plusDays(2));
        return event;
    }

    @Test
    void ticketLimit_isSetBeforeSalesOpen_shownOnTheEvent_andRemovable() {
        signedInAs(UUID.randomUUID(), "ROLE_SUPER_ADMIN");
        Event event = notYetOnSale();

        EventResponseDTO dto = service.setTicketLimit(event.getEventId(), new TicketLimitRequestDTO(4));
        assertEquals(4, event.getMaxTicketsPerPhone());
        assertEquals(4, dto.getMaxTicketsPerPhone());
        assertEquals(SalesStatus.NOT_YET_ON_SALE, dto.getSalesStatus());

        dto = service.setTicketLimit(event.getEventId(), new TicketLimitRequestDTO(2));
        assertEquals(2, dto.getMaxTicketsPerPhone(), "lowered before sales open");

        dto = service.setTicketLimit(event.getEventId(), null);
        assertNull(event.getMaxTicketsPerPhone());
        assertNull(dto.getMaxTicketsPerPhone());
    }

    @Test
    void ticketLimit_onceSalesOpen_canBeRaisedOrRemoved_butNotSetOrLowered() {
        signedInAs(UUID.randomUUID(), "ROLE_PRODUCT_MANAGER");
        Event open = liveEvent(5);
        ApiProblemException ex = assertThrows(ApiProblemException.class,
                () -> service.setTicketLimit(open.getEventId(), new TicketLimitRequestDTO(4)));
        assertEquals(EventLifecycleService.SALES_ALREADY_OPEN, ex.getErrorCode());
        assertNull(open.getMaxTicketsPerPhone());

        open.setMaxTicketsPerPhone(4);
        assertEquals(EventLifecycleService.SALES_ALREADY_OPEN, assertThrows(ApiProblemException.class,
                () -> service.setTicketLimit(open.getEventId(), new TicketLimitRequestDTO(3))).getErrorCode());
        assertEquals(6, service.setTicketLimit(open.getEventId(), new TicketLimitRequestDTO(6))
                .getMaxTicketsPerPhone(), "raised");
        assertNull(service.setTicketLimit(open.getEventId(), new TicketLimitRequestDTO(null))
                .getMaxTicketsPerPhone(), "removed");

        // Paused counts as open: sales already happened.
        Event paused = liveEvent(5);
        paused.setSalesPausedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertEquals(EventLifecycleService.SALES_ALREADY_OPEN, assertThrows(ApiProblemException.class,
                () -> service.setTicketLimit(paused.getEventId(), new TicketLimitRequestDTO(4))).getErrorCode());

        // A draft never sold anything.
        Event draft = liveEvent(5);
        draft.setActive(false);
        assertEquals(4, service.setTicketLimit(draft.getEventId(), new TicketLimitRequestDTO(4))
                .getMaxTicketsPerPhone());
    }

    @Test
    void ticketLimit_unchanged_writesNothing_andACancelledOrEndedEventIsRefused() {
        signedInAs(UUID.randomUUID(), "ROLE_SUPER_ADMIN");
        Event event = liveEvent(5);
        event.setMaxTicketsPerPhone(4);
        assertEquals(4, service.setTicketLimit(event.getEventId(), new TicketLimitRequestDTO(4))
                .getMaxTicketsPerPhone());
        verify(repo, never()).save(any());

        Event cancelled = notYetOnSale();
        cancelled.setActive(false);
        cancelled.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertEquals(EventLifecycleService.EVENT_CANCELLED, assertThrows(ApiProblemException.class,
                () -> service.setTicketLimit(cancelled.getEventId(), new TicketLimitRequestDTO(4))).getErrorCode());

        Event ended = liveEvent(-1);
        assertEquals(EventLifecycleService.EVENT_ENDED, assertThrows(ApiProblemException.class,
                () -> service.setTicketLimit(ended.getEventId(), new TicketLimitRequestDTO(null))).getErrorCode());
    }

    @Test
    void ticketLimit_tightens_onlyWhenSettingOrLowering() {
        assertTrue(EventLifecycleService.tightens(null, 4));
        assertTrue(EventLifecycleService.tightens(4, 3));
        assertFalse(EventLifecycleService.tightens(4, 5));
        assertFalse(EventLifecycleService.tightens(4, null));
        assertFalse(EventLifecycleService.tightens(null, null));
    }

    // ------------------------------------------------------- ZWG pricing (TIC-180)

    @Test
    void zwgPricing_theOrganizerSetsItAnyTimeBeforeTheEnd_shownOnTheEvent_andNoneClearsIt() {
        signedInAs(ORGANIZER, "ROLE_EVENT_ORGANIZER");
        Event event = liveEvent(5);

        EventResponseDTO dto = service.setZwgPricing(event.getEventId(),
                new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("own_prices"));
        assertEquals(com.innbucks.eventservice.entity.ZwgPricing.OWN_PRICES, event.getZwgPricing());
        assertEquals("OWN_PRICES", dto.getZwgPricing());

        dto = service.setZwgPricing(event.getEventId(),
                new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("OFFICIAL_RATE"));
        assertEquals("OFFICIAL_RATE", dto.getZwgPricing(), "changed while on sale");

        dto = service.setZwgPricing(event.getEventId(),
                new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("NONE"));
        assertNull(event.getZwgPricing());
        assertNull(dto.getZwgPricing());
        assertNull(service.setZwgPricing(event.getEventId(), null).getZwgPricing());
    }

    @Test
    void zwgPricing_anotherOrganizer_unknownValue_cancelledAndEnded_areRefused() {
        signedInAs(UUID.randomUUID(), "ROLE_EVENT_ORGANIZER");
        Event event = liveEvent(5);
        assertThrows(com.innbucks.eventservice.exception.ForbiddenException.class,
                () -> service.setZwgPricing(event.getEventId(),
                        new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("OWN_PRICES")));
        assertNull(event.getZwgPricing());

        signedInAs(UUID.randomUUID(), "ROLE_PRODUCT_MANAGER");
        com.innbucks.eventservice.exception.FieldErrorsException bad = assertThrows(
                com.innbucks.eventservice.exception.FieldErrorsException.class,
                () -> service.setZwgPricing(event.getEventId(),
                        new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("ZAR")));
        assertEquals("Use NONE, OFFICIAL_RATE or OWN_PRICES.", bad.getErrors().get("zwgPricing"));

        Event cancelled = liveEvent(5);
        cancelled.setActive(false);
        cancelled.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertEquals(EventLifecycleService.EVENT_CANCELLED, assertThrows(ApiProblemException.class,
                () -> service.setZwgPricing(cancelled.getEventId(),
                        new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("OWN_PRICES")))
                .getErrorCode());

        Event ended = liveEvent(-1);
        assertEquals(EventLifecycleService.EVENT_ENDED, assertThrows(ApiProblemException.class,
                () -> service.setZwgPricing(ended.getEventId(),
                        new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("OWN_PRICES")))
                .getErrorCode());
    }

    @Test
    void zwgPricing_unchanged_writesNothing() {
        signedInAs(UUID.randomUUID(), "ROLE_SUPER_ADMIN");
        Event event = liveEvent(5);
        event.setZwgPricing(com.innbucks.eventservice.entity.ZwgPricing.OFFICIAL_RATE);
        service.setZwgPricing(event.getEventId(),
                new com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO("OFFICIAL_RATE"));
        verify(repo, never()).save(any());
    }

    // ------------------------------------------------------- on-sale queue (TIC-52)

    @Test
    void queue_isSwitchedOnBeforeSalesOpen_opensWithTheSales_andShowsOnTheEvent() {
        signedInAs(UUID.randomUUID(), "ROLE_SUPER_ADMIN");
        Event event = notYetOnSale();

        EventResponseDTO dto = service.setQueue(event.getEventId(), new QueueRequestDTO(300));
        assertEquals(300, event.getQueueAdmitPerMinute());
        assertEquals(300, dto.getQueue().getAdmitPerMinute());
        assertEquals(event.getSalesStartAt(), dto.getQueue().getOpensAt());

        // The rate can change and the queue can go off at any time, sales open or not.
        event.setSalesStartAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5));
        assertEquals(50, service.setQueue(event.getEventId(), new QueueRequestDTO(50)).getQueue().getAdmitPerMinute());
        assertNull(service.setQueue(event.getEventId(), null).getQueue());
        assertNull(event.getQueueAdmitPerMinute());
    }

    @Test
    void queue_cannotBeSwitchedOn_withoutAFutureSalesStart() {
        signedInAs(UUID.randomUUID(), "ROLE_PRODUCT_MANAGER");
        Event noStart = liveEvent(5);
        assertEquals(EventLifecycleService.QUEUE_NEEDS_SALES_START, assertThrows(ApiProblemException.class,
                () -> service.setQueue(noStart.getEventId(), new QueueRequestDTO(300))).getErrorCode());

        Event started = liveEvent(5);
        started.setSalesStartAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertEquals(EventLifecycleService.QUEUE_NEEDS_SALES_START, assertThrows(ApiProblemException.class,
                () -> service.setQueue(started.getEventId(), new QueueRequestDTO(300))).getErrorCode());
        assertNull(started.getQueueAdmitPerMinute());

        Event ended = liveEvent(-1);
        assertEquals(EventLifecycleService.EVENT_ENDED, assertThrows(ApiProblemException.class,
                () -> service.setQueue(ended.getEventId(), null)).getErrorCode());
    }
}
