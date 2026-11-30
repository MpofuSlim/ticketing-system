package com.innbucks.eventservice.service;

import com.innbucks.eventservice.cache.PublicEventCatalog;
import com.innbucks.eventservice.client.BookingGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.SeatLayoutGateway;
import com.innbucks.eventservice.config.MarketTimeZone;
import com.innbucks.eventservice.dto.LocationDTO;
import com.innbucks.eventservice.dto.series.FutureDatesRequestDTO;
import com.innbucks.eventservice.dto.series.FuturePriceRequestDTO;
import com.innbucks.eventservice.dto.series.SeriesChangeDTO;
import com.innbucks.eventservice.dto.series.SeriesChangeDTO.DateChange;
import com.innbucks.eventservice.dto.series.SeriesChangeDTO.Outcome;
import com.innbucks.eventservice.dto.series.SeriesScheduleRequestDTO;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.entity.EventSalesWindowChange;
import com.innbucks.eventservice.entity.EventSeries;
import com.innbucks.eventservice.entity.Location;
import com.innbucks.eventservice.entity.SeriesState;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.ConflictException;
import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.exception.ServiceUnavailableException;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.repository.EventSalesWindowChangeRepository;
import com.innbucks.eventservice.repository.EventSeriesRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Changing a series after set-up (TIC-71). Tuesday 1 December 2026, 10:00 in
 * Harare (08:00 UTC); the series runs on Fridays at 19:00 and 21:30, so its
 * first dates are Friday 4 December at 17:00 and 19:30 UTC.
 */
class SeriesEditServiceTest {

    private static final LocalDateTime NOW_UTC = LocalDateTime.of(2026, 12, 1, 8, 0);
    private static final UUID ORGANIZER = UUID.randomUUID();
    private static final UUID SERIES = UUID.randomUUID();
    private static final UUID TEMPLATE = UUID.randomUUID();

    private final EventSeriesRepository seriesRepo = mock(EventSeriesRepository.class);
    private final EventRepository events = mock(EventRepository.class);
    private final BookingGateway bookings = mock(BookingGateway.class);
    private final BookingNotificationGateway notices = mock(BookingNotificationGateway.class);
    private final SeatLayoutGateway seats = mock(SeatLayoutGateway.class);
    private final EventSalesWindowChangeRepository windowChanges = mock(EventSalesWindowChangeRepository.class);
    private final Map<UUID, Event> store = new LinkedHashMap<>();
    private final List<EventSalesWindowChange> recorded = new ArrayList<>();
    private EventSeries series;
    private SeriesPauses pauses;
    private SeriesEditService service;

