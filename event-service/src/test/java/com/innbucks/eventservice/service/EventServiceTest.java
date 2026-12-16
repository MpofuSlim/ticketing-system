package com.innbucks.eventservice.service;

import com.innbucks.eventservice.client.BookingGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.OrganizerNotificationGateway;
import com.innbucks.eventservice.client.SeatCategoryGateway;
import com.innbucks.eventservice.exception.ConflictException;
import com.innbucks.eventservice.exception.ServiceUnavailableException;
import com.innbucks.eventservice.dto.CreateEventRequestDTO;
import com.innbucks.eventservice.dto.EventResponseDTO;
import com.innbucks.eventservice.dto.UpdateEventRequestDTO;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.mapper.EventMapper;
import com.innbucks.eventservice.repository.EventRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EventServiceTest {

    // Stable per-organizer UUIDs minted once per class so ownership /
    // cross-organizer assertions stay legible after the email-as-tenantId
    // pattern was removed in V7.
    private static final UUID OWNER_TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();
    private static final UUID TENANT_1 = UUID.randomUUID();
    private static final UUID TENANT_7 = UUID.randomUUID();
    private static final UUID TENANT_9 = UUID.randomUUID();
    private static final UUID ADMIN_USER = UUID.randomUUID();
    private static final UUID ORGANIZER_A = UUID.randomUUID();
    private static final UUID ORGANIZER_RUMBI = UUID.randomUUID();
    private static final UUID ORGANIZER_AB = UUID.randomUUID();

    @Test
    void updateEvent_rejectsWhenTenantDoesNotMatch() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, gateway, mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder()
                .eventId(eventId)
                .tenantUserUuid(OWNER_TENANT)
                .title("Old")
                .venue("Venue")
                .country("Zimbabwe")
                .category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(100)
                .availableTickets(100)
                .deleted(false)
                .build();

        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.updateEvent(OTHER_TENANT, eventId, new UpdateEventRequestDTO()));

        assertEquals("You are not authorized to update this event", ex.getMessage());
        verify(repo, never()).save(any());
    }

    @Test
    void updateEvent_adjustsAvailableTicketsByCapacityDiff() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, gateway, mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder()
                .eventId(eventId)
                .tenantUserUuid(TENANT_1)
                .title("Old")
                .venue("Venue")
                .country("Zimbabwe")
                .category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(100)
                .availableTickets(60)
                .deleted(false)
                .build();

        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mapper.toDTO(any(Event.class))).thenReturn(null);
        // Any capacity edit now consults the seat allocation. Nothing allocated
        // here — this test is about the availableTickets arithmetic.
        when(gateway.fetchAllocatedSeats(eventId)).thenReturn(Optional.of(0L));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTotalCapacity(120);

        service.updateEvent(TENANT_1, eventId, req);

        ArgumentCaptor<Event> savedCaptor = ArgumentCaptor.forClass(Event.class);
        verify(repo).save(savedCaptor.capture());

        Event saved = savedCaptor.getValue();
        assertEquals(120, saved.getTotalCapacity());
        assertEquals(80, saved.getAvailableTickets());
    }

    @Test
    void createEvent_initializesAvailableTicketsToTotalCapacity() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        CreateEventRequestDTO req = new CreateEventRequestDTO();
        req.setTitle("Concert"); req.setDescription("desc"); req.setVenue("Venue");
        req.setCategory(EventCategory.CONCERT);
        req.setStartDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(10));
        req.setEndDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(10).plusHours(2));
        req.setTotalCapacity(200);
        when(repo.existsByTenantUserUuidAndTitleAndVenueAndStartDateTimeAndDeletedFalse(
                any(), any(), any(), any())).thenReturn(false);
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createEvent(TENANT_9, req);

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(repo).save(saved.capture());
        assertEquals(TENANT_9, saved.getValue().getTenantUserUuid());
        assertEquals("Zimbabwe", saved.getValue().getCountry());
        assertEquals(EventCategory.CONCERT, saved.getValue().getCategory());
        assertEquals(200, saved.getValue().getTotalCapacity());
        assertEquals(200, saved.getValue().getAvailableTickets());
        assertFalse(saved.getValue().isDeleted());
    }

    @Test
    void createEvent_stampsTheCellsCountry_whateverTheOrganizersAccountHolds() {
        // TIC-153: an account created as shop staff or in the Super app has no
        // country, and used to be refused ("missing country information"). An
        // event is in the cell's country, so a KE cell stamps Kenya.
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("KE"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        CreateEventRequestDTO req = new CreateEventRequestDTO();
        req.setTitle("Concert"); req.setVenue("Venue");
        req.setCategory(EventCategory.CONCERT);
        req.setStartDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(10));
        req.setEndDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(10).plusHours(2));
        req.setTotalCapacity(100);
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createEvent(TENANT_1, req);

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(repo).save(saved.capture());
        assertEquals("Kenya", saved.getValue().getCountry());
    }

    @Test
    void createEvent_rejectsDuplicateForSameTenantTitleVenueDate() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        // ZoneOffset.UTC here is only a machine-independent "now" — it is NOT a
        // claim that request bodies are UTC. A submitted time is the MARKET-LOCAL
        // wall clock the organizer typed, and MarketTimeZone.toUtc converts it on
        // the way in. The fixture just needs to be comfortably in the future and
        // identical on every developer's machine.
        LocalDateTime when = LocalDateTime.now(ZoneOffset.UTC).plusDays(10);
        CreateEventRequestDTO req = new CreateEventRequestDTO();
        req.setTitle("Concert"); req.setVenue("Harare Gardens");
        req.setCategory(EventCategory.CONCERT);
        req.setStartDateTime(when); req.setEndDateTime(when.plusHours(2)); req.setTotalCapacity(100);

        // The probe must use the CONVERTED (UTC) start, because that's what the
        // column holds. Stubbing the raw market-local value here would make the
        // duplicate check silently miss every existing event — so this stub
        // doubles as the assertion that the service converts before probing.
        LocalDateTime whenUtc = new com.innbucks.eventservice.config.MarketTimeZone("ZW").toUtc(when);
        when(repo.existsByTenantUserUuidAndTitleAndVenueAndStartDateTimeAndDeletedFalse(
                TENANT_1, "Concert", "Harare Gardens", whenUtc)).thenReturn(true);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.createEvent(TENANT_1, req));
        assertTrue(ex.getMessage().toLowerCase().contains("already exists"));
        verify(repo, never()).save(any());
    }

    @Test
    void updateEvent_asAdmin_canEditEventOwnedByAnotherTenant() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder()
                .eventId(eventId).tenantUserUuid(OWNER_TENANT).title("Old").venue("V")
                .country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(100).availableTickets(100).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTitle("New Title");

        service.updateEvent(ADMIN_USER, "ROLE_SUPER_ADMIN", eventId, req);

        verify(repo).save(argThat(e -> "New Title".equals(e.getTitle())));
    }

    @Test
    void deleteEvent_rejectsNonOwnerTenant() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway noBookings = mock(BookingGateway.class);
        when(noBookings.activeCountsIfKnown(any())).thenReturn(Optional.of(java.util.Map.of()));
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), noBookings, mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(OWNER_TENANT)
                .title("T").venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(1).availableTickets(1).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.deleteEvent(OTHER_TENANT, "ROLE_EVENT_ORGANIZER", eventId));
        assertEquals("You are not authorized to delete this event", ex.getMessage());
        verify(repo, never()).save(any());
    }

    @Test
    void deleteEvent_asAdmin_softDeletesEventOwnedByAnotherTenant() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), noBookings(), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(OWNER_TENANT)
                .title("T").venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(1).availableTickets(1).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));

        service.deleteEvent(ADMIN_USER, "ROLE_SUPER_ADMIN", eventId);

        verify(repo).save(argThat(Event::isDeleted));
    }

    @Test
    void getEventById_throwsWhenMissing() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));
        when(repo.findByEventIdAndDeletedFalse(any())).thenReturn(Optional.empty());

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.getEventById(UUID.randomUUID()));
        assertEquals("Event not found", ex.getMessage());
    }

    @Test
    void aListAndTheDetail_carryEachEventsFromPrice_fromOneGatewayCallPerPage() {
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway seats = mock(SeatCategoryGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"),
                new EventMapper(), seats, mock(BookingGateway.class), mock(OrganizerGateway.class),
                mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));
        UUID onSale = UUID.randomUUID();
        UUID noPrice = UUID.randomUUID();
        java.util.function.Function<UUID, Event> event = id -> Event.builder().eventId(id).tenantUserUuid(ORGANIZER_A)
                .title("T").venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(100).availableTickets(100).active(true).deleted(false).build();
        com.innbucks.eventservice.dto.EventPriceFromDTO from = com.innbucks.eventservice.dto.EventPriceFromDTO.builder()
                .currentPrice(new java.math.BigDecimal("100.00")).fullPrice(new java.math.BigDecimal("150.00"))
                .tierName("Early bird").categoryName("VIP").build();
        when(seats.fetchPriceFrom(eq(java.util.List.of(onSale, noPrice)), any())).thenReturn(java.util.Map.of(onSale, from));
        when(repo.findByTenantUserUuid(eq(ORGANIZER_A), any(), any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(event.apply(onSale), event.apply(noPrice))));

        java.util.List<EventResponseDTO> page =
                service.getMyEvents(ORGANIZER_A, null, null, null, 0, 10, null).getContent();

        assertEquals(from, page.get(0).getPriceFrom());
        assertNull(page.get(1).getPriceFrom());
        verify(seats, times(1)).fetchPriceFrom(anyCollection(), any());

        when(repo.findByEventIdAndDeletedFalse(onSale)).thenReturn(Optional.of(event.apply(onSale)));
        when(seats.fetchPriceFrom(eq(java.util.List.of(onSale)), any())).thenReturn(java.util.Map.of(onSale, from));
        assertEquals(from, service.getEventById(onSale).getPriceFrom());
    }

    @Test
    @SuppressWarnings("unchecked")
    void theZigFromPrice_isAskedForTheEventsThatSellInZig_onlyThem() {
        // TIC-181: each event's zwgPricing goes to ZwgFromPrices once per page, and
        // what it answers rides the same single seat-service call as the USD price.
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway seats = mock(SeatCategoryGateway.class);
        com.innbucks.eventservice.zwg.ZwgFromPrices zwg = mock(com.innbucks.eventservice.zwg.ZwgFromPrices.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"),
                new EventMapper(), seats, mock(BookingGateway.class), mock(OrganizerGateway.class),
                mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));
        service.setZwgFromPrices(zwg);
        UUID inZig = UUID.randomUUID();
        UUID usdOnly = UUID.randomUUID();
        java.util.function.BiFunction<UUID, com.innbucks.eventservice.entity.ZwgPricing, Event> event =
                (id, pricing) -> Event.builder().eventId(id).tenantUserUuid(ORGANIZER_A)
                        .title("T").venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                        .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                        .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                        .totalCapacity(100).availableTickets(100).active(true).deleted(false)
                        .zwgPricing(pricing).build();
        com.innbucks.eventservice.zwg.ZwgFromPrice own = com.innbucks.eventservice.zwg.ZwgFromPrice.ownPrices();
        when(zwg.forEvents(any())).thenReturn(java.util.Map.of(inZig, own));
        when(repo.findByTenantUserUuid(eq(ORGANIZER_A), any(), any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(
                        event.apply(inZig, com.innbucks.eventservice.entity.ZwgPricing.OWN_PRICES),
                        event.apply(usdOnly, null))));

        service.getMyEvents(ORGANIZER_A, null, null, null, 0, 10, null);

        org.mockito.ArgumentCaptor<java.util.Map<UUID, String>> asked =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(zwg, times(1)).forEvents(asked.capture());
        assertEquals("OWN_PRICES", asked.getValue().get(inZig));
        assertTrue(asked.getValue().containsKey(usdOnly));
        assertNull(asked.getValue().get(usdOnly));
        verify(seats, times(1)).fetchPriceFrom(eq(java.util.List.of(inZig, usdOnly)), eq(java.util.Map.of(inZig, own)));
    }

    @Test
    void getEventById_recomputesAvailableTicketsFromBookingGateway() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = new EventMapper();
        SeatCategoryGateway seats = mock(SeatCategoryGateway.class);
        BookingGateway bookings = mock(BookingGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, seats, bookings, mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(ORGANIZER_A).title("T")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(100).availableTickets(100).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(seats.fetchForEvent(eventId)).thenReturn(Collections.emptyList());
        // 30 active booking items → response should report 70 tickets remaining,
        // even though the entity's stored availableTickets is still 100.
        when(bookings.activeCountsByEventIds(java.util.List.of(eventId)))
                .thenReturn(java.util.Map.of(eventId, 30L));

        EventResponseDTO result = service.getEventById(eventId);

        assertEquals(70, result.getAvailableTickets());
        assertEquals(100, result.getTotalCapacity());
    }

    @Test
    void getEventById_attachesOrganizerDetailsFromUserService() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = new EventMapper();
        SeatCategoryGateway seats = mock(SeatCategoryGateway.class);
        BookingGateway bookings = mock(BookingGateway.class);
        OrganizerGateway organizers = mock(OrganizerGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, seats, bookings, organizers, mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(ORGANIZER_RUMBI).title("T")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(100).availableTickets(100).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(seats.fetchForEvent(eventId)).thenReturn(Collections.emptyList());
        when(bookings.activeCountsByEventIds(any())).thenReturn(Collections.emptyMap());
        when(organizers.organizersByUserUuids(java.util.List.of(ORGANIZER_RUMBI)))
                .thenReturn(java.util.Map.of(ORGANIZER_RUMBI,
                        com.innbucks.eventservice.dto.OrganizerDTO.builder()
                                .businessName("Showtime Events")
                                .businessAddress("5 Leopold Takawira St, Bulawayo")
                                .businessEmail("hello@showtime.co.zw")
                                .build()));

        EventResponseDTO result = service.getEventById(eventId);

        assertNotNull(result.getOrganizer());
        assertEquals("Showtime Events", result.getOrganizer().getBusinessName());
        assertEquals("5 Leopold Takawira St, Bulawayo", result.getOrganizer().getBusinessAddress());
        assertEquals("hello@showtime.co.zw", result.getOrganizer().getBusinessEmail());
    }

    @Test
    void getEventById_servesEventWithoutOrganizer_whenUserServiceUnavailable() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = new EventMapper();
        SeatCategoryGateway seats = mock(SeatCategoryGateway.class);
        BookingGateway bookings = mock(BookingGateway.class);
        OrganizerGateway organizers = mock(OrganizerGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, seats, bookings, organizers, mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(ORGANIZER_AB).title("T")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(10).availableTickets(10).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(seats.fetchForEvent(eventId)).thenReturn(Collections.emptyList());
        when(bookings.activeCountsByEventIds(any())).thenReturn(Collections.emptyMap());
        // Gateway's circuit breaker fell back to an empty map.
        when(organizers.organizersByUserUuids(any())).thenReturn(Collections.emptyMap());

        EventResponseDTO result = service.getEventById(eventId);

        assertNull(result.getOrganizer());
        // getEventById is a public-by-UUID read: the organizer's internal
        // tenantUserUuid is intentionally stripped so it isn't broadcast to
        // anonymous callers (A01 — organizer enumeration). The event itself is
        // still served (it is published: active defaults true via @Builder.Default).
        assertNull(result.getTenantUserUuid());
    }

    @Test
    void createEvent_storesTheOrganizersLocalTimeAsUtc() {
        // The reported bug, end to end: an organizer schedules a 07:00 Harare
        // fun run, and before this conversion the 07:00 was stored verbatim and
        // served as "07:00Z" — which is 09:00 in Harare, so the event read two
        // hours late everywhere.
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"),
                new EventMapper(), mock(SeatCategoryGateway.class), mock(BookingGateway.class),
                mock(OrganizerGateway.class), mock(BookingNotificationGateway.class),
                mock(OrganizerNotificationGateway.class));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateEventRequestDTO req = new CreateEventRequestDTO();
        req.setTitle("Pink Fun Run");
        req.setVenue("Chisipite Senior School");
        req.setCategory(EventCategory.CONCERT);
        req.setStartDateTime(LocalDateTime.of(2026, 9, 13, 7, 0));
        req.setEndDateTime(LocalDateTime.of(2026, 9, 13, 11, 0));
        req.setTotalCapacity(500);

        service.createEvent(TENANT_1, req);

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(repo).save(saved.capture());
        assertEquals(LocalDateTime.of(2026, 9, 13, 5, 0), saved.getValue().getStartDateTime(),
                "07:00 Harare must persist as 05:00 UTC");
        assertEquals(LocalDateTime.of(2026, 9, 13, 9, 0), saved.getValue().getEndDateTime(),
                "11:00 Harare must persist as 09:00 UTC");
    }

    @Test
    void getEventById_draftOrRejected_isNotFound() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), new EventMapper(),
                mock(SeatCategoryGateway.class), mock(BookingGateway.class),
                mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        // A draft (active=false) must not be readable via the public by-UUID path.
        UUID draftId = UUID.randomUUID();
        Event draft = Event.builder().eventId(draftId).tenantUserUuid(ORGANIZER_AB).title("Draft")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(10).availableTickets(10).deleted(false).active(false).build();
        when(repo.findByEventIdAndDeletedFalse(draftId)).thenReturn(Optional.of(draft));
        assertEquals("Event not found", assertThrows(RuntimeException.class,
                () -> service.getEventById(draftId)).getMessage());

        // An admin-rejected event (active=true guard bypassed) is likewise hidden.
        UUID rejectedId = UUID.randomUUID();
        Event rejected = Event.builder().eventId(rejectedId).tenantUserUuid(ORGANIZER_AB).title("Rejected")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(10).availableTickets(10).deleted(false).rejected(true).build();
        when(repo.findByEventIdAndDeletedFalse(rejectedId)).thenReturn(Optional.of(rejected));
        assertEquals("Event not found", assertThrows(RuntimeException.class,
                () -> service.getEventById(rejectedId)).getMessage());
    }

    @Test
    void getEventById_fallsBackToEmptySeatCategories_whenSeatServiceFails() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, gateway, mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = Event.builder().eventId(eventId).tenantUserUuid(ORGANIZER_A).title("T")
                .venue("V").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2))
                .totalCapacity(5).availableTickets(5).deleted(false).build();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        EventResponseDTO dto = new EventResponseDTO();
        when(mapper.toDTO(existing)).thenReturn(dto);
        // Gateway swallows the seat-service failure and returns an empty list,
        // so the event is still served — just without enriched categories.
        when(gateway.fetchForEvent(eventId)).thenReturn(Collections.emptyList());

        EventResponseDTO result = service.getEventById(eventId);

        assertSame(dto, result);
        assertNotNull(result.getSeatCategories());
        assertTrue(result.getSeatCategories().isEmpty());
    }

    // ------------------------------------------------------------------
    // Capacity-vs-allocation guard: the other half of the oversell fix.
    // seat-service refuses a category that would push the allocation above
    // the event's capacity; this side refuses lowering capacity beneath an
    // allocation that already exists.
    // ------------------------------------------------------------------

    private EventService serviceWithGateway(EventRepository repo, SeatCategoryGateway gateway) {
        return new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"),
                mock(EventMapper.class), gateway, mock(BookingGateway.class),
                mock(OrganizerGateway.class), mock(BookingNotificationGateway.class),
                mock(OrganizerNotificationGateway.class));
    }

    @Test
    void updateEvent_refusesCapacityBelowAllocatedSeats() {
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = serviceWithGateway(repo, gateway);

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId))
                .thenReturn(Optional.of(baseEvent(eventId, TENANT_1)));
        when(gateway.fetchAllocatedSeats(eventId)).thenReturn(Optional.of(100L));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTotalCapacity(80); // 80 < 100 allocated

        ConflictException ex = assertThrows(ConflictException.class,
                () -> service.updateEvent(TENANT_1, eventId, req));
        assertTrue(ex.getMessage().contains("100"), "actual: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("80"), "actual: " + ex.getMessage());
        verify(repo, never()).save(any());
    }

    @Test
    void updateEvent_allowsCapacityEqualToAllocatedSeats() {
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = serviceWithGateway(repo, gateway);

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId))
                .thenReturn(Optional.of(baseEvent(eventId, TENANT_1)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gateway.fetchAllocatedSeats(eventId)).thenReturn(Optional.of(100L));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTotalCapacity(100); // exactly covers the allocation

        assertDoesNotThrow(() -> service.updateEvent(TENANT_1, eventId, req));
        verify(repo).save(any(Event.class));
    }

    @Test
    void updateEvent_refusesCapacityChangeWhenSeatServiceCannotBeReached() {
        // Fails CLOSED. fetchAllocatedSeats returns an empty Optional (not an
        // empty list) precisely so an outage cannot be read as "nothing
        // allocated" and wave the cut through.
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = serviceWithGateway(repo, gateway);

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId))
                .thenReturn(Optional.of(baseEvent(eventId, TENANT_1)));
        when(gateway.fetchAllocatedSeats(eventId)).thenReturn(Optional.empty());

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTotalCapacity(80);

        assertThrows(ServiceUnavailableException.class,
                () -> service.updateEvent(TENANT_1, eventId, req));
        verify(repo, never()).save(any());
    }

    @Test
    void updateEvent_refusesCapacityBelowTheSeatingPlan_andAnUnansweredCheck() {
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = serviceWithGateway(repo, gateway);
        com.innbucks.eventservice.client.SeatingPlanGateway plans =
                mock(com.innbucks.eventservice.client.SeatingPlanGateway.class);
        service.setSeatingPlans(plans);
        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(baseEvent(eventId, TENANT_1)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gateway.fetchAllocatedSeats(eventId)).thenReturn(Optional.of(0L));
        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTotalCapacity(80);

        when(plans.placesIfKnown(eventId)).thenReturn(Optional.of(90));
        ConflictException ex = assertThrows(ConflictException.class,
                () -> service.updateEvent(TENANT_1, eventId, req));
        assertTrue(ex.getMessage().contains("seating plan sells 90"), "actual: " + ex.getMessage());

        when(plans.placesIfKnown(eventId)).thenReturn(Optional.empty());
        assertThrows(ServiceUnavailableException.class, () -> service.updateEvent(TENANT_1, eventId, req));
        verify(repo, never()).save(any());

        when(plans.placesIfKnown(eventId)).thenReturn(Optional.of(80));
        assertDoesNotThrow(() -> service.updateEvent(TENANT_1, eventId, req));

        UpdateEventRequestDTO raise = new UpdateEventRequestDTO();
        raise.setTotalCapacity(150);
        org.mockito.Mockito.clearInvocations(plans);
        assertDoesNotThrow(() -> service.updateEvent(TENANT_1, eventId, raise));
        verify(plans, never()).placesIfKnown(any());
    }

    @Test
    void updateEvent_withoutCapacityChange_doesNotConsultSeatService() {
        // The guard is scoped to capacity edits. A title-only update must not
        // acquire a hard dependency on seat-service being up.
        EventRepository repo = mock(EventRepository.class);
        SeatCategoryGateway gateway = mock(SeatCategoryGateway.class);
        EventService service = serviceWithGateway(repo, gateway);

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId))
                .thenReturn(Optional.of(baseEvent(eventId, TENANT_1)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTitle("Renamed");

        assertDoesNotThrow(() -> service.updateEvent(TENANT_1, eventId, req));
        verify(gateway, never()).fetchAllocatedSeats(any());
    }

    private static Event baseEvent(UUID eventId, UUID tenantUserUuid) {
        return Event.builder()
                .eventId(eventId).tenantUserUuid(tenantUserUuid).title("T").venue("V")
                .country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(100).availableTickets(100).deleted(false).build();
    }

    @Test
    void deactivateEvent_rejectsNonOwnerTenant() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(baseEvent(eventId, OWNER_TENANT)));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.deactivateEvent(OTHER_TENANT, "ROLE_EVENT_ORGANIZER", eventId));
        assertEquals("You are not authorized to deactivate this event", ex.getMessage());
        verify(repo, never()).save(any());
    }

    @Test
    void deactivateEvent_ownerFlipsActiveFalse() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1); // active=true via @Builder.Default
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.deactivateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId);

        verify(repo).save(argThat(e -> !e.isActive()));
    }

    @Test
    void deactivateEvent_asAdmin_deactivatesEventOwnedByAnotherTenant() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(baseEvent(eventId, OWNER_TENANT)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.deactivateEvent(ADMIN_USER, "ROLE_SUPER_ADMIN", eventId);

        verify(repo).save(argThat(e -> !e.isActive()));
    }

    @Test
    void activateEvent_refusesAdminRejectedEvent() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1);
        existing.setActive(false);
        existing.setRejected(true);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.activateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId));
        assertTrue(ex.getMessage().toLowerCase().contains("rejected"));
        verify(repo, never()).save(any());
    }

    @Test
    void rejectEvent_setsRejectedTrueAndForcesActiveFalse() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7); // active=true, rejected=false
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.rejectEvent(eventId);

        // Invariant: a rejected event is never left active.
        verify(repo).save(argThat(e -> e.isRejected() && !e.isActive()));
    }

    @Test
    void approveEvent_clearsRejectedFlagAndLeavesInactive() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7);
        existing.setActive(false);
        existing.setRejected(true);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approveEvent(eventId);

        // Approve clears rejected but does NOT republish — organizer re-activates.
        verify(repo).save(argThat(e -> !e.isRejected() && !e.isActive()));
    }

    @Test
    void rejectEvent_throwsWhenEventMissing() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));
        when(repo.findByEventIdAndDeletedFalse(any())).thenReturn(Optional.empty());

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.rejectEvent(UUID.randomUUID()));
        assertEquals("Event not found", ex.getMessage());
        verify(repo, never()).save(any());
    }

    // ── Organizer lifecycle notifications (email-first via user-service) ──
    // Contract: notify the OWNING organizer exactly when the flag actually
    // changes — never on an idempotent re-click, never on a refused action.

    private static EventService serviceWithNotify(EventRepository repo, OrganizerNotificationGateway orgNotify) {
        return new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class),
                mock(BookingGateway.class), mock(OrganizerGateway.class),
                mock(BookingNotificationGateway.class), orgNotify);
    }

    @Test
    void activateEvent_onRealActivation_notifiesOwningOrganizer() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1);
        existing.setActive(false); // draft -> live is a real state change
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.activateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId);

        // No sales start in the future, so no "sales open on" note.
        verify(orgNotify).notifyEventActivated(TENANT_1, eventId, "T", null);
    }

    @Test
    void activateEvent_alreadyActive_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1); // active=true via @Builder.Default
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.activateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId);

        verifyNoInteractions(orgNotify);
    }

    @Test
    void deactivateEvent_onRealDeactivation_notifiesOwningOrganizer() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1); // live -> unpublished is a real change
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        // Admin deactivating another tenant's event still notifies the OWNER.
        service.deactivateEvent(ADMIN_USER, "ROLE_SUPER_ADMIN", eventId);

        verify(orgNotify).notifyEventDeactivated(TENANT_1, "T");
    }

    @Test
    void deactivateEvent_alreadyInactive_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_1);
        existing.setActive(false);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.deactivateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId);

        verifyNoInteractions(orgNotify);
    }

    @Test
    void deactivateEvent_unauthorized_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(baseEvent(eventId, OWNER_TENANT)));

        assertThrows(RuntimeException.class,
                () -> service.deactivateEvent(OTHER_TENANT, "ROLE_EVENT_ORGANIZER", eventId));

        verifyNoInteractions(orgNotify);
        verify(repo, never()).save(any());
    }

    @Test
    void rejectEvent_onRealRejection_notifiesOwningOrganizer() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7); // rejected=false -> true is a real change
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.rejectEvent(eventId);

        // V17: the event id rides along for the in-app link; no reason was given.
        verify(orgNotify).notifyEventRejected(eq(TENANT_7), any(UUID.class), eq("T"), isNull());
    }

    @Test
    void rejectEvent_alreadyRejected_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7);
        existing.setRejected(true);
        existing.setActive(false);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.rejectEvent(eventId);

        verifyNoInteractions(orgNotify);
    }

    @Test
    void approveEvent_onRealUnrejection_notifiesOwningOrganizer() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7);
        existing.setRejected(true);
        existing.setActive(false);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approveEvent(eventId);

        verify(orgNotify).notifyEventApproved(TENANT_7, "T");
    }

    @Test
    void approveEvent_neverRejected_isNoOpAndDoesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        OrganizerNotificationGateway orgNotify = mock(OrganizerNotificationGateway.class);
        EventService service = serviceWithNotify(repo, orgNotify);

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, TENANT_7); // rejected=false already
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        service.approveEvent(eventId);

        verifyNoInteractions(orgNotify);
    }

    private Event existingEventFor(UUID eventId) {
        return Event.builder()
                .eventId(eventId).tenantUserUuid(TENANT_1).title("Jazz Night")
                .venue("Old Arena").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(5).plusHours(2))
                .totalCapacity(100).availableTickets(60).deleted(false).build();
    }

    @Test
    void updateEvent_venueChange_notifiesBookingService() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        BookingNotificationGateway notify = mock(BookingNotificationGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, mock(SeatCategoryGateway.class),
                mock(BookingGateway.class), mock(OrganizerGateway.class), notify, mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existingEventFor(eventId)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setVenue("New Stadium");

        service.updateEvent(TENANT_1, eventId, req);

        // venue changed → notify UPDATED with the new venue and no time change.
        verify(notify).notifyEventChange(eq(eventId), eq("UPDATED"), eq("Jazz Night"),
                isNull(), eq("New Stadium"));
    }

    @Test
    void updateEvent_descriptionOnlyChange_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        BookingNotificationGateway notify = mock(BookingNotificationGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, mock(SeatCategoryGateway.class),
                mock(BookingGateway.class), mock(OrganizerGateway.class), notify, mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existingEventFor(eventId)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setDescription("Now with an opening act");

        service.updateEvent(TENANT_1, eventId, req);

        // No customer-affecting field changed → no attendee notification.
        verifyNoInteractions(notify);
    }

    @Test
    void updateEvent_sameVenueValue_doesNotNotify() {
        EventRepository repo = mock(EventRepository.class);
        EventMapper mapper = mock(EventMapper.class);
        BookingNotificationGateway notify = mock(BookingNotificationGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mapper, mock(SeatCategoryGateway.class),
                mock(BookingGateway.class), mock(OrganizerGateway.class), notify, mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existingEventFor(eventId)));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        // Re-sends the SAME venue — a no-op change must not spam attendees.
        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setVenue("Old Arena");

        service.updateEvent(TENANT_1, eventId, req);

        verifyNoInteractions(notify);
    }

    @Test
    void deleteEvent_withNoBookings_deletes_andTellsNobody() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        BookingNotificationGateway notify = mock(BookingNotificationGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class),
                bookings, mock(OrganizerGateway.class), notify, mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event event = existingEventFor(eventId);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(event));
        when(repo.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));
        when(bookings.activeCountsIfKnown(any())).thenReturn(Optional.of(java.util.Map.of()));

        service.deleteEvent(TENANT_1, eventId);

        assertTrue(event.isDeleted());
        verifyNoInteractions(notify);
    }

    @Test
    void deleteEvent_withBookings_isRefused_pointingToCancel() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class),
                bookings, mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event event = existingEventFor(eventId);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(event));
        when(bookings.activeCountsIfKnown(any())).thenReturn(Optional.of(java.util.Map.of(eventId, 3L)));

        com.innbucks.eventservice.exception.ApiProblemException ex = assertThrows(
                com.innbucks.eventservice.exception.ApiProblemException.class,
                () -> service.deleteEvent(TENANT_1, eventId));

        assertEquals(EventService.HAS_BOOKINGS, ex.getErrorCode());
        assertEquals(3L, ex.getExtra().get("activeBookings"));
        assertFalse(event.isDeleted());
        verify(repo, never()).save(any());
    }

    @Test
    void deleteEvent_whenBookingsCannotBeChecked_deletesNothing() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class),
                bookings, mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existingEventFor(eventId)));
        when(bookings.activeCountsIfKnown(any())).thenReturn(Optional.empty());

        assertThrows(com.innbucks.eventservice.exception.ServiceUnavailableException.class,
                () -> service.deleteEvent(TENANT_1, eventId));
        verify(repo, never()).save(any());
    }

    @Test
    void aCancelledEvent_cannotBeDeleted_edited_orPublished() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class),
                mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event event = existingEventFor(eventId);
        event.setActive(false);
        event.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(event));

        UpdateEventRequestDTO req = new UpdateEventRequestDTO();
        req.setTitle("Back on");
        for (org.junit.jupiter.api.function.Executable call : java.util.List.<org.junit.jupiter.api.function.Executable>of(
                () -> service.deleteEvent(TENANT_1, eventId),
                () -> service.updateEvent(TENANT_1, eventId, req),
                () -> service.activateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId),
                () -> service.deactivateEvent(TENANT_1, "ROLE_EVENT_ORGANIZER", eventId))) {
            com.innbucks.eventservice.exception.ApiProblemException ex = assertThrows(
                    com.innbucks.eventservice.exception.ApiProblemException.class, call);
            assertEquals(EventLifecycleService.EVENT_CANCELLED, ex.getErrorCode());
        }
        verify(repo, never()).save(any());
    }

    // ---------------------------------------------------------------------
    // Organizer-scoped active/inactive listings behind GET /events/active and
    // GET /events/inactive for an EVENT_ORGANIZER: each routes through the
    // tenantUserUuid-scoped query (category or not), never the fleet-wide one.
    // ---------------------------------------------------------------------

    private static Event ownedBy(UUID eventId, UUID organizerUuid, boolean active) {
        return Event.builder()
                .eventId(eventId).tenantUserUuid(organizerUuid).title("Owned Event")
                .venue("Arena").country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(3))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(3).plusHours(2))
                .totalCapacity(100).availableTickets(100).deleted(false).active(active).build();
    }

    @Test
    void getMyActiveEvents_noCategory_delegatesToTheOrganizerScopedQuery() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        OrganizerGateway organizers = mock(OrganizerGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), new EventMapper(), mock(SeatCategoryGateway.class),
                bookings, organizers, mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(bookings.activeCountsByEventIds(any())).thenReturn(Collections.emptyMap());
        when(organizers.organizersByUserUuids(any())).thenReturn(Collections.emptyMap());
        when(repo.findByTenantUserUuidActiveOnly(eq(ORGANIZER_A), any(), any(), any(), any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(ownedBy(eventId, ORGANIZER_A, true))));

        Page<EventResponseDTO> result = service.getMyActiveEvents(
                ORGANIZER_A, null, null, null, null, null, 0, 10, "startDateTime");

        assertEquals(1, result.getNumberOfElements());
        assertEquals(eventId, result.getContent().get(0).getEventId());
        verify(repo).findByTenantUserUuidActiveOnly(eq(ORGANIZER_A), any(), any(), any(), any(), any(), any());
        verify(repo, never()).findAllActiveOnly(any(), any(), any(), any(), any(), any());
    }

    @Test
    void getMyActiveEvents_withCategory_delegatesToTheOrganizerScopedCategoryQuery() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        OrganizerGateway organizers = mock(OrganizerGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), new EventMapper(), mock(SeatCategoryGateway.class),
                bookings, organizers, mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(bookings.activeCountsByEventIds(any())).thenReturn(Collections.emptyMap());
        when(organizers.organizersByUserUuids(any())).thenReturn(Collections.emptyMap());
        when(repo.findByTenantUserUuidActiveOnlyByCategory(
                eq(ORGANIZER_A), any(), any(), any(), any(), eq(EventCategory.CONCERT), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(ownedBy(eventId, ORGANIZER_A, true))));

        Page<EventResponseDTO> result = service.getMyActiveEvents(
                ORGANIZER_A, null, null, null, null, EventCategory.CONCERT, 0, 10, "startDateTime");

        assertEquals(1, result.getNumberOfElements());
        verify(repo).findByTenantUserUuidActiveOnlyByCategory(
                eq(ORGANIZER_A), any(), any(), any(), any(), eq(EventCategory.CONCERT), any(), any());
        verify(repo, never()).findByTenantUserUuidActiveOnly(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void getMyInactiveEvents_noCategory_delegatesToTheOrganizerScopedQuery() {
        EventRepository repo = mock(EventRepository.class);
        BookingGateway bookings = mock(BookingGateway.class);
        OrganizerGateway organizers = mock(OrganizerGateway.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), new EventMapper(), mock(SeatCategoryGateway.class),
                bookings, organizers, mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(bookings.activeCountsByEventIds(any())).thenReturn(Collections.emptyMap());
        when(organizers.organizersByUserUuids(any())).thenReturn(Collections.emptyMap());
        when(repo.findByTenantUserUuidInactiveOnly(eq(ORGANIZER_A), any(), any(), any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(ownedBy(eventId, ORGANIZER_A, false))));

        Page<EventResponseDTO> result = service.getMyInactiveEvents(
                ORGANIZER_A, null, null, null, null, null, 0, 10, "startDateTime");

        assertEquals(1, result.getNumberOfElements());
        assertEquals(eventId, result.getContent().get(0).getEventId());
        verify(repo).findByTenantUserUuidInactiveOnly(eq(ORGANIZER_A), any(), any(), any(), any(), any());
        verify(repo, never()).findAllInactiveOnly(any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurityContext() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private static void authenticateAs(String... roles) {
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "staff@example.com", null,
                java.util.Arrays.stream(roles)
                        .map(r -> new org.springframework.security.core.authority.SimpleGrantedAuthority(r))
                        .toList());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void activateEvent_asProductManager_publishesEventOwnedByAnotherTenant() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event existing = baseEvent(eventId, OWNER_TENANT);
        existing.setActive(false);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(existing));
        when(repo.save(org.mockito.ArgumentMatchers.any(Event.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // A PRODUCT_MANAGER owns nothing, so the ownership check must let them
        // through — otherwise they pass @PreAuthorize and are refused inside,
        // which is the exact half-wired failure this guards.
        authenticateAs("ROLE_PRODUCT_MANAGER");
        service.activateEvent(null, "ROLE_PRODUCT_MANAGER", eventId);

        assertTrue(existing.isActive());
    }

    @Test
    void activateEvent_asProductOfficer_isStillRefused() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        when(repo.findByEventIdAndDeletedFalse(eventId))
                .thenReturn(Optional.of(baseEvent(eventId, OWNER_TENANT)));

        // Read-only. @PreAuthorize refuses them at the door; this pins that the
        // service does not quietly allow it either.
        authenticateAs("ROLE_PRODUCT_OFFICER");
        assertThrows(com.innbucks.eventservice.exception.ForbiddenException.class,
                () -> service.activateEvent(OTHER_TENANT, "ROLE_PRODUCT_OFFICER", eventId));
    }

    @Test
    void activateEvent_asProductManager_stillRefusesAnAdminRejectedEvent() {
        EventRepository repo = mock(EventRepository.class);
        EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"), mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class), mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

        UUID eventId = UUID.randomUUID();
        Event rejected = baseEvent(eventId, OWNER_TENANT);
        rejected.setRejected(true);
        when(repo.findByEventIdAndDeletedFalse(eventId)).thenReturn(Optional.of(rejected));

        // The active=true => rejected=false invariant holds for everyone: the
        // manager must /approve first, then /activate.
        authenticateAs("ROLE_PRODUCT_MANAGER");
        assertThrows(com.innbucks.eventservice.exception.ConflictException.class,
                () -> service.activateEvent(null, "ROLE_PRODUCT_MANAGER", eventId));
    }

    /** booking-service answers that nobody holds a ticket (a delete asks, TIC-58). */
    private static BookingGateway noBookings() {
        BookingGateway bookings = mock(BookingGateway.class);
        when(bookings.activeCountsIfKnown(any())).thenReturn(Optional.of(java.util.Map.of()));
        return bookings;
    }
}