    @BeforeEach
    void setUp() {
        series = EventSeries.builder()
                .seriesId(SERIES).templateEventId(TEMPLATE).tenantUserUuid(ORGANIZER)
                .status(EventSeries.Status.ACTIVE)
                .daysOfWeek(new ArrayList<>(List.of("FRIDAY")))
                .startTimes(new ArrayList<>(List.of("19:00", "21:30")))
                .skipDates(new ArrayList<>()).extraStarts(new ArrayList<>())
                .durationMinutes(120).startDate(LocalDate.of(2026, 12, 1)).bookingWindowDays(60)
                .salesOpenMinutesBefore(20160).salesCloseMinutesBefore(30)
                .version(3L)
                .build();
        when(seriesRepo.findById(SERIES)).thenAnswer(inv -> Optional.of(series));
        when(seriesRepo.save(any(EventSeries.class))).thenAnswer(inv -> inv.getArgument(0));

        store.put(TEMPLATE, Event.builder().eventId(TEMPLATE).tenantUserUuid(ORGANIZER).title("Friday Comedy Night")
                .venue("Theatre in the Park").startDateTime(utc(4, 17, 0)).endDateTime(utc(4, 19, 0))
                .active(false).deleted(false).rejected(false)
                .seriesId(SERIES).seriesState(SeriesState.TEMPLATE).build());
        when(events.findById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(events.lockById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(events.save(any(Event.class))).thenAnswer(inv -> {
            Event e = inv.getArgument(0);
            store.put(e.getEventId(), e);
            return e;
        });
        when(events.saveAll(anyIterable())).thenAnswer(inv -> inv.getArgument(0));
        when(events.findUpcomingSeriesDates(any(), any(), any())).thenReturn(Page.empty());
        when(events.findFutureSeriesDates(eq(SERIES), any())).thenAnswer(inv ->
                dates(e -> !e.isDeleted() && !e.isCancelled() && e.getStartDateTime().isAfter(inv.getArgument(1))));
        when(events.findFutureSeriesDatesWithDeleted(eq(SERIES), any())).thenAnswer(inv ->
                dates(e -> e.getStartDateTime().isAfter(inv.getArgument(1))));
        when(events.findSeriesStartsFrom(eq(SERIES), any())).thenAnswer(inv ->
                dates(e -> !e.getStartDateTime().isBefore(inv.getArgument(1))).stream()
                        .map(Event::getStartDateTime).toList());
        when(events.findSeriesDatesToPause(eq(SERIES), any())).thenAnswer(inv ->
                dates(e -> !e.isDeleted() && !e.isCancelled() && e.getEndDateTime().isAfter(inv.getArgument(1))
                        && e.getSeriesPausedAt() == null));
        when(events.findSeriesPausedDates(SERIES)).thenAnswer(inv ->
                dates(e -> !e.isDeleted() && e.getSeriesPausedAt() != null));
        when(windowChanges.save(any(EventSalesWindowChange.class))).thenAnswer(inv -> {
            recorded.add(inv.getArgument(0));
            return inv.getArgument(0);
        });

        MarketTimeZone zw = new MarketTimeZone("ZW");
        Clock clock = Clock.fixed(NOW_UTC.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        EventSeriesService seriesService = new EventSeriesService(seriesRepo, events, mock(EventService.class), zw,
                new SeriesPolicy(true, 100, Duration.ofSeconds(25)));
        seriesService.setClock(clock);
        pauses = new SeriesPauses(events, windowChanges);
        service = new SeriesEditService(seriesService, seriesRepo, events, pauses, bookings, notices, seats, zw,
                mock(PublicEventCatalog.class), windowChanges, null);
        service.setClock(clock);
        lifecycle = mock(EventLifecycleService.class);
        service.setLifecycle(lifecycle);
    }

    private EventLifecycleService lifecycle;

    /** The series' dates in the store matching {@code filter}, soonest first, the template left out. */
    private List<Event> dates(Predicate<Event> filter) {
        return store.values().stream()
                .filter(e -> SERIES.equals(e.getSeriesId()) && !SeriesState.isTemplate(e))
                .filter(filter)
                .sorted(Comparator.comparing(Event::getStartDateTime))
                .toList();
    }

    private static LocalDateTime utc(int decemberDay, int hour, int minute) {
        return LocalDateTime.of(2026, 12, decemberDay, hour, minute);
    }

    /** A finished, published date of the series starting at {@code startUtc}, two hours long. */
    private Event date(LocalDateTime startUtc) {
        Event date = Event.builder().eventId(UUID.randomUUID()).tenantUserUuid(ORGANIZER)
                .title("Friday Comedy Night").venue("Theatre in the Park")
                .startDateTime(startUtc).endDateTime(startUtc.plusHours(2))
                .salesStartAt(startUtc.minusDays(14)).salesEndAt(startUtc.minusMinutes(30))
                .active(true).deleted(false).rejected(false)
                .seriesId(SERIES).seriesState(SeriesState.READY).build();
        store.put(date.getEventId(), date);
        return date;
    }

    private void bookingsAre(Map<UUID, Long> counts) {
        when(bookings.activeCountsIfKnown(anyCollection())).thenReturn(Optional.of(counts));
    }

    private static SeriesScheduleRequestDTO schedule(List<String> days, List<String> times) {
        SeriesScheduleRequestDTO r = new SeriesScheduleRequestDTO();
        r.setDaysOfWeek(days);
        r.setStartTimes(times);
        r.setDurationMinutes(120);
        r.setStartDate(LocalDate.of(2026, 12, 1));
        r.setBookingWindowDays(60);
        r.setSalesOpenMinutesBefore(20160);
        r.setSalesCloseMinutesBefore(30);
        return r;
    }

    private static DateChange row(SeriesChangeDTO result, Event date) {
        return result.getDates().stream().filter(c -> c.getEventId().equals(date.getEventId())).findFirst()
                .orElseThrow(() -> new AssertionError("no row for " + date.getStartDateTime()));
    }

    // ---- The schedule ---------------------------------------------------------

    @Test
    void movingTheSeriesToSaturdays_removesTheUnbookedFridays_keepsTheBookedOne_andDetachesTheRemoved() {
        Event booked = date(utc(4, 17, 0));
        Event late = date(utc(4, 19, 30));
        Event next = date(utc(11, 17, 0));
        bookingsAre(Map.of(booked.getEventId(), 3L));

        SeriesChangeDTO result = service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("SATURDAY"), List.of("19:00")));

        assertThat(row(result, booked).getOutcome()).isEqualTo(Outcome.KEPT_HAS_BOOKINGS);
        assertThat(row(result, booked).getActiveBookings()).isEqualTo(3L);
        assertThat(booked.isActive()).as("back on sale as it was").isTrue();
        assertThat(booked.isDeleted()).isFalse();
        assertThat(booked.getSeriesId()).isEqualTo(SERIES);

        for (Event removed : List.of(late, next)) {
            assertThat(row(result, removed).getOutcome()).isEqualTo(Outcome.REMOVED);
            assertThat(removed.isDeleted()).isTrue();
            assertThat(removed.isActive()).isFalse();
            assertThat(removed.getSeriesId()).as("its start stays free for a later schedule").isNull();
            assertThat(removed.getSeriesState()).isNull();
        }
        assertThat(series.getDaysOfWeek()).containsExactly("SATURDAY");
        assertThat(series.getStartTimes()).containsExactly("19:00");
        assertThat(store.get(TEMPLATE).getStartDateTime()).as("the new first start, Saturday 5 Dec 19:00 local")
                .isEqualTo(utc(5, 17, 0));
    }

    @Test
    void aScheduleThatStillHasEveryDate_removesNothing_andAsksNoCounts() {
        date(utc(4, 17, 0));

        SeriesChangeDTO result = service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("FRIDAY"), List.of("19:00", "21:30")));

        assertThat(result.getDates()).isEmpty();
        verify(bookings, never()).activeCountsIfKnown(anyCollection());
    }

    @Test
    void whenTheBookingsCantBeCounted_nothingChanges_andTheDatesGoBackOnSale() {
        Event late = date(utc(4, 19, 30));
        when(bookings.activeCountsIfKnown(anyCollection())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("FRIDAY"), List.of("19:00"))))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(SeriesEditService.COUNTS_UNAVAILABLE);

        assertThat(late.isActive()).isTrue();
        assertThat(late.isDeleted()).isFalse();
        assertThat(series.getStartTimes()).containsExactly("19:00", "21:30");
    }

    @Test
    void aSeriesChangedMeanwhile_isAConflict_andTheDatesGoBack() {
        Event late = date(utc(4, 19, 30));
        when(bookings.activeCountsIfKnown(anyCollection())).thenAnswer(inv -> {
            series.setVersion(4L);
            return Optional.of(Map.of());
        });

        assertThatThrownBy(() -> service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("FRIDAY"), List.of("19:00"))))
                .isInstanceOf(ConflictException.class)
                .hasMessage(SeriesEditService.SERIES_CHANGED);

        assertThat(late.isActive()).isTrue();
        assertThat(late.isDeleted()).isFalse();
    }

    @Test
    void aPassedExtraTheSeriesHad_canBeSentBack_butANewPassedOneCant() {
        series.setExtraStarts(new ArrayList<>(List.of("2026-11-27T15:00")));
        SeriesScheduleRequestDTO keep = schedule(List.of("FRIDAY"), List.of("19:00", "21:30"));
        keep.setExtraStarts(List.of("2026-11-27T15:00"));
        service.updateSchedule(ORGANIZER, false, SERIES, keep);

        SeriesScheduleRequestDTO added = schedule(List.of("FRIDAY"), List.of("19:00", "21:30"));
        added.setExtraStarts(List.of("2026-11-28T15:00"));
        assertThatThrownBy(() -> service.updateSchedule(ORGANIZER, false, SERIES, added))
                .isInstanceOfSatisfying(FieldErrorsException.class, e ->
                        assertThat(e.getErrors()).containsEntry("extraStarts[0]", "That start has passed."));
    }

    @Test
    void anEndedSeries_andSomeoneElsesSeries_areRefused() {
        assertThatThrownBy(() -> service.updateSchedule(UUID.randomUUID(), false, SERIES,
                schedule(List.of("FRIDAY"), List.of("19:00"))))
                .isInstanceOf(NotFoundException.class);
        series.setStatus(EventSeries.Status.ENDED);
        assertThatThrownBy(() -> service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("FRIDAY"), List.of("19:00"))))
                .isInstanceOf(ConflictException.class)
                .hasMessage(SeriesEditService.SERIES_ENDED);
    }

    // ---- Every future date ------------------------------------------------------

    @Test
    void moving1900To1930_movesTheRegularDates_notAnExtraStart_notATakenSlot_andMessagesOnlyTheBooked() {
        Event booked = date(utc(4, 17, 0));
        Event unbooked = date(utc(11, 17, 0));
        Event blocked = date(utc(18, 17, 0));
        Event alreadyThere = date(utc(18, 17, 30));
        series.setExtraStarts(new ArrayList<>(List.of("2026-12-24T19:00")));
        Event extra = date(utc(24, 17, 0));
        Event skipped = date(utc(25, 17, 0));
        skipped.setDeleted(true);
        skipped.setActive(false);
        bookingsAre(Map.of(booked.getEventId(), 2L));

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        FutureDatesRequestDTO.MoveStartTime move = new FutureDatesRequestDTO.MoveStartTime();
        move.setFrom("19:00");
        move.setTo("19:30");
        request.setMoveStartTime(move);
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(row(result, booked).getOutcome()).isEqualTo(Outcome.MOVED);
        assertThat(row(result, booked).getActiveBookings()).isEqualTo(2L);
        assertThat(booked.getStartDateTime()).isEqualTo(utc(4, 17, 30));
        assertThat(booked.getEndDateTime()).as("its length kept").isEqualTo(utc(4, 19, 30));
        assertThat(booked.getSalesStartAt()).isEqualTo(utc(4, 17, 30).minusDays(14));
        assertThat(booked.getSalesEndAt()).isEqualTo(utc(4, 17, 0));
        assertThat(row(result, unbooked).getOutcome()).isEqualTo(Outcome.MOVED);
        assertThat(row(result, unbooked).getActiveBookings()).isZero();
        assertThat(row(result, blocked).getOutcome()).isEqualTo(Outcome.NOT_MOVED_TAKEN);
        assertThat(blocked.getStartDateTime()).isEqualTo(utc(18, 17, 0));
        assertThat(result.getDates()).as("an extra start and a 21:30-equivalent date are not touched")
                .noneMatch(c -> c.getEventId().equals(extra.getEventId())
                        || c.getEventId().equals(alreadyThere.getEventId()));
        assertThat(extra.getStartDateTime()).isEqualTo(utc(24, 17, 0));
        assertThat(skipped.getStartDateTime()).as("a skipped date moves too, so it keeps its start blocked")
                .isEqualTo(utc(25, 17, 30));
        assertThat(result.getDates()).noneMatch(c -> c.getEventId().equals(skipped.getEventId()));

        verify(notices).notifyEventChange(eq(booked.getEventId()), eq(BookingNotificationGateway.CHANGE_UPDATED),
                eq("Friday Comedy Night"), eq("Fri 4 Dec 2026 at 19:30"), isNull());
        verify(notices, times(1)).notifyEventChange(any(), anyString(), anyString(), any(), any());
        assertThat(series.getStartTimes()).containsExactly("19:30", "21:30");
        assertThat(recorded).as("each moved live date's sales window is on its record").hasSize(2);
    }

    @Test
    void aNewVenue_reachesTheTemplateAndEveryDate_andWhenCountsAreUnknownEveryDateIsMessaged() {
        Event first = date(utc(4, 17, 0));
        Event second = date(utc(4, 19, 30));
        when(bookings.activeCountsIfKnown(anyCollection())).thenReturn(Optional.empty());

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setVenue("Reps Theatre, Harare");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(result.getDates()).extracting(DateChange::getOutcome).containsOnly(Outcome.UPDATED);
        assertThat(store.get(TEMPLATE).getVenue()).isEqualTo("Reps Theatre, Harare");
        assertThat(first.getVenue()).isEqualTo("Reps Theatre, Harare");
        assertThat(second.getVenue()).isEqualTo("Reps Theatre, Harare");
        verify(notices).notifyEventChange(eq(first.getEventId()), anyString(), anyString(), isNull(),
                eq("Reps Theatre, Harare"));
        verify(notices).notifyEventChange(eq(second.getEventId()), anyString(), anyString(), isNull(),
                eq("Reps Theatre, Harare"));
    }

    // ---- Keeping a date's own description and banner (TIC-121) ---------------

    @Test
    void aDescriptionChange_skipsADateGivenItsOwn_andSaysSo() {
        store.get(TEMPLATE).setDescription("<p>Stand-up every Friday.</p>");
        Event follows = date(utc(4, 17, 0));
        follows.setDescription("<p>Stand-up every Friday.</p>");
        Event own = date(utc(11, 17, 0));
        own.setDescription("<p>New Year special: two extra acts.</p>");

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setDescription("<p>Stand-up and music every Friday.</p>");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(store.get(TEMPLATE).getDescription()).isEqualTo("<p>Stand-up and music every Friday.</p>");
        assertThat(follows.getDescription()).isEqualTo("<p>Stand-up and music every Friday.</p>");
        assertThat(own.getDescription()).isEqualTo("<p>New Year special: two extra acts.</p>");
        assertThat(row(result, follows).getOutcome()).isEqualTo(Outcome.UPDATED);
        assertThat(row(result, follows).getKeptOwn()).isNull();
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, own).getKeptOwn()).containsExactly("description");
    }

    @Test
    void aDateWithItsOwnDescription_stillTakesTheOtherFields() {
        store.get(TEMPLATE).setDescription("Stand-up every Friday.");
        Event own = date(utc(4, 17, 0));
        own.setDescription("New Year special.");

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setDescription("Stand-up and music.");
        request.setTitle("Friday Comedy: Live");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(own.getTitle()).isEqualTo("Friday Comedy: Live");
        assertThat(own.getDescription()).isEqualTo("New Year special.");
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.UPDATED);
        assertThat(row(result, own).getKeptOwn()).containsExactly("description");
    }

    @Test
    void aDateWithNoDescription_followsASeriesWithNone() {
        Event follows = date(utc(4, 17, 0));

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setDescription("Stand-up every Friday.");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(follows.getDescription()).isEqualTo("Stand-up every Friday.");
        assertThat(row(result, follows).getOutcome()).isEqualTo(Outcome.UPDATED);
    }

    // ---- Keeping a date's own title, venue, location, category (TIC-124) ------

    @Test
    void aTitleChange_skipsADateGivenItsOwnTitle() {
        Event follows = date(utc(4, 17, 0));
        Event own = date(utc(11, 17, 0));
        own.setTitle("Christmas Special");

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setTitle("Friday Comedy: Live");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(store.get(TEMPLATE).getTitle()).isEqualTo("Friday Comedy: Live");
        assertThat(follows.getTitle()).isEqualTo("Friday Comedy: Live");
        assertThat(own.getTitle()).isEqualTo("Christmas Special");
        assertThat(row(result, follows).getOutcome()).isEqualTo(Outcome.UPDATED);
        assertThat(row(result, follows).getKeptOwn()).isNull();
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, own).getKeptOwn()).containsExactly("title");
    }

    @Test
    void aVenueChange_skipsADateAtItsOwnVenue_keepsItsPin_andMessagesOnlyTheOthers() {
        Location park = new Location(-17.82, 31.05);
        store.get(TEMPLATE).setLocation(park);
        Event follows = date(utc(4, 17, 0));
        follows.setLocation(new Location(-17.82, 31.05));
        Event own = date(utc(11, 17, 0));
        own.setVenue("Rainbow Towers, Harare");
        own.setLocation(new Location(-17.83, 31.04));

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setVenue("Reps Theatre, Harare");
        request.setLocation(new LocationDTO(-17.80, 31.06));
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(follows.getVenue()).isEqualTo("Reps Theatre, Harare");
        assertThat(follows.getLocation()).isEqualTo(new Location(-17.80, 31.06));
        assertThat(own.getVenue()).isEqualTo("Rainbow Towers, Harare");
        assertThat(own.getLocation()).isEqualTo(new Location(-17.83, 31.04));
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, own).getKeptOwn()).containsExactly("venue", "location");
        verify(notices).notifyEventChange(eq(follows.getEventId()), anyString(), anyString(), isNull(),
                eq("Reps Theatre, Harare"));
        verify(notices, never()).notifyEventChange(eq(own.getEventId()), anyString(), anyString(), any(), any());
    }

    @Test
    void aPinChange_skipsADateWithItsOwnPin_andItsVenueStays() {
        store.get(TEMPLATE).setLocation(new Location(-17.82, 31.05));
        Event follows = date(utc(4, 17, 0));
        follows.setLocation(new Location(-17.82, 31.05));
        Event ownPin = date(utc(11, 17, 0));
        ownPin.setLocation(new Location(-17.90, 31.10));

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setLocation(new LocationDTO(-17.80, 31.06));
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(follows.getLocation()).isEqualTo(new Location(-17.80, 31.06));
        assertThat(ownPin.getLocation()).isEqualTo(new Location(-17.90, 31.10));
        assertThat(row(result, ownPin).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, ownPin).getKeptOwn()).containsExactly("venue", "location");
    }

    @Test
    void aCategoryChange_skipsADateGivenItsOwnCategory() {
        store.get(TEMPLATE).setCategory(EventCategory.COMEDY);
        Event follows = date(utc(4, 17, 0));
        follows.setCategory(EventCategory.COMEDY);
        Event own = date(utc(11, 17, 0));
        own.setCategory(EventCategory.CONCERT);

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setCategory(EventCategory.THEATRE);
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(follows.getCategory()).isEqualTo(EventCategory.THEATRE);
        assertThat(own.getCategory()).isEqualTo(EventCategory.CONCERT);
        assertThat(row(result, own).getKeptOwn()).containsExactly("category");
    }

    @Test
    void aDateWithItsOwnVenueAndTitle_takesTheFieldsItStillFollows() {
        Event own = date(utc(4, 17, 0));
        own.setVenue("Rainbow Towers, Harare");
        own.setTitle("Christmas Special");
        own.setDescription(null);

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setTitle("Friday Comedy: Live");
        request.setVenue("Reps Theatre, Harare");
        request.setDescription("Stand-up and music.");
        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(own.getTitle()).isEqualTo("Christmas Special");
        assertThat(own.getVenue()).isEqualTo("Rainbow Towers, Harare");
        assertThat(own.getDescription()).isEqualTo("Stand-up and music.");
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.UPDATED);
        assertThat(row(result, own).getKeptOwn()).containsExactly("title", "venue", "location");
    }

    @Test
    void aPinWithNoCoordinates_isTheSameAsNoPin() {
        assertThat(SeriesEditService.sameLocation(null, new Location(null, null))).isTrue();
        assertThat(SeriesEditService.sameLocation(null, new Location(-17.8, 31.0))).isFalse();
        assertThat(SeriesEditService.sameLocation(new Location(-17.8, 31.0), new Location(-17.8, 31.0))).isTrue();
    }

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};

    private static MockMultipartFile png() {
        return new MockMultipartFile("eventBanner", "poster.png", "image/png", PNG);
    }

    @Test
    void aSeriesBanner_reachesTheTemplateAndTheDatesStillShowingTheOldOne_andADateWithItsOwnKeepsIt() {
        store.get(TEMPLATE).setBannerContentType("image/jpeg");
        Event follows = date(utc(4, 17, 0));
        follows.setBannerContentType("image/jpeg");
        Event own = date(utc(11, 17, 0));
        own.setBannerContentType("image/jpeg");
        Event ownType = date(utc(18, 17, 0));
        ownType.setBannerContentType("image/webp");
        when(events.findBannerHash(TEMPLATE)).thenReturn(Optional.of("old-hash"));
        when(events.findFutureSeriesDatesWithBanner(eq(SERIES), any(), eq("old-hash")))
                .thenReturn(List.of(follows.getEventId(), ownType.getEventId()));

        SeriesChangeDTO result = service.replaceSeriesBanner(ORGANIZER, false, SERIES, png());

        verify(events).writeBannerImage(TEMPLATE, PNG);
        verify(events).copyBannerImage(TEMPLATE, follows.getEventId());
        verify(events, never()).copyBannerImage(TEMPLATE, own.getEventId());
        verify(events, never()).copyBannerImage(TEMPLATE, ownType.getEventId());
        assertThat(store.get(TEMPLATE).getBannerContentType()).isEqualTo("image/png");
        assertThat(store.get(TEMPLATE).getUpdatedAt()).as("versions bannerUrl").isEqualTo(NOW_UTC);
        assertThat(follows.getBannerContentType()).isEqualTo("image/png");
        assertThat(follows.getUpdatedAt()).isEqualTo(NOW_UTC);
        assertThat(own.getBannerContentType()).isEqualTo("image/jpeg");
        assertThat(row(result, follows).getOutcome()).isEqualTo(Outcome.UPDATED);
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, own).getKeptOwn()).containsExactly("banner");
        assertThat(row(result, ownType).getOutcome()).as("same bytes, another type: its own")
                .isEqualTo(Outcome.KEPT_OWN);
    }

    @Test
    void aFirstSeriesBanner_reachesTheDatesWithNone() {
        Event none = date(utc(4, 17, 0));
        when(events.findBannerHash(TEMPLATE)).thenReturn(Optional.empty());
        when(events.findFutureSeriesDatesWithBanner(eq(SERIES), any(), isNull()))
                .thenReturn(List.of(none.getEventId()));

        SeriesChangeDTO result = service.replaceSeriesBanner(ORGANIZER, false, SERIES, png());

        verify(events).copyBannerImage(TEMPLATE, none.getEventId());
        assertThat(none.getBannerContentType()).isEqualTo("image/png");
        assertThat(row(result, none).getOutcome()).isEqualTo(Outcome.UPDATED);
    }

    @Test
    void removingTheSeriesBanner_clearsTheTemplateAndTheDatesShowingIt_only() {
        store.get(TEMPLATE).setBannerContentType("image/png");
        Event follows = date(utc(4, 17, 0));
        follows.setBannerContentType("image/png");
        Event own = date(utc(11, 17, 0));
        own.setBannerContentType("image/jpeg");
        when(events.findBannerHash(TEMPLATE)).thenReturn(Optional.of("series-hash"));
        when(events.findFutureSeriesDatesWithBanner(eq(SERIES), any(), eq("series-hash")))
                .thenReturn(List.of(follows.getEventId()));

        SeriesChangeDTO result = service.clearSeriesBanner(ORGANIZER, false, SERIES);

        verify(events).clearBannerImage(TEMPLATE);
        verify(events).clearBannerImage(follows.getEventId());
        verify(events, never()).clearBannerImage(own.getEventId());
        assertThat(store.get(TEMPLATE).getBannerContentType()).isNull();
        assertThat(follows.getBannerContentType()).isNull();
        assertThat(own.getBannerContentType()).isEqualTo("image/jpeg");
        assertThat(row(result, own).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
    }

    @Test
    void aSeriesBannerWithNoFile_orNotAnImage_isRefusedBeforeAnythingIsWritten() {
        assertThatThrownBy(() -> service.replaceSeriesBanner(ORGANIZER, false, SERIES, null))
                .isInstanceOf(BadRequestException.class).hasMessage("Please choose an image to upload.");
        MockMultipartFile script = new MockMultipartFile("eventBanner", "x.png", "image/png",
                "<script>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.replaceSeriesBanner(ORGANIZER, false, SERIES, script))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Please upload a valid image file (JPG, PNG, or WEBP).");
        verify(events, never()).lockById(any());
        verify(events, never()).writeBannerImage(any(), any());
    }

    @Test
    void anEndedSeries_orSomeoneElses_cantChangeItsBanner() {
        series.setStatus(EventSeries.Status.ENDED);
        assertThatThrownBy(() -> service.clearSeriesBanner(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class);
        series.setStatus(EventSeries.Status.ACTIVE);
        assertThatThrownBy(() -> service.replaceSeriesBanner(UUID.randomUUID(), false, SERIES, png()))
                .isInstanceOf(NotFoundException.class);
        verify(events, never()).writeBannerImage(any(), any());
        verify(events, never()).clearBannerImage(any());
    }

    @Test
    void aTitleChange_messagesNobody() {
        date(utc(4, 17, 0));
        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        request.setTitle("Friday Comedy: Live");

        service.updateFutureDates(ORGANIZER, false, SERIES, request);

        verify(notices, never()).notifyEventChange(any(), anyString(), anyString(), any(), any());
        verify(bookings, never()).activeCountsIfKnown(anyCollection());
    }

    @Test
    void nothingToChange_orABadMove_isRefusedBeforeAnythingIsRead() {
        assertThatThrownBy(() -> service.updateFutureDates(ORGANIZER, false, SERIES, new FutureDatesRequestDTO()))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(SeriesEditService.NOTHING_TO_CHANGE);

        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        FutureDatesRequestDTO.MoveStartTime move = new FutureDatesRequestDTO.MoveStartTime();
        move.setFrom("18:00");
        move.setTo("21:30");
        request.setMoveStartTime(move);
        assertThatThrownBy(() -> service.updateFutureDates(ORGANIZER, false, SERIES, request))
                .isInstanceOfSatisfying(FieldErrorsException.class, e -> assertThat(e.getErrors())
                        .containsEntry("moveStartTime.from", "The schedule has no start at 18:00.")
                        .containsEntry("moveStartTime.to", "The schedule already has a start at 21:30."));
        verify(events, never()).findFutureSeriesDates(any(), any());
    }

    // ---- Skipping one date ------------------------------------------------------

    @Test
    void skippingAnUnbookedDate_removesIt_butKeepsItInTheSeries() {
        Event date = date(utc(11, 17, 0));
        bookingsAre(Map.of());

        SeriesChangeDTO result = service.skipDate(ORGANIZER, false, SERIES, date.getEventId());

        assertThat(row(result, date).getOutcome()).isEqualTo(Outcome.REMOVED);
        assertThat(date.isDeleted()).isTrue();
        assertThat(date.getSeriesId()).as("so the generator never makes it again").isEqualTo(SERIES);
    }

    @Test
    void skippingABookedDate_isRefused_andTheDateIsBackOnSale() {
        Event date = date(utc(11, 17, 0));
        bookingsAre(Map.of(date.getEventId(), 1L));

        assertThatThrownBy(() -> service.skipDate(ORGANIZER, false, SERIES, date.getEventId()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("People hold tickets for this date (1 active booking), so it can't be skipped. Change "
                        + "the date instead, or contact them first.");
        assertThat(date.isActive()).isTrue();
        assertThat(date.isDeleted()).isFalse();
    }

    @Test
    void skipping_aStartedDate_isAConflict_andAnotherSeriesDate_isNotFound() {
        Event started = date(NOW_UTC.minusMinutes(10));
        assertThatThrownBy(() -> service.skipDate(ORGANIZER, false, SERIES, started.getEventId()))
                .isInstanceOf(ConflictException.class)
                .hasMessage(SeriesEditService.DATE_STARTED);

        Event other = date(utc(11, 17, 0));
        other.setSeriesId(UUID.randomUUID());
        assertThatThrownBy(() -> service.skipDate(ORGANIZER, false, SERIES, other.getEventId()))
                .isInstanceOf(NotFoundException.class)
                .hasMessage(SeriesEditService.DATE_NOT_FOUND);
    }

    // ---- Pause, resume, end -----------------------------------------------------

    @Test
    void pausing_closesEverySaleNow_andResuming_putsEachDatesOwnEndBack() {
        Event first = date(utc(4, 17, 0));
        Event noEnd = date(utc(11, 17, 0));
        noEnd.setSalesEndAt(null);

        SeriesChangeDTO paused = service.pause(ORGANIZER, false, SERIES);

        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.PAUSED);
        assertThat(paused.getDates()).extracting(DateChange::getOutcome).containsOnly(Outcome.SALES_PAUSED);
        assertThat(first.getSalesEndAt()).isEqualTo(NOW_UTC);
        assertThat(first.getSeriesPausedSalesEndAt()).isEqualTo(utc(4, 16, 30));
        assertThat(noEnd.getSalesEndAt()).isEqualTo(NOW_UTC);
        assertThat(noEnd.getSeriesPausedSalesEndAt()).isNull();
        assertThat(first.isActive()).as("still listed").isTrue();
        assertThat(recorded).hasSize(2);

        SeriesChangeDTO resumed = service.resume(ORGANIZER, false, SERIES);

        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ACTIVE);
        assertThat(resumed.getDates()).extracting(DateChange::getOutcome).containsOnly(Outcome.SALES_RESUMED);
        assertThat(first.getSalesEndAt()).isEqualTo(utc(4, 16, 30));
        assertThat(first.getSeriesPausedAt()).isNull();
        assertThat(noEnd.getSalesEndAt()).isNull();
        assertThat(recorded).hasSize(4);
    }

    @Test
    void onlyALiveSeriesPauses_onlyAPausedOneResumes_andARejectedOneWaitsForReview() {
        series.setStatus(EventSeries.Status.DRAFT);
        assertThatThrownBy(() -> service.pause(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.NOT_LIVE);
        assertThatThrownBy(() -> service.resume(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.NOT_PAUSED);

        series.setStatus(EventSeries.Status.PAUSED);
        assertThatThrownBy(() -> service.pause(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.ALREADY_PAUSED);
        store.get(TEMPLATE).setRejected(true);
        assertThatThrownBy(() -> service.resume(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.REJECTED);
    }

    @Test
    void aPausedSeries_staysPausedThroughItsTemplatesPublishAndUnpublish_andEndingItReopensTheDates() {
        Event first = date(utc(4, 17, 0));
        service.pause(ORGANIZER, false, SERIES);
        SeriesTemplates templates = new SeriesTemplates(seriesRepo, pauses);

        templates.published(store.get(TEMPLATE));
        templates.unpublished(store.get(TEMPLATE));
        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.PAUSED);
        assertThat(first.getSalesEndAt()).isEqualTo(NOW_UTC);

        templates.ended(store.get(TEMPLATE));
        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ENDED);
        assertThat(first.getSalesEndAt()).isEqualTo(utc(4, 16, 30));
        assertThat(first.getSeriesPausedAt()).isNull();
    }

    @Test
    void ending_removesTheUnbookedFutureDates_keepsTheBookedOnes_andEndsTheSeries() {
        Event booked = date(utc(4, 17, 0));
        Event unbooked = date(utc(11, 17, 0));
        service.pause(ORGANIZER, false, SERIES);
        bookingsAre(Map.of(booked.getEventId(), 5L));

        SeriesChangeDTO result = service.end(ORGANIZER, false, SERIES);

        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ENDED);
        assertThat(store.get(TEMPLATE).isDeleted()).isTrue();
        assertThat(row(result, booked).getOutcome()).isEqualTo(Outcome.KEPT_HAS_BOOKINGS);
        assertThat(booked.isDeleted()).isFalse();
        assertThat(booked.isActive()).isTrue();
        assertThat(booked.getSalesEndAt()).as("the pause's closure is lifted").isEqualTo(utc(4, 16, 30));
        assertThat(row(result, unbooked).getOutcome()).isEqualTo(Outcome.REMOVED);
        assertThat(unbooked.isDeleted()).isTrue();
        assertThat(unbooked.getSeriesId()).isEqualTo(SERIES);

        assertThatThrownBy(() -> service.end(ORGANIZER, false, SERIES))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.SERIES_ENDED);
    }

    @Test
    void endingWhenTheBookingsCantBeCounted_endsNothing() {
        Event date = date(utc(11, 17, 0));
        when(bookings.activeCountsIfKnown(anyCollection())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.end(ORGANIZER, false, SERIES))
                .isInstanceOf(ServiceUnavailableException.class);

        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ACTIVE);
        assertThat(store.get(TEMPLATE).isDeleted()).isFalse();
        assertThat(date.isActive()).isTrue();
        assertThat(date.isDeleted()).isFalse();
    }

    // ---- One price on every future date -----------------------------------------

    private static SeatLayoutGateway.PriceRow priceRow(UUID eventId, String outcome, String message) {
        SeatLayoutGateway.PriceRow row = new SeatLayoutGateway.PriceRow();
        row.setEventId(eventId);
        row.setOutcome(outcome);
        row.setMessage(message);
        return row;
    }

    private static FuturePriceRequestDTO price(String name, String amount) {
        FuturePriceRequestDTO r = new FuturePriceRequestDTO();
        r.setCategoryName(name);
        r.setPrice(new BigDecimal(amount));
        return r;
    }

    @Test
    void aPriceReachesTheTemplateAndEveryFutureDate_andEachDateSaysWhatHappened() {
        Event first = date(utc(4, 17, 0));
        Event second = date(utc(11, 17, 0));
        when(seats.setPriceByName(anyList(), eq("VIP"), eq(new BigDecimal("150.00")), eq(ORGANIZER.toString())))
                .thenReturn(new SeatLayoutGateway.PriceChange(SeatLayoutGateway.Outcome.DONE, List.of(
                        priceRow(TEMPLATE, "UPDATED", null),
                        priceRow(first.getEventId(), "UPDATED", null),
                        priceRow(second.getEventId(), "REFUSED", "Lower or remove that tier first.")), null));

        SeriesChangeDTO result = service.setFuturePrice(ORGANIZER, false, ORGANIZER.toString(), SERIES,
                price(" VIP ", "150.00"));

        verify(seats).setPriceByName(eq(List.of(TEMPLATE, first.getEventId(), second.getEventId())), eq("VIP"),
                any(), anyString());
        assertThat(result.getDates().get(0).getTemplate()).isTrue();
        assertThat(result.getDates().get(0).getOutcome()).isEqualTo(Outcome.PRICE_UPDATED);
        assertThat(row(result, first).getTemplate()).isNull();
        assertThat(row(result, first).getStartDateTime()).isEqualTo(utc(4, 17, 0));
        assertThat(row(result, second).getOutcome()).isEqualTo(Outcome.PRICE_REFUSED);
        assertThat(row(result, second).getMessage()).isEqualTo("Lower or remove that tier first.");
    }

    @Test
    void aPriceSeatServiceCantTake_orCantBeAsked_orNoDateHas_isRefused() {
        when(seats.setPriceByName(anyList(), anyString(), any(), anyString()))
                .thenReturn(new SeatLayoutGateway.PriceChange(SeatLayoutGateway.Outcome.UNAVAILABLE, List.of(), null));
        assertThatThrownBy(() -> service.setFuturePrice(ORGANIZER, false, "x", SERIES, price("VIP", "1.00")))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(SeriesEditService.PRICES_UNAVAILABLE);

        when(seats.setPriceByName(anyList(), anyString(), any(), anyString()))
                .thenReturn(new SeatLayoutGateway.PriceChange(SeatLayoutGateway.Outcome.REFUSED, List.of(),
                        "Price must be greater than 0."));
        assertThatThrownBy(() -> service.setFuturePrice(ORGANIZER, false, "x", SERIES, price("VIP", "1.00")))
                .isInstanceOf(BadRequestException.class).hasMessage("Price must be greater than 0.");

        when(seats.setPriceByName(anyList(), anyString(), any(), anyString()))
                .thenReturn(new SeatLayoutGateway.PriceChange(SeatLayoutGateway.Outcome.DONE, List.of(
                        priceRow(TEMPLATE, "NO_SUCH_CATEGORY", null)), null));
        assertThatThrownBy(() -> service.setFuturePrice(ORGANIZER, false, "x", SERIES, price("VVIP", "1.00")))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This series has no ticket type called \"VVIP\".");
    }


    // ---- Cancelled and postponed dates (TIC-125) -------------------------------

    private static FutureDatesRequestDTO move(String from, String to) {
        FutureDatesRequestDTO request = new FutureDatesRequestDTO();
        FutureDatesRequestDTO.MoveStartTime move = new FutureDatesRequestDTO.MoveStartTime();
        move.setFrom(from);
        move.setTo(to);
        request.setMoveStartTime(move);
        return request;
    }

    @Test
    void aDatePostponedOnItsOwn_keepsItsTime_whenTheSeriesMoves_andItsSlotMovesWithTheSeries() {
        Event regular = date(utc(4, 17, 0));
        Event postponed = date(utc(13, 15, 0));          // was Fri 11 Dec 19:00, now Sun 13 Dec 17:00
        postponed.setSeriesSlotStart(utc(11, 17, 0));
        postponed.setPostponedAt(NOW_UTC.minusDays(1));

        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, move("19:00", "19:30"));

        assertThat(regular.getStartDateTime()).isEqualTo(utc(4, 17, 30));
        assertThat(postponed.getStartDateTime()).as("its own time").isEqualTo(utc(13, 15, 0));
        assertThat(postponed.getSeriesSlotStart()).as("the slot follows the series, so it is never refilled")
                .isEqualTo(utc(11, 17, 30));
        assertThat(row(result, postponed).getOutcome()).isEqualTo(Outcome.KEPT_OWN);
        assertThat(row(result, postponed).getKeptOwn()).containsExactly(SeriesEditService.KEPT_START);
        verify(notices, never()).notifyEventChange(eq(postponed.getEventId()), anyString(), anyString(), any(),
                any());
    }

    @Test
    void aCancelledDate_isNeverChangedByTheSeries_butItsSlotFollowsAMove() {
        Event cancelled = date(utc(11, 17, 0));
        EventLifecycleService.markCancelled(cancelled, NOW_UTC, "Rain", "o@example.com");
        FutureDatesRequestDTO request = move("19:00", "19:30");
        request.setTitle("Friday Laughs");

        SeriesChangeDTO result = service.updateFutureDates(ORGANIZER, false, SERIES, request);

        assertThat(cancelled.getStartDateTime()).isEqualTo(utc(11, 17, 0));
        assertThat(cancelled.getTitle()).isEqualTo("Friday Comedy Night");
        assertThat(cancelled.getSeriesSlotStart()).isEqualTo(utc(11, 17, 30));
        assertThat(result.getDates()).noneMatch(c -> c.getEventId().equals(cancelled.getEventId()));
    }

    @Test
    void aNewSchedule_neverRemovesADatePostponedOnItsOwn_orACancelledOne() {
        Event postponed = date(utc(13, 15, 0));
        postponed.setSeriesSlotStart(utc(11, 17, 0));
        Event cancelled = date(utc(18, 17, 0));
        EventLifecycleService.markCancelled(cancelled, NOW_UTC, "Rain", "o@example.com");
        bookingsAre(Map.of());

        SeriesChangeDTO result = service.updateSchedule(ORGANIZER, false, SERIES,
                schedule(List.of("SATURDAY"), List.of("19:00")));

        assertThat(result.getDates()).isEmpty();
        assertThat(postponed.isDeleted()).isFalse();
        assertThat(cancelled.isDeleted()).isFalse();
        assertThat(cancelled.getSeriesId()).isEqualTo(SERIES);
    }

    @Test
    void skippingACancelledDate_isAConflict() {
        Event cancelled = date(utc(11, 17, 0));
        EventLifecycleService.markCancelled(cancelled, NOW_UTC, "Rain", "o@example.com");

        assertThatThrownBy(() -> service.skipDate(ORGANIZER, false, SERIES, cancelled.getEventId()))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.DATE_CANCELLED);
        assertThat(cancelled.isDeleted()).isFalse();
    }

    @Test
    void cancellingTheRest_fromADay_cancelsEveryDateFromThenOn_bookedOrNot_andEndsTheSeries() {
        Event before = date(utc(4, 17, 0));
        Event fromDay = date(utc(11, 17, 0));
        Event later = date(utc(18, 19, 30));
        service.pause(ORGANIZER, false, SERIES);

        SeriesChangeDTO result = service.cancelRest(ORGANIZER, false, "o@example.com", SERIES,
                "  The theatre is <b>closing</b>.  ", LocalDate.of(2026, 12, 11));

        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ENDED);
        assertThat(store.get(TEMPLATE).isDeleted()).isTrue();
        assertThat(result.getDates()).extracting(DateChange::getOutcome)
                .containsExactly(Outcome.CANCELLED, Outcome.CANCELLED);
        for (Event date : List.of(fromDay, later)) {
            assertThat(date.isCancelled()).isTrue();
            assertThat(date.isActive()).isFalse();
            assertThat(date.getCancellationReason()).isEqualTo("The theatre is closing.");
            assertThat(date.getCancelledBy()).isEqualTo("o@example.com");
            assertThat(date.getSeriesPausedAt()).isNull();
        }
        assertThat(before.isCancelled()).as("a date before 'from' goes ahead").isFalse();
        assertThat(before.isActive()).isTrue();
        assertThat(before.getSalesEndAt()).as("and sells again after the pause").isEqualTo(utc(4, 16, 30));
        verify(lifecycle).afterSeriesCancelled(List.of(fromDay, later), "Friday Comedy Night", ORGANIZER);
        verifyNoInteractions(bookings);
    }

    @Test
    void cancellingTheRest_ofAnEndedSeries_cancelsTheDatesItKept_andWithNoneLeftIsAConflict() {
        Event kept = date(utc(11, 17, 0));
        series.setStatus(EventSeries.Status.ENDED);

        SeriesChangeDTO result = service.cancelRest(ORGANIZER, false, "o@example.com", SERIES, "Closing", null);

        assertThat(row(result, kept).getOutcome()).isEqualTo(Outcome.CANCELLED);
        assertThatThrownBy(() -> service.cancelRest(ORGANIZER, false, "o@example.com", SERIES, "Closing", null))
                .isInstanceOf(ConflictException.class).hasMessage(SeriesEditService.NOTHING_TO_CANCEL);
    }

    @Test
    void cancellingTheRest_needsAReason_andIsRefusedToAnotherOrganizer() {
        assertThatThrownBy(() -> service.cancelRest(ORGANIZER, false, "o", SERIES, "  <b> </b> ", null))
                .isInstanceOf(BadRequestException.class).hasMessage(SeriesEditService.CANCEL_REASON_REQUIRED);
        assertThatThrownBy(() -> service.cancelRest(UUID.randomUUID(), false, "x", SERIES, "Closing", null))
                .isInstanceOf(NotFoundException.class);
        assertThat(series.getStatus()).isEqualTo(EventSeries.Status.ACTIVE);
    }
}
