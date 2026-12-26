package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.config.BookingMetrics;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.AvailabilityResponseDTO;
import com.innbucks.bookingservice.dto.BookingItemDTO;
import com.innbucks.bookingservice.dto.BookingResponseDTO;
import com.innbucks.bookingservice.dto.CategoryBookingDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.ConfirmBookingRequestDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.entity.PromoCode;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import com.innbucks.bookingservice.repository.PromoCodeRepository;
import com.innbucks.bookingservice.security.Buyer;
import com.innbucks.bookingservice.testsupport.OnSaleEvents;
import com.innbucks.common.ticket.TicketNumbers;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class BookingServiceTest {

    private static final UUID DEFAULT_CATEGORY_ID = UUID.randomUUID();

    private static final BigDecimal DEFAULT_PRICE = new BigDecimal("10.00");
    private static final int DEFAULT_TOTAL_SEATS = 1000;

    /** The number a booking is on, and a signed-in customer on it. */
    private static final String OWNER_PHONE = "+263782606983";
    private static final Buyer OWNER = onPhone(OWNER_PHONE);
    private static final Buyer SOMEONE_ELSE = onPhone("+263770000000");

    private static Buyer onPhone(String phoneE164) {
        return new Buyer(phoneE164, Set.of(phoneE164));
    }

    /**
     * Holds a request plus the category capacity/price it resolves to (GA
     * model). {@code prices.length} is the number of tickets requested; the
     * category's single price is {@code prices[0]} (in GA a category has one
     * price — multiple distinct prices in one category is not a thing).
     */
    private static final class RequestFixture {
        final CreateBookingRequestDTO request;
        final UUID eventId;
        final BigDecimal price;
        final int qty;
        RequestFixture(CreateBookingRequestDTO request, UUID eventId, BigDecimal price, int qty) {
            this.request = request;
            this.eventId = eventId;
            this.price = price;
            this.qty = qty;
        }
    }

    /** N seats all priced at 1.00 — for the per-tier seat-cap boundary tests. */
    private static BigDecimal[] nPrices(int n) {
        BigDecimal[] prices = new BigDecimal[n];
        java.util.Arrays.fill(prices, BigDecimal.ONE);
        return prices;
    }

    private RequestFixture request(BigDecimal... prices) {
        UUID eventId = UUID.randomUUID();
        CreateBookingRequestDTO req = new CreateBookingRequestDTO();
        req.setEventId(eventId);
        // V22: the purchaser's name is required; the controller resolves it
        // (body or JWT) and writes it onto the request before the service.
        req.setCustomerName("Alice Moyo");
        List<CreateBookingRequestDTO.SeatItemRequest> seats = new ArrayList<>();
        for (int i = 0; i < prices.length; i++) {
            CreateBookingRequestDTO.SeatItemRequest s = new CreateBookingRequestDTO.SeatItemRequest();
            s.setCategoryId(DEFAULT_CATEGORY_ID);
            seats.add(s);
        }
        req.setSeats(seats);
        BigDecimal price = prices.length > 0 ? prices[0] : DEFAULT_PRICE;
        return new RequestFixture(req, eventId, price, prices.length);
    }

    // Mocked SeatServiceClient stubbing GET /seat-categories/{id} for the
    // fixture's category — the GA model resolves capacity + price + eventId by
    // category, not by picking a seat.
    private SeatServiceClient stubClient(RequestFixture fx) {
        SeatServiceClient client = mock(SeatServiceClient.class);
        CategoryLookupDTO category = CategoryLookupDTO.builder()
                .seatCategoryId(DEFAULT_CATEGORY_ID)
                .eventId(fx.eventId)
                .name("VIP")
                .price(fx.price)
                .totalSeats(DEFAULT_TOTAL_SEATS)
                .availableSeats(DEFAULT_TOTAL_SEATS)
                .build();
        when(client.getCategory(DEFAULT_CATEGORY_ID))
                .thenReturn(ApiResult.ok("Category retrieved successfully", category));
        return client;
    }

    /**
     * Default per-category inventory mock: every seed/claim/release succeeds
     * (tryClaim returns 1 = capacity available). Tests that need a sold-out
     * category pass a custom mock whose tryClaim returns 0.
     */
    private CategoryInventoryRepository successfulInventory() {
        CategoryInventoryRepository inv = mock(CategoryInventoryRepository.class);
        when(inv.seedIfAbsent(any(), anyInt())).thenReturn(1);
        when(inv.tryClaim(any(), anyInt())).thenReturn(1);
        when(inv.release(any(), anyInt())).thenReturn(1);
        return inv;
    }

    private BookingService newService(BookingRepository bookingRepo,
                                       BookingItemRepository itemRepo,
                                       SeatServiceClient seatClient) {
        return newService(bookingRepo, itemRepo, seatClient, mock(ApplicationEventPublisher.class));
    }

    private BookingService newService(BookingRepository bookingRepo,
                                       BookingItemRepository itemRepo,
                                       SeatServiceClient seatClient,
                                       ApplicationEventPublisher eventPublisher) {
        return newService(bookingRepo, itemRepo, successfulInventory(), seatClient, eventPublisher);
    }

    private BookingService newService(BookingRepository bookingRepo,
                                       BookingItemRepository itemRepo,
                                       CategoryInventoryRepository inventoryRepo,
                                       SeatServiceClient seatClient,
                                       ApplicationEventPublisher eventPublisher) {
        // Real QrCodeGenerator — fast (in-memory ZXing) and lets us assert
        // qrCode round-trips without mocking. The event client says every
        // event is on sale: createBooking asks before anything else and
        // refuses (503) when nobody answers.
        return new BookingService(bookingRepo, itemRepo, inventoryRepo, seatClient, eventPublisher,
                new QrCodeGenerator(), OnSaleEvents.provider(),
                mock(PlatformTransactionManager.class));
    }

    @Test
    void publicView_withholdsTicketCredentialUntilConfirmed() {
        BookingRepository repo = mock(BookingRepository.class);
        BookingService service = newService(repo, mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = java.util.UUID.randomUUID();
        BookingItem item = BookingItem.builder()
                .seatId(java.util.UUID.randomUUID())
                .categoryId(DEFAULT_CATEGORY_ID).categoryName("VIP")
                .priceAtBooking(new java.math.BigDecimal("50.00"))
                .ticketNumber("20260619-48291X")
                .build();

        // PENDING (unpaid) — the gate credential must be withheld.
        Booking pending = Booking.builder().id(id).eventId(java.util.UUID.randomUUID())
                .status(Booking.BookingStatus.PENDING).totalAmount(new java.math.BigDecimal("50.00"))
                .items(java.util.List.of(item)).build();
        when(repo.findByIdWithItems(id)).thenReturn(java.util.Optional.of(pending));

        var pendingView = service.getBookingByIdPublic(id);
        assertEquals(1, pendingView.getItems().size());
        assertNull(pendingView.getItems().get(0).getTicketNumber());
        assertNull(pendingView.getItems().get(0).getQrCode());

        // CONFIRMED (paid) — the credential is exposed so the ticket can render.
        Booking confirmed = Booking.builder().id(id).eventId(java.util.UUID.randomUUID())
                .status(Booking.BookingStatus.CONFIRMED).totalAmount(new java.math.BigDecimal("50.00"))
                .items(java.util.List.of(item)).build();
        when(repo.findByIdWithItems(id)).thenReturn(java.util.Optional.of(confirmed));

        var confirmedView = service.getBookingByIdPublic(id);
        assertEquals("20260619-48291X", confirmedView.getItems().get(0).getTicketNumber());
        assertNotNull(confirmedView.getItems().get(0).getQrCode());
    }

    @Test
    void createBooking_rejectsWhenCategorySoldOut() {
        // The per-category counter is the oversell guard: a claim that would
        // push remaining below zero returns 0 rows (tryClaim), which the service
        // turns into a 409 conflict. No booking row, no items.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("20.00"));

        CategoryInventoryRepository soldOut = mock(CategoryInventoryRepository.class);
        when(soldOut.seedIfAbsent(any(), anyInt())).thenReturn(0); // row already exists
        when(soldOut.tryClaim(any(), anyInt())).thenReturn(0);     // nothing left to claim
        BookingService service = newService(bookingRepo, itemRepo, soldOut,
                stubClient(fx), mock(ApplicationEventPublisher.class));

        com.innbucks.bookingservice.exception.BookingConflictException ex = assertThrows(
                com.innbucks.bookingservice.exception.BookingConflictException.class,
                () -> service.createBooking("user@example.com", null, fx.request));
        assertTrue(ex.getMessage().toLowerCase().contains("not enough tickets"));
        verify(bookingRepo, never()).save(any());
        verify(itemRepo, never()).saveAllAndFlush(any());
    }

    // ---- per-booking seat ceiling (tier-neutral) ----
    // The registration-tier ladder that used to sit here (tier 1 blocked
    // outright, tier 2 capped at 10, tier 3 at 15, tier 4 at 20) is gone: every
    // customer books on the same terms. What survives is a single flat ceiling,
    // set to what the top rung used to allow, purely as an inventory-abuse
    // guard — CreateBookingRequestDTO.seats carries no @Size, so without it one
    // request could reserve an entire venue.

    @Test
    void createBooking_allowsAnyCustomerUpToTheFlatSeatCeiling() {
        // 20 = the default ceiling, i.e. what only tier 4 could book before.
        RequestFixture fx = request(nPrices(20));
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        assertEquals(20, resp.getItems().size());
    }

    @Test
    void createBooking_rejectsAboveTheFlatSeatCeiling_asAPlain400_notATierViolation() {
        // Over the ceiling is a BadRequestException (400), NOT the old
        // TierRequirementException (422) — there is no tier to report, and the
        // caller can't fix it by upgrading their registration.
        RequestFixture fx = request(nPrices(21));
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.createBooking("u@example.com", null, fx.request));
        assertTrue(ex.getMessage().contains("20 seats"));
        assertFalse(ex.getMessage().toLowerCase().contains("tier"),
                "the ceiling message must not mention tiers — they no longer gate booking");
    }

    // ---- per-number cap on unpaid bookings ----
    // A booking is what POST /payments sends an EcoCash PIN prompt for, and
    // POST /bookings takes any phone the caller types.

    private static final String CAPPED_PHONE = "+263771234567";

    @Test
    void createBooking_aNumberWithFiveUnpaidBookings_is429_andNothingIsLookedUpOrHeld() {
        RequestFixture fx = request(BigDecimal.TEN);
        BookingRepository repo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        when(repo.countUnpaidSince(eq(CAPPED_PHONE), eq(Booking.BookingStatus.CONFIRMED), any())).thenReturn(5L);
        // The oldest of the five leaves the 15-minute window in about 9 minutes.
        when(repo.oldestUnpaidSince(eq(CAPPED_PHONE), eq(Booking.BookingStatus.CONFIRMED), any()))
                .thenReturn(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(6));
        BookingService service = newService(repo, mock(BookingItemRepository.class), seats);

        com.innbucks.bookingservice.exception.ApiProblemException ex = assertThrows(
                com.innbucks.bookingservice.exception.ApiProblemException.class,
                () -> service.createBooking("u@example.com", CAPPED_PHONE, fx.request));

        assertEquals(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, ex.getStatus());
        assertEquals(BookingService.TOO_MANY_UNPAID_BOOKINGS, ex.getErrorCode());
        assertEquals("This phone number has too many unpaid bookings. Pay for one of them, or try again later.",
                ex.getMessage());
        long retryAfter = (Long) ex.getExtra().get("retryAfterSeconds");
        assertTrue(retryAfter > 530 && retryAfter <= 541, "about nine minutes, was " + retryAfter);
        org.mockito.Mockito.verifyNoInteractions(seats);
        verify(repo, never()).save(any());
    }

    @Test
    void createBooking_belowTheCap_books_andCountsOnlyUnpaidOnesInTheLast15Minutes() {
        RequestFixture fx = request(BigDecimal.TEN);
        BookingRepository repo = mock(BookingRepository.class);
        when(repo.countUnpaidSince(eq(CAPPED_PHONE), any(), any())).thenReturn(4L);
        BookingService service = newService(repo, mock(BookingItemRepository.class), stubClient(fx));
        java.time.LocalDateTime before = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);

        assertEquals(1, service.createBooking("u@example.com", CAPPED_PHONE, fx.request).getItems().size());

        org.mockito.ArgumentCaptor<java.time.LocalDateTime> since =
                org.mockito.ArgumentCaptor.forClass(java.time.LocalDateTime.class);
        verify(repo).countUnpaidSince(eq(CAPPED_PHONE), eq(Booking.BookingStatus.CONFIRMED), since.capture());
        assertFalse(since.getValue().isBefore(before.minusMinutes(15)));
        assertFalse(since.getValue().isAfter(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(15)));
    }

    @Test
    void createBooking_withTheCapSwitchedOff_countsNothing() {
        RequestFixture fx = request(BigDecimal.TEN);
        BookingRepository repo = mock(BookingRepository.class);
        BookingService service = newService(repo, mock(BookingItemRepository.class), stubClient(fx));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "maxUnpaidPerNumber", 0);

        service.createBooking("u@example.com", CAPPED_PHONE, fx.request);

        verify(repo, never()).countUnpaidSince(any(), any(), any());
    }

    @Test
    void createBooking_doesNotConsultRegistrationTier_soAnUnregisteredCallerBooksNormally() {
        // The pre-change service blocked anyone whose tier wasn't 2/3/4
        // (maxSeatsForTier's `default -> 0`), which included every tier-1 and
        // every unrecognised customer. Nothing about the caller's registration
        // reaches createBooking any more, so this simply succeeds.
        RequestFixture fx = request(BigDecimal.TEN);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        assertEquals(1, resp.getItems().size());
    }

    @Test
    void createBooking_totalsPricePerTicket_andCreatesOneItemPerTicket() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        // GA: one category, one price. 3 tickets at 20.00 = 60.00.
        RequestFixture fx = request(new BigDecimal("20.00"), new BigDecimal("20.00"), new BigDecimal("20.00"));
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        ArgumentCaptor<Booking> savedBooking = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(savedBooking.capture());
        Booking booking = savedBooking.getValue();
        assertEquals(0, new BigDecimal("60.00").compareTo(booking.getTotalAmount()));
        assertEquals("user@example.com", booking.getUserEmail());
        assertEquals(Booking.BookingStatus.PENDING, booking.getStatus());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BookingItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(itemRepo).saveAllAndFlush(itemsCaptor.capture());
        assertEquals(3, itemsCaptor.getValue().size());
        assertEquals(3, resp.getItems().size());
    }

    // -- V22: purchaser name + per-ticket attendees --------------------------

    @Test
    void createBooking_persistsThePurchasersName() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        fx.request.setCustomerName("  Alice Moyo  ");
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        BookingResponseDTO resp = service.createBooking("alice@example.com", "+263771234567", fx.request);

        ArgumentCaptor<Booking> saved = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(saved.capture());
        assertEquals("Alice Moyo", saved.getValue().getCustomerName(), "trimmed");
        assertEquals("Alice Moyo", resp.getCustomerName());
    }

    @Test
    void createBooking_withoutAPurchaserName_isRefused_defenceInDepth() {
        // The controller normally guarantees this; a caller that bypasses it
        // must not be able to create a nameless booking.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        fx.request.setCustomerName("   ");
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.createBooking("alice@example.com", "+263771234567", fx.request));
        assertTrue(ex.getMessage().contains("full name"));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void createBooking_issuesTicketsInRequestOrder_soEachAttendeeLandsOnTheTicketTheyWereNamedFor() {
        // Two categories, interleaved: VIP (guest Tendai), GA (buyer's own),
        // VIP (guest Rudo). Grouping by category would have put both VIP
        // tickets first and shifted Rudo's name onto the GA ticket.
        UUID vip = DEFAULT_CATEGORY_ID;
        UUID ga = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        CreateBookingRequestDTO req = new CreateBookingRequestDTO();
        req.setEventId(eventId);
        req.setCustomerName("Alice Moyo");
        req.setSeats(List.of(
                seat(vip, attendee("Tendai Ncube", "tendai@example.com", "+263772000000")),
                seat(ga, null),
                seat(vip, attendee("Rudo Sibanda", null, "+263773000000"))));

        SeatServiceClient client = mock(SeatServiceClient.class);
        when(client.getCategory(vip)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(vip).eventId(eventId).name("VIP").price(new BigDecimal("100.00"))
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS).build()));
        when(client.getCategory(ga)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(ga).eventId(eventId).name("GA").price(new BigDecimal("40.00"))
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS).build()));

        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, client);

        BookingResponseDTO resp = service.createBooking("alice@example.com", "+263771234567", req);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BookingItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(itemRepo).saveAllAndFlush(itemsCaptor.capture());
        List<BookingItem> items = itemsCaptor.getValue();
        assertEquals(3, items.size());

        assertEquals("VIP", items.get(0).getCategoryName());
        assertEquals("Tendai Ncube", items.get(0).getAttendeeName());
        assertEquals("tendai@example.com", items.get(0).getAttendeeEmail());
        assertEquals("+263772000000", items.get(0).getAttendeePhone());

        assertEquals("GA", items.get(1).getCategoryName());
        assertNull(items.get(1).getAttendeeName());
        assertNull(items.get(1).getAttendeeEmail());
        assertNull(items.get(1).getAttendeePhone());

        assertEquals("VIP", items.get(2).getCategoryName());
        assertEquals("Rudo Sibanda", items.get(2).getAttendeeName());
        assertNull(items.get(2).getAttendeeEmail());
        assertEquals("+263773000000", items.get(2).getAttendeePhone());

        // Sequential ticket index follows request order too.
        assertEquals(List.of(1, 2, 3), items.stream().map(BookingItem::getSeatNumber).toList());
        // Total unaffected by ordering: 100 + 40 + 100.
        assertEquals(0, new BigDecimal("240.00").compareTo(resp.getTotalAmount()));
        // The authenticated response carries the attendee contact.
        assertEquals("Tendai Ncube", resp.getItems().get(0).getAttendeeName());
        assertEquals("+263772000000", resp.getItems().get(0).getAttendeePhone());
        assertEquals("tendai@example.com", resp.getItems().get(0).getAttendeeEmail());
    }

    @Test
    void publicViews_carryTheAttendeeName_butNeverTheirContact() {
        // The public magic-link view is reachable by anyone holding the UUID:
        // the name is on the ticket face, the contact is harvestable PII.
        BookingRepository repo = mock(BookingRepository.class);
        BookingService service = newService(repo, mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        BookingItem item = BookingItem.builder()
                .seatId(UUID.randomUUID()).categoryId(DEFAULT_CATEGORY_ID).categoryName("VIP")
                .priceAtBooking(new BigDecimal("50.00")).ticketNumber("20260619-48291X")
                .attendeeName("Tendai Ncube").attendeeEmail("tendai@example.com").attendeePhone("+263772000000")
                .build();
        Booking confirmed = Booking.builder().id(id).eventId(UUID.randomUUID())
                .userEmail("alice@example.com").phoneNumber(OWNER_PHONE).customerName("Alice Moyo")
                .status(Booking.BookingStatus.CONFIRMED).totalAmount(new BigDecimal("50.00"))
                .items(List.of(item)).build();
        when(repo.findByIdWithItems(id)).thenReturn(Optional.of(confirmed));

        var publicView = service.getBookingByIdPublic(id);
        assertEquals("Tendai Ncube", publicView.getItems().get(0).getAttendeeName());
        assertNull(publicView.getItems().get(0).getAttendeeEmail());
        assertNull(publicView.getItems().get(0).getAttendeePhone());

        // The owner's authenticated view has the full record.
        var ownerView = service.getBookingById(id, OWNER, false);
        assertEquals("Alice Moyo", ownerView.getCustomerName());
        assertEquals("Tendai Ncube", ownerView.getItems().get(0).getAttendeeName());
        assertEquals("tendai@example.com", ownerView.getItems().get(0).getAttendeeEmail());
        assertEquals("+263772000000", ownerView.getItems().get(0).getAttendeePhone());
    }

    private static CreateBookingRequestDTO.SeatItemRequest seat(UUID categoryId,
                                                                CreateBookingRequestDTO.AttendeeRequest attendee) {
        CreateBookingRequestDTO.SeatItemRequest s = new CreateBookingRequestDTO.SeatItemRequest();
        s.setCategoryId(categoryId);
        s.setAttendee(attendee);
        return s;
    }

    private static CreateBookingRequestDTO.AttendeeRequest attendee(String name, String email, String phone) {
        CreateBookingRequestDTO.AttendeeRequest a = new CreateBookingRequestDTO.AttendeeRequest();
        a.setFullName(name);
        a.setEmail(email);
        a.setPhoneNumber(phone);
        return a;
    }

    @Test
    void createBooking_rejectsWhenCategoryBelongsToDifferentEvent() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        // seat-service says the category belongs to a different event than the
        // one in the booking request.
        SeatServiceClient client = mock(SeatServiceClient.class);
        CategoryLookupDTO mismatched = CategoryLookupDTO.builder()
                .seatCategoryId(DEFAULT_CATEGORY_ID)
                .eventId(UUID.randomUUID()) // != fx.eventId
                .name("VIP").price(fx.price)
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS)
                .build();
        when(client.getCategory(DEFAULT_CATEGORY_ID))
                .thenReturn(ApiResult.ok("ok", mismatched));
        BookingService service = newService(bookingRepo, itemRepo, client);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.createBooking("user@example.com", null, fx.request));
        assertTrue(ex.getMessage().contains("does not belong to event"));
        verify(bookingRepo, never()).save(any());
        verify(itemRepo, never()).saveAllAndFlush(any());
    }

    private static final UUID EARLY_TIER = UUID.fromString("6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f");
    private static final UUID PHASE_TIER = UUID.fromString("7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a");

    /** VIP at 150.00 with Early bird 100.00 (5 tickets) and Phase 1 120.00, both ending as given. */
    private SeatServiceClient tieredClient(RequestFixture fx, String endsAt) {
        SeatServiceClient client = mock(SeatServiceClient.class);
        when(client.getCategory(DEFAULT_CATEGORY_ID)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(DEFAULT_CATEGORY_ID).eventId(fx.eventId).name("VIP")
                .price(new BigDecimal("150.00"))
                .priceTiers(List.of(
                        CategoryLookupDTO.PriceTier.builder().id(EARLY_TIER).name("Early bird")
                                .price(new BigDecimal("100.00")).endsAt(endsAt).quantity(5).build(),
                        CategoryLookupDTO.PriceTier.builder().id(PHASE_TIER).name("Phase 1")
                                .price(new BigDecimal("120.00")).endsAt(endsAt).build()))
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS)
                .build()));
        return client;
    }

    private static String inDays(int days) {
        return LocalDateTime.now(ZoneOffset.UTC).plusDays(days).withNano(0) + "Z";
    }

    private static BookingItemRepository.TierActiveItemCount tierCount(UUID tierId, long count) {
        return new BookingItemRepository.TierActiveItemCount() {
            public UUID getPriceTierId() { return tierId; }
            public Long getCount() { return count; }
        };
    }

    @Test
    void createBooking_countsTheTierAfterClaimingStock_andSplitsAtItsQuantity() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        CategoryInventoryRepository inventory = successfulInventory();
        RequestFixture fx = request(nPrices(4));
        when(itemRepo.countActiveByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER),
                Booking.BookingStatus.CANCELLED)).thenReturn(List.of(tierCount(EARLY_TIER, 3)));
        BookingService service = newService(bookingRepo, itemRepo, inventory, tieredClient(fx, inDays(7)),
                mock(ApplicationEventPublisher.class));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        // 3 of the 5 early-bird tickets are gone: two more at 100.00, then Phase 1.
        assertEquals(List.of("Early bird", "Early bird", "Phase 1", "Phase 1"),
                resp.getItems().stream().map(BookingItemDTO::getPriceTierName).toList());
        assertEquals(0, new BigDecimal("440.00").compareTo(resp.getTotalAmount()));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BookingItem>> items = ArgumentCaptor.forClass(List.class);
        verify(itemRepo).saveAllAndFlush(items.capture());
        assertEquals(EARLY_TIER, items.getValue().get(0).getPriceTierId());
        assertEquals(0, new BigDecimal("120.00").compareTo(items.getValue().get(3).getPriceAtBooking()));
        // The count is only exact under the category's stock row lock.
        InOrder order = inOrder(inventory, itemRepo);
        order.verify(inventory).tryClaim(DEFAULT_CATEGORY_ID, 4);
        order.verify(itemRepo).countActiveByCategoryAndPriceTiers(any(), any(), any());
    }

    /** VIP at 150.00 with {@code first} ahead of Phase 1 120.00 (a week). */
    private SeatServiceClient tieredClient(RequestFixture fx, CategoryLookupDTO.PriceTier first) {
        SeatServiceClient client = mock(SeatServiceClient.class);
        when(client.getCategory(DEFAULT_CATEGORY_ID)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(DEFAULT_CATEGORY_ID).eventId(fx.eventId).name("VIP")
                .price(new BigDecimal("150.00"))
                .priceTiers(List.of(first,
                        CategoryLookupDTO.PriceTier.builder().id(PHASE_TIER).name("Phase 1")
                                .price(new BigDecimal("120.00")).endsAt(inDays(7)).build()))
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS)
                .build()));
        return client;
    }

    @Test
    void createBooking_aBuyerAtTheirTierLimit_paysTheNextTierForTheRest() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        CategoryInventoryRepository inventory = successfulInventory();
        RequestFixture fx = request(nPrices(3));
        when(itemRepo.countActiveForEmailByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER),
                "user@example.com", Booking.BookingStatus.CANCELLED)).thenReturn(List.of(tierCount(EARLY_TIER, 1)));
        BookingService service = newService(bookingRepo, itemRepo, inventory, tieredClient(fx,
                        CategoryLookupDTO.PriceTier.builder().id(EARLY_TIER).name("Early bird")
                                .price(new BigDecimal("100.00")).endsAt(inDays(7)).maxPerCustomer(2).build()),
                mock(ApplicationEventPublisher.class));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        // Holds one already, may hold two: one more at 100.00, the rest at Phase 1.
        assertEquals(List.of("Early bird", "Phase 1", "Phase 1"),
                resp.getItems().stream().map(BookingItemDTO::getPriceTierName).toList());
        assertEquals(0, new BigDecimal("340.00").compareTo(resp.getTotalAmount()));
        verify(itemRepo, never()).countActiveByCategoryAndPriceTiers(any(), any(), any());
        InOrder order = inOrder(inventory, itemRepo);
        order.verify(inventory).tryClaim(DEFAULT_CATEGORY_ID, 3);
        order.verify(itemRepo).countActiveForEmailByCategoryAndPriceTiers(any(), any(), any(), any());
    }

    @Test
    void createBooking_withAPhone_countsTheBuyersTicketsByPhone() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(nPrices(2));
        when(itemRepo.countActiveForPhoneByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER),
                "+263771234567", Booking.BookingStatus.CANCELLED)).thenReturn(List.of(tierCount(EARLY_TIER, 2)));
        BookingService service = newService(bookingRepo, itemRepo, tieredClient(fx,
                CategoryLookupDTO.PriceTier.builder().id(EARLY_TIER).name("Early bird")
                        .price(new BigDecimal("100.00")).endsAt(inDays(7)).maxPerCustomer(2).build()));

        BookingResponseDTO resp = service.createBooking("user@example.com", "+263771234567", fx.request);

        assertEquals(List.of("Phase 1", "Phase 1"),
                resp.getItems().stream().map(BookingItemDTO::getPriceTierName).toList());
        verify(itemRepo, never()).countActiveForEmailByCategoryAndPriceTiers(any(), any(), any(), any());
    }

    @Test
    void createBooking_refundedTicketsKeepTheirPlace_whenTheTierDoesNotReopen() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(nPrices(1));
        when(itemRepo.countActiveByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER),
                Booking.BookingStatus.CANCELLED)).thenReturn(List.of(tierCount(EARLY_TIER, 3)));
        when(itemRepo.countRefundedByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER)))
                .thenReturn(List.of(tierCount(EARLY_TIER, 2)));
        BookingService service = newService(bookingRepo, itemRepo, tieredClient(fx,
                CategoryLookupDTO.PriceTier.builder().id(EARLY_TIER).name("Early bird")
                        .price(new BigDecimal("100.00")).quantity(5).refundsReopen(false).build()));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        // 3 held or sold + 2 refunded = the tier's 5.
        assertEquals("Phase 1", resp.getItems().get(0).getPriceTierName());
        assertEquals(0, new BigDecimal("120.00").compareTo(resp.getTotalAmount()));
    }

    @Test
    void createBooking_aTierThatReopens_neverAsksForRefunds() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(nPrices(1));
        BookingService service = newService(bookingRepo, itemRepo, tieredClient(fx, inDays(7)));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        assertEquals("Early bird", resp.getItems().get(0).getPriceTierName());
        verify(itemRepo, never()).countRefundedByCategoryAndPriceTiers(any(), any());
    }

    // --- promo codes (V27) ---

    private static final UUID PROMO_ID = UUID.fromString("1b2c3d4e-5f6a-4b7c-8d9e-0f1a2b3c4d5e");

    private static PromoCode promo(PromoCode.DiscountType type, String value) {
        return PromoCode.builder().id(PROMO_ID).code("EARLY10").discountType(type)
                .discountValue(new BigDecimal(value)).active(true).build();
    }

    private static PromoCodeRepository promoRepo(RequestFixture fx, PromoCode code) {
        PromoCodeRepository repo = mock(PromoCodeRepository.class);
        when(repo.lockByEventIdAndCode(fx.eventId, "EARLY10")).thenReturn(Optional.ofNullable(code));
        return repo;
    }

    @Test
    void createBooking_aPromoCode_comesOffEachTicketAfterItsTier_andIsRecorded() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        CategoryInventoryRepository inventory = successfulInventory();
        RequestFixture fx = request(nPrices(2));
        fx.request.setPromoCode(" early10 ");
        when(itemRepo.countActiveByCategoryAndPriceTiers(DEFAULT_CATEGORY_ID, List.of(EARLY_TIER),
                Booking.BookingStatus.CANCELLED)).thenReturn(List.of(tierCount(EARLY_TIER, 4)));
        PromoCodeRepository promos = promoRepo(fx, promo(PromoCode.DiscountType.PERCENT, "10"));
        BookingService service = newService(bookingRepo, itemRepo, inventory, tieredClient(fx, inDays(7)),
                mock(ApplicationEventPublisher.class));
        service.setPromoCodeRepository(promos);

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        // One left at Early bird 100.00 -> 90.00, then Phase 1 120.00 -> 108.00.
        assertEquals(0, new BigDecimal("198.00").compareTo(resp.getTotalAmount()));
        assertEquals("EARLY10", resp.getPromoCode());
        assertEquals(0, new BigDecimal("22.00").compareTo(resp.getDiscountAmount()));
        assertEquals(0, new BigDecimal("90.00").compareTo(resp.getItems().get(0).getPriceAtBooking()));
        assertEquals(0, new BigDecimal("10.00").compareTo(resp.getItems().get(0).getDiscountAmount()));
        assertEquals(0, new BigDecimal("12.00").compareTo(resp.getItems().get(1).getDiscountAmount()));
        ArgumentCaptor<Booking> saved = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(saved.capture());
        assertEquals(PROMO_ID, saved.getValue().getPromoCodeId());
        // The code is locked after the stock, so its uses are counted under both.
        InOrder order = inOrder(inventory, promos);
        order.verify(inventory).tryClaim(DEFAULT_CATEGORY_ID, 2);
        order.verify(promos).lockByEventIdAndCode(fx.eventId, "EARLY10");
    }

    @Test
    void createBooking_anUnknownOrSwitchedOffCode_isRefusedAsInvalid() {
        RequestFixture fx = request(nPrices(1));
        fx.request.setPromoCode("EARLY10");
        BookingService unknown = newService(mock(BookingRepository.class), mock(BookingItemRepository.class),
                stubClient(fx));
        unknown.setPromoCodeRepository(promoRepo(fx, null));
        PromoCode off = promo(PromoCode.DiscountType.PERCENT, "10");
        off.setActive(false);
        BookingService switchedOff = newService(mock(BookingRepository.class), mock(BookingItemRepository.class),
                stubClient(fx));
        switchedOff.setPromoCodeRepository(promoRepo(fx, off));

        for (BookingService service : List.of(unknown, switchedOff)) {
            ApiProblemException ex = assertThrows(ApiProblemException.class,
                    () -> service.createBooking("user@example.com", null, fx.request));
            assertEquals("PROMO_CODE_INVALID", ex.getErrorCode());
        }
    }

    @Test
    void createBooking_aCodeUsedUp_orUsedUpByThisBuyer_isRefused() {
        RequestFixture fx = request(nPrices(1));
        fx.request.setPromoCode("EARLY10");
        PromoCode limited = promo(PromoCode.DiscountType.PERCENT, "10");
        limited.setMaxUses(5);
        BookingRepository full = mock(BookingRepository.class);
        when(full.countByPromoCodeIdAndStatusNot(PROMO_ID, Booking.BookingStatus.CANCELLED)).thenReturn(5L);
        BookingService usedUp = newService(full, mock(BookingItemRepository.class), stubClient(fx));
        usedUp.setPromoCodeRepository(promoRepo(fx, limited));

        PromoCode oncePerBuyer = promo(PromoCode.DiscountType.PERCENT, "10");
        oncePerBuyer.setMaxUsesPerCustomer(1);
        BookingRepository mine = mock(BookingRepository.class);
        when(mine.countByPromoCodeIdAndPhoneNumberAndStatusNot(PROMO_ID, "+263771234567",
                Booking.BookingStatus.CANCELLED)).thenReturn(1L);
        BookingService limitReached = newService(mine, mock(BookingItemRepository.class), stubClient(fx));
        limitReached.setPromoCodeRepository(promoRepo(fx, oncePerBuyer));

        assertEquals("PROMO_CODE_USED_UP", assertThrows(ApiProblemException.class,
                () -> usedUp.createBooking("user@example.com", null, fx.request)).getErrorCode());
        assertEquals("PROMO_CODE_LIMIT_REACHED", assertThrows(ApiProblemException.class,
                () -> limitReached.createBooking("user@example.com", "+263771234567", fx.request)).getErrorCode());
    }

    @Test
    void createBooking_aCodeForOtherCategories_isNotApplicable() {
        RequestFixture fx = request(nPrices(1));
        fx.request.setPromoCode("EARLY10");
        PromoCode otherCategory = promo(PromoCode.DiscountType.FIXED, "5");
        otherCategory.setCategoryIds(new java.util.HashSet<>(List.of(UUID.randomUUID())));
        BookingService service = newService(mock(BookingRepository.class), mock(BookingItemRepository.class),
                stubClient(fx));
        service.setPromoCodeRepository(promoRepo(fx, otherCategory));

        assertEquals("PROMO_CODE_NOT_APPLICABLE", assertThrows(ApiProblemException.class,
                () -> service.createBooking("user@example.com", null, fx.request)).getErrorCode());
    }

    @Test
    void createBooking_withoutACode_neverTouchesPromoCodes() {
        RequestFixture fx = request(nPrices(1));
        PromoCodeRepository promos = mock(PromoCodeRepository.class);
        BookingService service = newService(mock(BookingRepository.class), mock(BookingItemRepository.class),
                stubClient(fx));
        service.setPromoCodeRepository(promos);

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        assertNull(resp.getPromoCode());
        assertNull(resp.getDiscountAmount());
        verifyNoInteractions(promos);
    }

    @Test
    void createBooking_afterEveryTierHasEnded_chargesThePrice_andCountsNothing() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(nPrices(2));
        BookingService service = newService(bookingRepo, itemRepo, tieredClient(fx, inDays(-1)));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        assertEquals(0, new BigDecimal("300.00").compareTo(resp.getTotalAmount()));
        assertNull(resp.getItems().get(0).getPriceTierName());
        verify(itemRepo, never()).countActiveByCategoryAndPriceTiers(any(), any(), any());
    }

    @Test
    void createBooking_withoutTiers_chargesThePrice_andCountsNothing() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("150.00"));
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        assertEquals(0, new BigDecimal("150.00").compareTo(resp.getTotalAmount()));
        assertNull(resp.getItems().get(0).getPriceTierName());
        verify(itemRepo, never()).countActiveByCategoryAndPriceTiers(any(), any(), any());
    }

    @Test
    void createBooking_derivesPriceAndCategoryFromSeatService() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("99.99"));
        SeatServiceClient client = mock(SeatServiceClient.class);
        CategoryLookupDTO category = CategoryLookupDTO.builder()
                .seatCategoryId(DEFAULT_CATEGORY_ID).eventId(fx.eventId)
                .name("Diamond").price(new BigDecimal("99.99"))
                .totalSeats(DEFAULT_TOTAL_SEATS).availableSeats(DEFAULT_TOTAL_SEATS)
                .build();
        when(client.getCategory(DEFAULT_CATEGORY_ID))
                .thenReturn(ApiResult.ok("ok", category));
        BookingService service = newService(bookingRepo, itemRepo, client);

        BookingResponseDTO resp = service.createBooking("user@example.com", null, fx.request);

        assertEquals(0, new BigDecimal("99.99").compareTo(resp.getTotalAmount()));
        assertEquals("Diamond", resp.getItems().get(0).getCategoryName());
        assertEquals("GA", resp.getItems().get(0).getRowLabel());
        assertEquals(0, new BigDecimal("99.99").compareTo(resp.getItems().get(0).getPriceAtBooking()));
    }

    @Test
    void createBooking_generatesUniqueTicketNumbersForEachSeat() {
        RequestFixture fx = request(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        long unique = resp.getItems().stream().map(i -> i.getTicketNumber()).distinct().count();
        assertEquals(resp.getItems().size(), unique, "ticket numbers should be unique");

        // Format: YYYYMMDD-XXXXX-XXXXX (Crockford base32, at least one letter);
        // the legacy YYYYMMDD-DDDDDL is never issued again.
        assertTrue(resp.getItems().stream().allMatch(i -> TicketNumbers.isCurrent(i.getTicketNumber())),
                "unexpected ticket numbers: " + resp.getItems().stream().map(i -> i.getTicketNumber()).toList());
    }

    @Test
    void createBooking_ticketNumbersVaryAcrossBookings_notDrawnFromAPredictableSequence() {
        // Security regression guard for the SecureRandom swap. A ticket number
        // is the QR-code payload validated at the gate, so it must be
        // unpredictable. We can't assert "is a CSPRNG" directly, but we CAN
        // assert the variable part (ten base32 symbols) spreads widely across
        // many generations — a regression to a constant, a fixed seed, or a
        // tiny cycle would collapse that spread and fail here.
        java.util.Set<String> variablePart = new java.util.HashSet<>();
        for (int i = 0; i < 200; i++) {
            RequestFixture fx = request(BigDecimal.ONE);
            BookingService perCall = newService(mock(BookingRepository.class),
                    mock(BookingItemRepository.class), stubClient(fx));
            String ticket = perCall.createBooking("u@example.com", null, fx.request)
                    .getItems().get(0).getTicketNumber();
            // Strip the leading "YYYYMMDD-" date prefix; keep the random tail.
            variablePart.add(ticket.substring(ticket.indexOf('-') + 1));
        }
        // 200 draws from a 2^50 space: a repeat is vanishingly unlikely with a
        // real CSPRNG. Anything under ~190 distinct values signals the
        // randomness collapsed (constant, fixed seed, or tiny cycle).
        assertTrue(variablePart.size() >= 190,
                "ticket randomness collapsed: only " + variablePart.size() + " distinct of 200");
    }

    @Test
    void createBooking_producesConfirmationNumberWithExpectedFormat() {
        RequestFixture fx = request(BigDecimal.TEN);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        // Format: INN-YYYYMMDD-XXXXXX (6 hex chars upper)
        assertTrue(Pattern.matches("INN-\\d{8}-[A-F0-9]{6}", resp.getConfirmationNumber()),
                "unexpected confirmation number: " + resp.getConfirmationNumber());
    }

    @Test
    void getBookingById_rejectsWhenAccessedByDifferentUser() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com").phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.findByIdWithItems(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.getBookingById(id, SOMEONE_ELSE, false));
        assertEquals("Access denied", ex.getMessage());
    }

    @Test
    void aBookingsEmail_neverMakesItTheCallersOwn_onAnyReadOrWrite() {
        // The email on a booking is typed by the buyer or the seller, and the
        // one on an account may never have been checked. Two that match say
        // nothing about whose booking it is; the phone does.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        Booking booking = confirmedBooking("shared@example.com", OWNER_PHONE);
        when(bookingRepo.findByIdWithItems(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepo.lockById(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepo.findByConfirmationNumberWithItems(booking.getConfirmationNumber()))
                .thenReturn(Optional.of(booking));
        Buyer sameEmail = new Buyer("+263770000000", Set.of("+263770000000", "shared@example.com"));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.getBookingById(booking.getId(), sameEmail, false));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.cancelBooking(booking.getId(), sameEmail, false));
        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getByConfirmationNumber(booking.getConfirmationNumber(), sameEmail, false, null));
        assertEquals(Booking.BookingStatus.CONFIRMED, booking.getStatus());
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void getMyBookings_asksForTheProvenPhoneAndTheSignInNamesTogether_neverTheEmailAlone() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        Buyer caller = new Buyer(OWNER_PHONE, Set.of(OWNER_PHONE, "alice@example.com"));
        when(bookingRepo.findByPhoneNumberAndUserEmailIn(OWNER_PHONE, caller.signInNames()))
                .thenReturn(List.of(confirmedBooking("alice@example.com", OWNER_PHONE)));

        assertEquals(1, service.getMyBookings(caller).size());
    }

    @Test
    void getMyBookings_forASessionNoPhoneProved_isEmpty_andReadsNothing() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        assertTrue(service.getMyBookings(Buyer.NOBODY).isEmpty());

        verifyNoInteractions(bookingRepo);
    }

    @Test
    void getBookingById_throwsWhenMissing() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        when(bookingRepo.findByIdWithItems(any())).thenReturn(Optional.empty());
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.getBookingById(UUID.randomUUID(), OWNER, false));
        assertEquals("Booking not found", ex.getMessage());
    }

    @Test
    void getBookingById_missing_throwsTypedNotFound_so404NotBare500() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        when(bookingRepo.findByIdWithItems(any())).thenReturn(Optional.empty());
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        // Pin the TYPE, not just the message: GlobalExceptionHandler maps
        // NotFoundException -> 404; a bare RuntimeException falls to the
        // catch-all -> 500. Internal S2S callers + Swagger expect 404.
        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getBookingById(UUID.randomUUID(), OWNER, false));
    }

    @Test
    void getBookingById_aBookingWithNoPhone_isNobodys_andDeniesWithoutNpe() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        // An old row may hold neither an email nor a phone. It is a clean 403,
        // NOT a NullPointerException -> 500, for a caller with a proven phone
        // and for one without: no phone on either side is not a match.
        Booking booking = Booking.builder().id(id).userEmail(null).phoneNumber(null)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.findByIdWithItems(id)).thenReturn(Optional.of(booking));

        for (Buyer caller : List.of(OWNER, Buyer.NOBODY)) {
            org.springframework.security.access.AccessDeniedException ex = assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> service.getBookingById(id, caller, false));
            assertEquals("Access denied", ex.getMessage());
        }
    }

    @Test
    void cancelBooking_byOwner_transitionsPendingToCancelled() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com").phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.cancelBooking(id, OWNER, false);

        assertEquals(Booking.BookingStatus.CANCELLED, booking.getStatus());
        verify(bookingRepo).save(booking);
    }

    @Test
    void cancelBooking_rejectsConfirmedBookings() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com").phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.CONFIRMED).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.cancelBooking(id, OWNER, false));
        assertTrue(ex.getMessage().contains("confirmed"));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void cancelBooking_rejectsAlreadyCancelledBookings() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com").phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.CANCELLED).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.cancelBooking(id, OWNER, false));
        assertTrue(ex.getMessage().contains("already cancelled"));
    }

    @Test
    void cancelBooking_rejectsWhenNotOwner() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com").phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.cancelBooking(id, SOMEONE_ELSE, false));
        assertEquals("Access denied", ex.getMessage());
        assertEquals(Booking.BookingStatus.PENDING, booking.getStatus());
    }

    @Test
    void confirmBooking_transitionsPendingToConfirmed() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.confirmBooking(id);

        assertEquals(Booking.BookingStatus.CONFIRMED, booking.getStatus());
        verify(bookingRepo).save(booking);
    }

    @Test
    void confirmBooking_recordsTheRailThatPaid_andShowsItAsThePaymentMethod() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        BookingResponseDTO resp = service.confirmBooking(id,
                ConfirmBookingRequestDTO.builder().paymentRail("ECOCASH").build());

        assertEquals("ECOCASH", booking.getPaymentRail());
        assertEquals("ECOCASH", resp.getPaymentMethod());
        assertEquals("EcoCash", resp.getPaymentMethodLabel());
    }

    @Test
    void confirmBooking_ignoresAMalformedRail_neverRefusesAPaidConfirm() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("owner@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        BookingResponseDTO resp = service.confirmBooking(id,
                ConfirmBookingRequestDTO.builder().paymentRail("eco cash; DROP").build());

        assertEquals(Booking.BookingStatus.CONFIRMED, booking.getStatus());
        assertNull(booking.getPaymentRail());
        assertNull(resp.getPaymentMethod());
    }

    @Test
    void confirmBooking_replay_fillsAMissingRail_butNeverChangesARecordedOne() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        UUID missing = UUID.randomUUID();
        Booking unrecorded = Booking.builder().id(missing).status(Booking.BookingStatus.CONFIRMED)
                .userEmail("u@example.com").totalAmount(BigDecimal.TEN).items(new ArrayList<>()).build();
        UUID recorded = UUID.randomUUID();
        Booking paid = Booking.builder().id(recorded).status(Booking.BookingStatus.CONFIRMED)
                .userEmail("u@example.com").totalAmount(BigDecimal.TEN).paymentRail("INNBUCKS_CODE")
                .items(new ArrayList<>()).build();
        when(bookingRepo.lockById(missing)).thenReturn(Optional.of(unrecorded));
        when(bookingRepo.lockById(recorded)).thenReturn(Optional.of(paid));

        service.confirmBooking(missing, ConfirmBookingRequestDTO.builder().paymentRail("ZIMSWITCH_CARD").build());
        BookingResponseDTO resp = service.confirmBooking(recorded,
                ConfirmBookingRequestDTO.builder().paymentRail("ECOCASH").build());

        assertEquals("ZIMSWITCH_CARD", unrecorded.getPaymentRail());
        assertEquals("INNBUCKS_CODE", paid.getPaymentRail());
        assertEquals("INNBUCKS", resp.getPaymentMethod());
        assertEquals("InnBucks", resp.getPaymentMethodLabel());
    }

    @Test
    void confirmBooking_alreadyConfirmed_isIdempotentReplay() {
        // Was: this test asserted that re-confirming a CONFIRMED booking throws.
        // Audit hardening: confirm is now idempotent for CONFIRMED — payment-service
        // retries (or replicas that lost their in-memory idempotency cache) must
        // see the same response, not a false 409 right after a successful confirm.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).status(Booking.BookingStatus.CONFIRMED)
                .userEmail("u@example.com").totalAmount(BigDecimal.TEN)
                .confirmationNumber("INN-20260602-AB12CD")
                .items(new ArrayList<>())
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        BookingResponseDTO resp = service.confirmBooking(id);

        assertEquals(id, resp.getId());
        assertEquals(Booking.BookingStatus.CONFIRMED, resp.getStatus());
        // No state mutation — replay returns the existing row, doesn't re-save.
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void confirmBooking_cancelledBooking_stillRejects() {
        // CANCELLED is still a real error — it must NOT idempotent-replay.
        // A CANCELLED booking can't be confirmed; that's a client bug, not a retry.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).status(Booking.BookingStatus.CANCELLED)
                .userEmail("u@example.com").totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> service.confirmBooking(id));
        assertTrue(ex.getMessage().toLowerCase().contains("pending"));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void createBooking_publishesBookingCreatedEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        RequestFixture fx = request(BigDecimal.TEN);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx), publisher);

        service.createBooking("u@example.com", null, fx.request);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        assertInstanceOf(BookingDomainEvent.BookingCreated.class, captor.getValue());
        BookingDomainEvent.BookingCreated created = (BookingDomainEvent.BookingCreated) captor.getValue();
        assertEquals("u@example.com", created.userEmail());
        assertEquals(0, BigDecimal.TEN.compareTo(created.totalAmount()));
        assertEquals(1, created.seatIds().size());
    }

    @Test
    void confirmBooking_publishesBookingConfirmedEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class), publisher);

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("u@example.com")
                .confirmationNumber("INN-X").status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.confirmBooking(id);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        assertInstanceOf(BookingDomainEvent.BookingConfirmed.class, captor.getValue());
    }

    @Test
    void confirmBooking_eventCarriesWhatTheAvailabilityDecrementNeeds_andReplayPublishesNothing() {
        // The event-service availableTickets decrement runs after commit from
        // EventAvailabilityConsumeListener, driven ONLY by this event — so the
        // event must carry the event id + ticket count, and the idempotent
        // replay must publish nothing (or a payment-service retry would
        // decrement twice).
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class), publisher);

        UUID id = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).eventId(eventId).userEmail("u@example.com")
                .confirmationNumber("INN-X").status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.TEN)
                .items(new ArrayList<>(List.of(new BookingItem(), new BookingItem(), new BookingItem())))
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.confirmBooking(id);
        service.confirmBooking(id); // replay — now CONFIRMED

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture()); // exactly once
        BookingDomainEvent.BookingConfirmed confirmed =
                (BookingDomainEvent.BookingConfirmed) captor.getValue();
        assertEquals(eventId, confirmed.eventId());
        assertEquals(3, confirmed.ticketCount());
    }

    @Test
    void createBooking_setsExpiresAtToHoldWindowFromNow() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(new BigDecimal("10.00"));
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        // Fence posts must read the same clock the service stamps with
        // (LocalDateTime.now(ZoneOffset.UTC)) — a bare now() here would sit
        // hours off the returned expiresAt on any non-UTC dev machine.
        java.time.LocalDateTime before = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);
        java.time.LocalDateTime after = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);

        // Default holdTtlMinutes is 5 → expiresAt is roughly 5 min from now.
        assertNotNull(resp.getExpiresAt());
        assertTrue(resp.getExpiresAt().isAfter(before.plusMinutes(4).plusSeconds(50)));
        assertTrue(resp.getExpiresAt().isBefore(after.plusMinutes(5).plusSeconds(10)));
        assertEquals(Booking.BookingStatus.PENDING, resp.getStatus());

        // The Booking entity persisted to the repo also carries it.
        ArgumentCaptor<Booking> captor = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(captor.capture());
        assertNotNull(captor.getValue().getExpiresAt());
    }

    @Test
    void confirmBooking_clearsExpiresAtOnceBookingIsPaid() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("u@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN)
                .expiresAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(3))
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        BookingResponseDTO resp = service.confirmBooking(id);

        assertEquals(Booking.BookingStatus.CONFIRMED, resp.getStatus());
        assertNull(resp.getExpiresAt(), "expiresAt should be null on a paid booking");
        assertNull(booking.getExpiresAt());
    }

    @Test
    void confirmBooking_honoursALapsedHoldTheSweepHasNotCancelled() {
        // Was confirmBooking_rejectsWhenHoldHasAlreadyExpired: a payment that
        // landed a second after expiresAt was refused while the hold's tickets
        // were still claimed, leaving the customer charged with no ticket. The
        // tickets stay claimed until the sweep commits its cancellation, and
        // the sweep takes the same row lock, so honouring the hold cannot
        // oversell. Only a hold the sweep has CANCELLED is refused (below).
        BookingRepository bookingRepo = mock(BookingRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class), publisher);

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("u@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN)
                .expiresAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusSeconds(1)) // already past on the UTC clock confirmBooking reads
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        BookingResponseDTO resp = service.confirmBooking(id);

        assertEquals(Booking.BookingStatus.CONFIRMED, resp.getStatus());
        assertNull(booking.getExpiresAt());
        verify(bookingRepo).save(booking);
        verify(publisher).publishEvent(any(BookingDomainEvent.BookingConfirmed.class));
    }

    @Test
    void confirmBooking_aCancellationWithNoRecordedReason_isStillRefused() {
        // Since H2 a hold the sweep cancelled (reason EXPIRED) is resurrected
        // while its stock remains; a CANCELLED row with no reason (cancelled
        // before V25) never is, and seat-service is not even asked.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seatClient = mock(SeatServiceClient.class);
        BookingService service = newService(bookingRepo, mock(BookingItemRepository.class), seatClient);

        UUID id = UUID.randomUUID();
        Booking preV25 = Booking.builder().id(id).userEmail("u@example.com")
                .status(Booking.BookingStatus.CANCELLED).totalAmount(BigDecimal.TEN)
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(preV25));

        com.innbucks.bookingservice.exception.BookingConflictException ex = assertThrows(
                com.innbucks.bookingservice.exception.BookingConflictException.class,
                () -> service.confirmBooking(id));
        assertEquals("Only pending bookings can be confirmed — this one isn't in that state.", ex.getMessage());
        verify(bookingRepo, never()).save(any());
        verifyNoInteractions(seatClient);
    }

    @Test
    void confirmAndCancel_readTheBookingUnderItsRowLock_neverThroughTheUnlockableFetchJoin() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        UUID confirmId = UUID.randomUUID();
        UUID cancelId = UUID.randomUUID();
        when(bookingRepo.lockById(confirmId)).thenReturn(Optional.of(Booking.builder().id(confirmId)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build()));
        when(bookingRepo.lockById(cancelId)).thenReturn(Optional.of(Booking.builder().id(cancelId)
                .phoneNumber(OWNER_PHONE).status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.TEN).build()));

        service.confirmBooking(confirmId);
        service.cancelBooking(cancelId, OWNER, false);

        verify(bookingRepo).lockById(confirmId);
        verify(bookingRepo).lockById(cancelId);
        verify(bookingRepo, never()).findByIdWithItems(any());
    }

    @Test
    void extendHold_rejectsPastHoldUntil_defenceInDepth() {
        // Bean validation's @Future fires only on the @Valid-bound controller
        // call. An S2S caller (today: payment-service) that passes a past
        // timestamp must be rejected at the service layer too — otherwise the
        // hold would silently shrink, expiring the booking right after the
        // customer started paying.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("u@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN)
                .expiresAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(3))
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.extendHold(id, java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1)));
        assertTrue(ex.getMessage().contains("holdUntil must be in the future"),
                "actual: " + ex.getMessage());
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void confirmBooking_rejectsNegativeCashAmount_defenceInDepth() {
        // Bean validation's @DecimalMin(0) fires only on the @Valid-bound
        // controller call. The split-math reconstruction in applyLoyalty checks
        // the SUM but not individual field signs — a negative cash + an
        // offsetting positive points would still add up to totalAmount.
        // Reject negatives at the service entry instead.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        ConfirmBookingRequestDTO req = ConfirmBookingRequestDTO.builder()
                .cashAmount(new BigDecimal("-1.00"))
                .build();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.confirmBooking(UUID.randomUUID(), req));
        assertTrue(ex.getMessage().contains("cashAmount must be >= 0"),
                "actual: " + ex.getMessage());
        verify(bookingRepo, never()).lockById(any(UUID.class));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void confirmBooking_rejectsNegativePointsToUse_defenceInDepth() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        ConfirmBookingRequestDTO req = ConfirmBookingRequestDTO.builder()
                .pointsToUse(new BigDecimal("-100"))
                .build();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.confirmBooking(UUID.randomUUID(), req));
        assertTrue(ex.getMessage().contains("pointsToUse must be >= 0"),
                "actual: " + ex.getMessage());
        verify(bookingRepo, never()).lockById(any(UUID.class));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void confirmBooking_rejectsPayingWithPoints_loyaltyDecoupled() {
        // Booking is decoupled from loyalty: a ticket can't be paid for with
        // points (and never earns points). A confirm that tries to burn points is
        // rejected so we don't hand out a ticket for points that were never
        // redeemed. The booking stays PENDING — nothing is saved.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).userEmail("u@example.com")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN)
                .expiresAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(5))
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        ConfirmBookingRequestDTO req = ConfirmBookingRequestDTO.builder()
                .pointsToUse(new BigDecimal("100"))
                .build();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.confirmBooking(id, req));
        assertTrue(ex.getMessage().contains("Paying for tickets with loyalty points isn't available"),
                "actual: " + ex.getMessage());
        assertEquals(Booking.BookingStatus.PENDING, booking.getStatus());
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void cancelBooking_clearsExpiresAtSoExpirationSchedulerSkipsIt() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).phoneNumber(OWNER_PHONE)
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN)
                .expiresAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(3))
                .build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.cancelBooking(id, OWNER, false);

        assertEquals(Booking.BookingStatus.CANCELLED, booking.getStatus());
        assertNull(booking.getExpiresAt());
    }

    @Test
    void createBooking_stampsPhoneNumberFromJwtOntoBookingAndResponse() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        RequestFixture fx = request(BigDecimal.TEN);
        BookingService service = newService(bookingRepo, itemRepo, stubClient(fx));

        BookingResponseDTO resp = service.createBooking(
                "u@example.com", "+254700000000", fx.request);

        assertEquals("+254700000000", resp.getPhoneNumber(),
                "phoneNumber from JWT should land on the response");
        ArgumentCaptor<Booking> captor = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(captor.capture());
        assertEquals("+254700000000", captor.getValue().getPhoneNumber(),
                "phoneNumber should be stored on the Booking entity");
    }

    @Test
    void createBooking_handlesMissingPhoneNumberClaimGracefully() {
        // System users / older JWTs don't carry the claim — booking still works.
        RequestFixture fx = request(BigDecimal.TEN);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        assertNull(resp.getPhoneNumber());
        assertEquals(Booking.BookingStatus.PENDING, resp.getStatus());
    }

    @Test
    void getByPhoneNumber_returnsAllMatchingBookingsMostRecentFirst() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        Booking older = Booking.builder().id(UUID.randomUUID()).userEmail("u@example.com")
                .phoneNumber("+254700000000").confirmationNumber("INN-1")
                .status(Booking.BookingStatus.CONFIRMED).totalAmount(BigDecimal.TEN).build();
        Booking newer = Booking.builder().id(UUID.randomUUID()).userEmail("u@example.com")
                .phoneNumber("+254700000000").confirmationNumber("INN-2")
                .status(Booking.BookingStatus.PENDING).totalAmount(BigDecimal.TEN).build();
        // Repository orders most-recent-first by contract; assert that order
        // surfaces unchanged.
        when(bookingRepo.findByPhoneNumberOrderByCreatedAtDesc("+254700000000"))
                .thenReturn(List.of(newer, older));

        List<BookingResponseDTO> result = service.getByPhoneNumber("+254700000000");

        assertEquals(2, result.size());
        assertEquals("INN-2", result.get(0).getConfirmationNumber());
        assertEquals("INN-1", result.get(1).getConfirmationNumber());
        assertEquals("+254700000000", result.get(0).getPhoneNumber());
    }

    @Test
    void getByPhoneNumber_returnsEmptyListWhenNoMatch() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByPhoneNumberOrderByCreatedAtDesc("+999"))
                .thenReturn(List.of());

        List<BookingResponseDTO> result = service.getByPhoneNumber("+999");

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    // ---- getByConfirmationNumber owner-scoping (OWASP A01 / BOLA) ----
    // The endpoint used to be public; it now requires auth and scopes to the
    // caller. A CUSTOMER who doesn't own the booking must get a 404
    // (NotFoundException) — not a 403 — so a non-owner can't confirm that a
    // given (low-entropy) confirmation number exists. Admins bypass the check.

    private static Booking confirmedBooking(String email, String phone) {
        Booking booking = Booking.builder()
                .id(UUID.randomUUID())
                .userEmail(email)
                .phoneNumber(phone)
                .confirmationNumber("INN-20260502-AB12CD")
                .status(Booking.BookingStatus.CONFIRMED)
                .totalAmount(new BigDecimal("100.00"))
                .build();
        booking.setItems(List.of(BookingItem.builder()
                .seatId(UUID.randomUUID())
                .categoryId(UUID.randomUUID())
                .categoryName("VIP")
                .rowLabel("GA")
                .seatNumber(1)
                .priceAtBooking(new BigDecimal("100.00"))
                .ticketNumber("20260502-12345A")
                .build()));
        return booking;
    }

    @Test
    void getByConfirmationNumber_owner_returnsFullBookingWithQr() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBooking("alice@example.com", "+263782606983")));

        BookingResponseDTO dto = service.getByConfirmationNumber("INN-20260502-AB12CD", OWNER, false, null);

        assertEquals("INN-20260502-AB12CD", dto.getConfirmationNumber());
        assertEquals(1, dto.getItems().size());
        assertTrue(dto.getItems().get(0).getQrCode().startsWith("data:image/png;base64,"),
                "owner receives the full DTO including the scannable ticket QR");
    }

    @Test
    void getByConfirmationNumber_owner_returnsABookingMadeWithNoEmail() {
        // Bought as a guest, with no email on the booking: the number it was
        // bought on is the caller's.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBooking(null, "+263782606983")));

        BookingResponseDTO dto = service.getByConfirmationNumber("INN-20260502-AB12CD", OWNER, false, null);

        assertEquals("INN-20260502-AB12CD", dto.getConfirmationNumber());
    }

    @Test
    void getByConfirmationNumber_nonOwnerCustomer_throwsNotFound_notForbidden() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBooking("alice@example.com", "+263782606983")));

        // Another phone -> not the owner. 404, so the caller can't even tell
        // the confirmation number is real.
        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getByConfirmationNumber("INN-20260502-AB12CD", SOMEONE_ELSE, false, null));
    }

    @Test
    void getByConfirmationNumber_admin_bypassesOwnership() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBooking("alice@example.com", "+263782606983")));

        // Staff own nothing here (a password session), but isAdmin=true wins.
        BookingResponseDTO dto = service.getByConfirmationNumber(
                "INN-20260502-AB12CD", Buyer.NOBODY, true, null);

        assertEquals("INN-20260502-AB12CD", dto.getConfirmationNumber());
    }

    // ---- organizer scope: an EVENT_ORGANIZER reads only their own events ----

    private static final UUID ORGANIZER = UUID.fromString("0b9e6d3c-5a4f-4e21-9c8b-7a6f5e4d3c2b");

    private static Booking confirmedBookingOwnedBy(UUID tenantUserUuid) {
        Booking booking = confirmedBooking("alice@example.com", "+263782606983");
        booking.setTenantUserUuid(tenantUserUuid);
        return booking;
    }

    @Test
    void getByConfirmationNumber_organizerOfTheBookingsEvent_getsIt() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBookingOwnedBy(ORGANIZER)));

        BookingResponseDTO dto = service.getByConfirmationNumber(
                "INN-20260502-AB12CD", Buyer.NOBODY, false, ORGANIZER);

        assertEquals("INN-20260502-AB12CD", dto.getConfirmationNumber());
    }

    @Test
    void getByConfirmationNumber_organizerOfAnotherEvent_throwsNotFound() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBookingOwnedBy(UUID.randomUUID())));

        // The same 404 a non-owner customer gets: no "exists, not yours" answer.
        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getByConfirmationNumber(
                        "INN-20260502-AB12CD", Buyer.NOBODY, false, ORGANIZER));
    }

    @Test
    void getByConfirmationNumber_organizer_bookingWithNoOwnerStamp_throwsNotFound() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-20260502-AB12CD"))
                .thenReturn(Optional.of(confirmedBookingOwnedBy(null)));

        // A row with no tenantUserUuid belongs to nobody: fails closed.
        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getByConfirmationNumber(
                        "INN-20260502-AB12CD", Buyer.NOBODY, false, ORGANIZER));
    }

    @Test
    void getActiveByPhoneNumberForOrganizer_queriesByOwner_andKeepsConfirmedOnly() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        Booking confirmed = confirmedBookingOwnedBy(ORGANIZER);
        Booking pending = confirmedBookingOwnedBy(ORGANIZER);
        pending.setStatus(Booking.BookingStatus.PENDING);
        when(bookingRepo.findByPhoneNumberAndTenantUserUuidOrderByCreatedAtDesc("+263782606983", ORGANIZER))
                .thenReturn(List.of(confirmed, pending));

        List<BookingResponseDTO> result = service.getActiveByPhoneNumberForOrganizer("+263782606983", ORGANIZER);

        assertEquals(1, result.size());
        assertEquals(Booking.BookingStatus.CONFIRMED, result.get(0).getStatus());
        verify(bookingRepo, never()).findByPhoneNumberOrderByCreatedAtDesc(any());
    }

    @Test
    void getActiveByPhoneNumberForOrganizer_refusesANullOrganizer() {
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));

        // A null must never widen into the unscoped lookup.
        assertThrows(NullPointerException.class,
                () -> service.getActiveByPhoneNumberForOrganizer("+263782606983", null));
    }

    @Test
    void getByConfirmationNumber_unknownNumber_throwsNotFound() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class));
        when(bookingRepo.findByConfirmationNumberWithItems("INN-UNKNOWN"))
                .thenReturn(Optional.empty());

        assertThrows(com.innbucks.bookingservice.exception.NotFoundException.class,
                () -> service.getByConfirmationNumber("INN-UNKNOWN", OWNER, false, null));
    }

    @Test
    void createBooking_attachesPerSeatQrCodeToEachItem() {
        RequestFixture fx = request(BigDecimal.TEN, BigDecimal.TEN);
        BookingService service = newService(mock(BookingRepository.class),
                mock(BookingItemRepository.class), stubClient(fx));

        BookingResponseDTO resp = service.createBooking("u@example.com", null, fx.request);

        assertEquals(2, resp.getItems().size());
        for (var item : resp.getItems()) {
            assertNotNull(item.getQrCode(), "every item should have a QR code");
            assertTrue(item.getQrCode().startsWith("data:image/png;base64,"),
                    "QR should be a base64 PNG data URI; got: "
                            + item.getQrCode().substring(0, Math.min(40, item.getQrCode().length())));
        }
        // QR codes should be unique per ticket — they encode unique ticket numbers.
        long uniqueQrs = resp.getItems().stream().map(i -> i.getQrCode()).distinct().count();
        assertEquals(resp.getItems().size(), uniqueQrs, "each ticket gets its own QR");
    }

    @Test
    void getBookingsByCategory_returnsOneRowPerBookingItemFlattened() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, mock(SeatServiceClient.class));

        UUID categoryId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID bookingId1 = UUID.randomUUID();
        UUID bookingId2 = UUID.randomUUID();
        Booking b1 = Booking.builder()
                .id(bookingId1).userEmail("alice@example.com").eventId(eventId)
                .confirmationNumber("INN-1").status(Booking.BookingStatus.CONFIRMED)
                .totalAmount(new BigDecimal("100.00")).build();
        Booking b2 = Booking.builder()
                .id(bookingId2).userEmail("bob@example.com").eventId(eventId)
                .confirmationNumber("INN-2").status(Booking.BookingStatus.CANCELLED)
                .totalAmount(new BigDecimal("50.00")).build();
        BookingItem item1 = BookingItem.builder()
                .booking(b1).seatId(UUID.randomUUID()).categoryId(categoryId)
                .categoryName("VIP").rowLabel("A").seatNumber(1).ticketNumber("20261030-CH2F0-5V7CB")
                .priceAtBooking(new BigDecimal("100.00")).build();
        BookingItem item2 = BookingItem.builder()
                .booking(b2).seatId(UUID.randomUUID()).categoryId(categoryId)
                .categoryName("VIP").rowLabel("A").seatNumber(2).ticketNumber("20261030-K3D8P-5TV1A")
                .priceAtBooking(new BigDecimal("50.00")).build();
        when(itemRepo.findByCategoryIdWithBooking(categoryId)).thenReturn(List.of(item1, item2));

        // Admin path — second arg is the requester's organizerUuid, irrelevant when isAdmin=true.
        List<CategoryBookingDTO> result = service.getBookingsByCategory(categoryId, UUID.randomUUID(), true);

        assertEquals(2, result.size());
        // Booking-level fields surface on every row.
        assertEquals("alice@example.com", result.get(0).getUserEmail());
        assertEquals(Booking.BookingStatus.CONFIRMED, result.get(0).getStatus());
        assertEquals("INN-1", result.get(0).getConfirmationNumber());
        // Seat-level fields surface too.
        // The guest list is read by organizers and staff: masked, always.
        assertEquals("20261030-*****-**7CB", result.get(0).getTicketNumber());
        assertEquals(0, new BigDecimal("100.00").compareTo(result.get(0).getPriceAtBooking()));
        // Cancelled bookings are NOT filtered out — caller decides.
        assertEquals(Booking.BookingStatus.CANCELLED, result.get(1).getStatus());
    }

    @Test
    void getBookingsByCategory_surfacesPurchaserPhoneNumber() {
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(mock(BookingRepository.class), itemRepo, mock(SeatServiceClient.class));
        UUID categoryId = UUID.randomUUID();

        // A guest checkout: no email captured, which is exactly why the report
        // needs the phone number to identify the buyer at all.
        Booking guest = Booking.builder()
                .id(UUID.randomUUID()).eventId(UUID.randomUUID())
                .userEmail(null).phoneNumber("263771234567")
                .confirmationNumber("INN-20260901-3C8849")
                .status(Booking.BookingStatus.CONFIRMED)
                .totalAmount(new BigDecimal("0.50")).build();
        BookingItem item = BookingItem.builder()
                .booking(guest).seatId(UUID.randomUUID()).categoryId(categoryId)
                .categoryName("Standard").rowLabel("GA").seatNumber(1)
                .ticketNumber("20260901-69065M")
                .priceAtBooking(new BigDecimal("0.50")).build();
        when(itemRepo.findByCategoryIdWithBooking(categoryId)).thenReturn(List.of(item));

        List<CategoryBookingDTO> result = service.getBookingsByCategory(categoryId, UUID.randomUUID(), true);

        assertEquals(1, result.size());
        assertEquals("263771234567", result.get(0).getPhoneNumber());
        // Still null-safe: an email-only booking must not break the mapping.
        assertNull(result.get(0).getUserEmail());
    }

    @Test
    void getBookingsByCategory_returnsEmptyListWhenNoneFound() {
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(mock(BookingRepository.class), itemRepo, mock(SeatServiceClient.class));
        UUID categoryId = UUID.randomUUID();
        when(itemRepo.findByCategoryIdWithBooking(categoryId)).thenReturn(List.of());

        List<CategoryBookingDTO> result = service.getBookingsByCategory(categoryId, UUID.randomUUID(), true);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void cancelBooking_publishesBookingCancelledEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newService(bookingRepo,
                mock(BookingItemRepository.class), mock(SeatServiceClient.class), publisher);

        UUID id = UUID.randomUUID();
        Booking booking = Booking.builder().id(id).phoneNumber(OWNER_PHONE)
                .confirmationNumber("INN-X").status(Booking.BookingStatus.PENDING)
                .totalAmount(BigDecimal.TEN).build();
        when(bookingRepo.lockById(id)).thenReturn(Optional.of(booking));

        service.cancelBooking(id, OWNER, false);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        assertInstanceOf(BookingDomainEvent.BookingCancelled.class, captor.getValue());
    }

    // ---- the sales window (event-service V15) --------------------------------

    /** A service whose event-service answers {@code window}; null = the fallback's "could not ask". */
    private BookingService serviceAnswering(BookingRepository bookingRepo, SeatServiceClient seats,
                                            EventSalesWindowDTO window, SimpleMeterRegistry registry) {
        EventServiceClient eventClient = mock(EventServiceClient.class);
        when(eventClient.salesWindow(any(), any())).thenReturn(window == null
                ? ApiResult.<EventSalesWindowDTO>builder().code("503").message("event unavailable").data(null).build()
                : ApiResult.ok("Sales window resolved", window));
        return serviceWith(bookingRepo, seats, OnSaleEvents.providerFor(eventClient), registry);
    }

    private BookingService serviceWith(BookingRepository bookingRepo, SeatServiceClient seats,
                                       org.springframework.beans.factory.ObjectProvider<EventServiceClient> events,
                                       SimpleMeterRegistry registry) {
        BookingService service = new BookingService(bookingRepo, mock(BookingItemRepository.class),
                successfulInventory(), seats, mock(ApplicationEventPublisher.class),
                new QrCodeGenerator(), events, mock(PlatformTransactionManager.class));
        service.setMetrics(new BookingMetrics(registry));
        return service;
    }

    private static EventSalesWindowDTO window(String status) {
        return EventSalesWindowDTO.builder().eventId(UUID.randomUUID()).status(status).build();
    }

    private static double refused(SimpleMeterRegistry registry, String reason) {
        return registry.get(BookingMetrics.EVENT_REFUSED).tag("reason", reason).counter().count();
    }

    /** The refusal, after checking nothing was looked up in seat-service or written. */
    private static ApiProblemException refusedBeforeAnything(BookingService service, RequestFixture fx,
                                                             BookingRepository bookingRepo, SeatServiceClient seats) {
        ApiProblemException ex = assertThrows(ApiProblemException.class,
                () -> service.createBooking(null, "+263770000001", fx.request));
        verifyNoInteractions(seats);
        verify(bookingRepo, never()).save(any());
        return ex;
    }

    @Test
    void createBooking_stampsTheOrganizerFromTheSalesWindow_guestPathToo() {
        // Without tenantUserUuid on the row a CONFIRMED ticket fails the gate
        // scan (WRONG_ORGANIZER) and the booking is missing from every
        // organizer report. The sales window that decided the sale names the
        // organizer, so the old best-effort event lookup is not made at all.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        UUID organizerUuid = UUID.randomUUID();
        EventServiceClient eventClient = OnSaleEvents.client(organizerUuid);
        BookingService service = serviceWith(bookingRepo, stubClient(fx),
                OnSaleEvents.providerFor(eventClient), new SimpleMeterRegistry());

        service.createBooking(null, "+263770000001", fx.request);

        verify(eventClient).salesWindow(eq(fx.eventId), any());
        verify(eventClient, never()).getEventInternal(any(), any());
        ArgumentCaptor<Booking> saved = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(saved.capture());
        assertEquals(organizerUuid, saved.getValue().getTenantUserUuid(),
                "guest booking must carry tenantUserUuid for scan + report scoping");
        assertNull(saved.getValue().getUserEmail());
    }

    @Test
    void createBooking_eventServiceCannotBeAsked_is503TryAgain_withNothingHeld() {
        // It used to proceed with no organizer (an unscannable booking). Now an
        // outage is never read as "on sale": the buyer retries the same request.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ApiProblemException ex = refusedBeforeAnything(serviceAnswering(bookingRepo, seats, null, registry),
                fx, bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, ex.getStatus());
        assertEquals(BookingService.TRY_AGAIN, ex.getErrorCode());
        assertEquals("We couldn't check this event just now. Please try again.", ex.getMessage());
        assertEquals(1.0, refused(registry, "unavailable"));
    }

    @Test
    void createBooking_eventServiceThrowsOrIsNotWired_is503TryAgain() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        EventServiceClient throwing = mock(EventServiceClient.class);
        when(throwing.salesWindow(any(), any())).thenThrow(new RuntimeException("event-service down"));
        ApiProblemException thrown = refusedBeforeAnything(
                serviceWith(bookingRepo, seats, OnSaleEvents.providerFor(throwing), registry),
                fx, bookingRepo, seats);
        ApiProblemException notWired = refusedBeforeAnything(
                serviceWith(bookingRepo, seats, null, registry), fx, bookingRepo, seats);

        assertEquals(BookingService.TRY_AGAIN, thrown.getErrorCode());
        assertEquals(BookingService.TRY_AGAIN, notWired.getErrorCode());
        assertEquals(2.0, refused(registry, "unavailable"));
    }

    @Test
    void createBooking_beforeSalesOpen_is409_namingTheMarketTime() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        RequestFixture fx = request(new BigDecimal("20.00"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LocalDateTime opensUtc = LocalDateTime.of(2026, 11, 14, 8, 0);
        EventSalesWindowDTO notYet = window(EventSalesWindowDTO.NOT_YET_ON_SALE);
        notYet.setSalesStartDateTime(opensUtc);
        BookingService service = serviceAnswering(bookingRepo, seats, notYet, registry);
        service.setMarketTimeZone(new com.innbucks.bookingservice.config.MarketTimeZone("ZW"));

        ApiProblemException ex = refusedBeforeAnything(service, fx, bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatus());
        assertEquals(BookingService.SALES_NOT_STARTED, ex.getErrorCode());
        // 08:00 UTC is 10:00 in Harare.
        assertEquals("Tickets for this event go on sale on 14 Nov 2026 at 10:00.", ex.getMessage());
        assertEquals(opensUtc, ex.getExtra().get("salesStartDateTime"));
        assertEquals(1.0, refused(registry, "not_started"));
    }

    @Test
    void salesNotStartedMessage_withoutAMarketZone_saysUtc_andWithoutATime_saysNotOnSale() {
        BookingService service = serviceWith(mock(BookingRepository.class), mock(SeatServiceClient.class),
                OnSaleEvents.provider(), new SimpleMeterRegistry());

        assertEquals("Tickets for this event go on sale on 14 Nov 2026 at 08:00 UTC.",
                service.salesNotStartedMessage(LocalDateTime.of(2026, 11, 14, 8, 0)));
        assertEquals("Tickets for this event are not on sale.", service.salesNotStartedMessage(null));
    }

    @Test
    void createBooking_afterTheEventEnded_is409EventEnded() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ApiProblemException ex = refusedBeforeAnything(
                serviceAnswering(bookingRepo, seats, window(EventSalesWindowDTO.ENDED), registry),
                request(new BigDecimal("20.00")), bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatus());
        assertEquals(BookingService.EVENT_ENDED, ex.getErrorCode());
        assertEquals("This event has ended, so tickets are no longer on sale.", ex.getMessage());
        assertTrue(ex.getExtra().isEmpty());
        assertEquals(1.0, refused(registry, "ended"));
    }

    @Test
    void createBooking_afterTheSalesEnd_is409SalesClosed_namingWhenTheyClosed() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LocalDateTime closedUtc = LocalDateTime.of(2026, 12, 5, 16, 0);
        EventSalesWindowDTO closed = window(EventSalesWindowDTO.SALES_CLOSED);
        closed.setSalesEndDateTime(closedUtc);

        ApiProblemException ex = refusedBeforeAnything(serviceAnswering(bookingRepo, seats, closed, registry),
                request(new BigDecimal("20.00")), bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatus());
        assertEquals(BookingService.SALES_CLOSED, ex.getErrorCode());
        assertEquals("Ticket sales for this event have closed.", ex.getMessage());
        assertEquals(closedUtc, ex.getExtra().get("salesEndDateTime"));
        assertEquals(1.0, refused(registry, "sales_closed"));
    }

    @Test
    void createBooking_whileSalesArePaused_is409SalesPaused() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ApiProblemException ex = refusedBeforeAnything(
                serviceAnswering(bookingRepo, seats, window(EventSalesWindowDTO.SALES_PAUSED), registry),
                request(new BigDecimal("20.00")), bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatus());
        assertEquals(BookingService.SALES_PAUSED, ex.getErrorCode());
        assertEquals("Ticket sales for this event are paused. Please check back soon.", ex.getMessage());
        assertEquals(1.0, refused(registry, "sales_paused"));
    }

    @Test
    void createBooking_draftRejectedOrUnknownEvent_isTheSame404() {
        // A draft's existence must not leak: unpublished and unknown read alike.
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        for (String status : List.of(EventSalesWindowDTO.NOT_PUBLISHED, EventSalesWindowDTO.NOT_FOUND)) {
            BookingRepository bookingRepo = mock(BookingRepository.class);
            SeatServiceClient seats = mock(SeatServiceClient.class);

            ApiProblemException ex = refusedBeforeAnything(
                    serviceAnswering(bookingRepo, seats, window(status), registry),
                    request(new BigDecimal("20.00")), bookingRepo, seats);

            assertEquals(org.springframework.http.HttpStatus.NOT_FOUND, ex.getStatus(), status);
            assertEquals(BookingService.EVENT_NOT_FOUND, ex.getErrorCode(), status);
            assertEquals("Event not found", ex.getMessage(), status);
        }
        assertEquals(2.0, refused(registry, "not_found"));
    }

    @Test
    void createBooking_aStatusThisBuildDoesNotKnow_isRefused_neverSold() {
        // Fails closed against a newer event-service adding a status.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        SeatServiceClient seats = mock(SeatServiceClient.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ApiProblemException ex = refusedBeforeAnything(
                serviceAnswering(bookingRepo, seats, window("PAUSED"), registry),
                request(new BigDecimal("20.00")), bookingRepo, seats);

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatus());
        assertEquals(BookingService.EVENT_NOT_ON_SALE, ex.getErrorCode());
        assertEquals(1.0, refused(registry, "not_on_sale"));
    }

    // ---- reverseConfirmedBooking (audit #3 — saga compensation) ----

    /** Build a BookingService with a stubbed EventServiceClient so the release path is reachable. */
    @SuppressWarnings("unchecked")
    private BookingService newServiceWithEventClient(BookingRepository bookingRepo,
                                                     ApplicationEventPublisher publisher,
                                                     EventServiceClient eventClient) {
        org.springframework.beans.factory.ObjectProvider<EventServiceClient> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(eventClient);
        return new BookingService(bookingRepo, mock(BookingItemRepository.class),
                successfulInventory(), mock(SeatServiceClient.class), publisher,
                new QrCodeGenerator(), provider,
                mock(PlatformTransactionManager.class));
    }

    private static AvailabilityResponseDTO availabilityResponse(int remaining) {
        AvailabilityResponseDTO dto = new AvailabilityResponseDTO();
        dto.setAvailableTickets(remaining);
        return dto;
    }

    private static Booking confirmedBookingWith(int itemCount) {
        Booking b = Booking.builder()
                .id(UUID.randomUUID())
                .userEmail("alice@example.com")
                .eventId(UUID.randomUUID())
                .status(Booking.BookingStatus.CONFIRMED)
                .totalAmount(BigDecimal.TEN)
                .availabilityReleased(false)
                .items(new ArrayList<>())
                .build();
        for (int i = 0; i < itemCount; i++) {
            b.getItems().add(BookingItem.builder()
                    .seatId(UUID.randomUUID())
                    .categoryId(UUID.randomUUID()) // StockLedger.release groups by category
                    .build());
        }
        return b;
    }

    @Test
    void reverseBooking_restoresAvailability_flipsToCancelled_andSetsReleasedFlag() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        EventServiceClient eventClient = mock(EventServiceClient.class);
        // event-service responds with a populated payload — release succeeded.
        when(eventClient.releaseAvailability(any(), eq(3), any())).thenReturn(
                ApiResult.ok("Availability released", availabilityResponse(50)));

        BookingService service = newServiceWithEventClient(bookingRepo, publisher, eventClient);
        Booking booking = confirmedBookingWith(3); // 3 items → release 3
        when(bookingRepo.findByIdWithItems(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepo.lockById(booking.getId())).thenReturn(Optional.of(booking));

        service.reverseConfirmedBooking(booking.getId(), "admin@example.com");

        verify(eventClient).releaseAvailability(eq(booking.getEventId()), eq(3), any());
        assertTrue(booking.isAvailabilityReleased(), "availability_released must be set after success");
        assertEquals(Booking.BookingStatus.CANCELLED, booking.getStatus());
        verify(bookingRepo).save(booking);

        ArgumentCaptor<Object> evCaptor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(evCaptor.capture());
        assertInstanceOf(BookingDomainEvent.BookingCancelled.class, evCaptor.getValue());
    }

    @Test
    void reverseBooking_isIdempotent_whenAvailabilityAlreadyReleased() {
        // Partial-failure state from a previous attempt: release succeeded but the
        // local CANCELLED save failed. Retry must skip the release call to avoid
        // double-credit, but must still complete the status flip.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        EventServiceClient eventClient = mock(EventServiceClient.class);
        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), eventClient);

        Booking booking = confirmedBookingWith(2);
        booking.setAvailabilityReleased(true); // <- already released, but status still CONFIRMED
        when(bookingRepo.findByIdWithItems(booking.getId())).thenReturn(Optional.of(booking));
        when(bookingRepo.lockById(booking.getId())).thenReturn(Optional.of(booking));

        service.reverseConfirmedBooking(booking.getId(), "admin@example.com");

        verifyNoInteractions(eventClient); // critical: no second release
        assertEquals(Booking.BookingStatus.CANCELLED, booking.getStatus());
        verify(bookingRepo).save(booking);
    }

    @Test
    void reverseBooking_failsAndLeavesBookingConfirmed_whenReleaseHttpFails() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        EventServiceClient eventClient = mock(EventServiceClient.class);
        when(eventClient.releaseAvailability(any(), anyInt(), any()))
                .thenThrow(new RuntimeException("event-service down"));

        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), eventClient);
        Booking booking = confirmedBookingWith(2);
        when(bookingRepo.findByIdWithItems(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(RuntimeException.class,
                () -> service.reverseConfirmedBooking(booking.getId(), "admin@example.com"));

        // No partial state: still CONFIRMED, flag still false → admin can retry safely.
        assertEquals(Booking.BookingStatus.CONFIRMED, booking.getStatus());
        assertFalse(booking.isAvailabilityReleased());
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void reverseBooking_failsWhenFallbackReturnsNullPayload() {
        // EventServiceClientFallback returns an ApiResult whose data is null when
        // the circuit is open. Treat that as a release failure — don't flip the
        // idempotency flag, don't mark CANCELLED.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        EventServiceClient eventClient = mock(EventServiceClient.class);
        when(eventClient.releaseAvailability(any(), anyInt(), any())).thenReturn(
                ApiResult.<AvailabilityResponseDTO>builder()
                        .code("503").message("event unavailable").data(null).build());

        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), eventClient);
        Booking booking = confirmedBookingWith(2);
        when(bookingRepo.findByIdWithItems(booking.getId())).thenReturn(Optional.of(booking));

        assertThrows(RuntimeException.class,
                () -> service.reverseConfirmedBooking(booking.getId(), "admin@example.com"));

        assertEquals(Booking.BookingStatus.CONFIRMED, booking.getStatus());
        assertFalse(booking.isAvailabilityReleased());
    }

    @Test
    void reverseBooking_rejectsPendingBooking() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), mock(EventServiceClient.class));

        Booking pending = confirmedBookingWith(1);
        pending.setStatus(Booking.BookingStatus.PENDING);
        when(bookingRepo.findByIdWithItems(pending.getId())).thenReturn(Optional.of(pending));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.reverseConfirmedBooking(pending.getId(), "admin@example.com"));
        assertTrue(ex.getMessage().contains("CONFIRMED"));
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void reverseBooking_rejectsCancelledBooking() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), mock(EventServiceClient.class));

        Booking cancelled = confirmedBookingWith(1);
        cancelled.setStatus(Booking.BookingStatus.CANCELLED);
        when(bookingRepo.findByIdWithItems(cancelled.getId())).thenReturn(Optional.of(cancelled));

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.reverseConfirmedBooking(cancelled.getId(), "admin@example.com"));
        assertTrue(ex.getMessage().contains("CONFIRMED"));
    }

    @Test
    void reverseBooking_rejectsMissingBooking() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        when(bookingRepo.findByIdWithItems(any())).thenReturn(Optional.empty());
        BookingService service = newServiceWithEventClient(bookingRepo,
                mock(ApplicationEventPublisher.class), mock(EventServiceClient.class));

        assertThrows(RuntimeException.class,
                () -> service.reverseConfirmedBooking(UUID.randomUUID(), "admin@example.com"));
    }

    @Test
    void getActiveItemCountsByEvents_excludesCancelled_butIncludesPendingAndConfirmed() {
        // event-service's availableTickets safety net is driven by this query.
        // It MUST count PENDING + CONFIRMED (anything not CANCELLED) so the
        // public event card stays in sync with seat-service's per-category
        // counter — which drops the instant a booking goes PENDING (the seat
        // is LOCKED at that moment). Pinned by passing CANCELLED as the
        // EXCLUDED status, not CONFIRMED as the included one.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, mock(SeatServiceClient.class));

        UUID eventId = UUID.randomUUID();
        BookingItemRepository.EventActiveItemCount row = mock(BookingItemRepository.EventActiveItemCount.class);
        when(row.getEventId()).thenReturn(eventId);
        when(row.getCount()).thenReturn(3L);
        when(itemRepo.countActiveItemsByEventIds(eq(List.of(eventId)), eq(Booking.BookingStatus.CANCELLED)))
                .thenReturn(List.of(row));

        var result = service.getActiveItemCountsByEvents(List.of(eventId));
        assertEquals(1, result.size());
        assertEquals(eventId, result.get(0).getEventId());
        assertEquals(3L, result.get(0).getCount());

        // Belt-and-braces: prove the WRONG arg shape (filtering only CONFIRMED
        // in) isn't being passed. A drift back to b.status = CONFIRMED would
        // call the repository with the CONFIRMED status as the parameter, and
        // this verifies the CANCELLED status was used instead.
        verify(itemRepo).countActiveItemsByEventIds(eq(List.of(eventId)), eq(Booking.BookingStatus.CANCELLED));
        verify(itemRepo, never()).countActiveItemsByEventIds(any(), eq(Booking.BookingStatus.CONFIRMED));
        verify(itemRepo, never()).countActiveItemsByEventIds(any(), eq(Booking.BookingStatus.PENDING));
    }

    @Test
    void getActiveItemCountsByEvents_emptyOrNullInput_shortCircuits_noRepoCall() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, mock(SeatServiceClient.class));

        assertTrue(service.getActiveItemCountsByEvents(List.of()).isEmpty());
        assertTrue(service.getActiveItemCountsByEvents(null).isEmpty());
        verify(itemRepo, never()).countActiveItemsByEventIds(any(), any());
    }

    @Test
    void getActiveItemCountsByCategories_excludesCancelled_butIncludesPendingAndConfirmed() {
        // seat-service's live per-category availableSeats is driven by this query.
        // Like the event-level sibling it MUST count PENDING + CONFIRMED (anything
        // not CANCELLED) so a category's "tickets left" and the event card stay in
        // lock-step the moment a customer starts checkout.
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, mock(SeatServiceClient.class));
        UUID categoryId = UUID.randomUUID();

        BookingItemRepository.CategoryActiveItemCount row =
                mock(BookingItemRepository.CategoryActiveItemCount.class);
        when(row.getCategoryId()).thenReturn(categoryId);
        when(row.getCount()).thenReturn(37L);
        when(itemRepo.countActiveItemsByCategoryIds(eq(List.of(categoryId)), eq(Booking.BookingStatus.CANCELLED)))
                .thenReturn(List.of(row));

        var result = service.getActiveItemCountsByCategories(List.of(categoryId));
        assertEquals(1, result.size());
        assertEquals(categoryId, result.get(0).getCategoryId());
        assertEquals(37L, result.get(0).getCount());

        // Guards the same status-parameter drift the event-level test guards.
        verify(itemRepo).countActiveItemsByCategoryIds(eq(List.of(categoryId)), eq(Booking.BookingStatus.CANCELLED));
        verify(itemRepo, never()).countActiveItemsByCategoryIds(any(), eq(Booking.BookingStatus.CONFIRMED));
        verify(itemRepo, never()).countActiveItemsByCategoryIds(any(), eq(Booking.BookingStatus.PENDING));
    }

    @Test
    void getActiveItemCountsByCategories_emptyOrNullInput_shortCircuits_noRepoCall() {
        BookingRepository bookingRepo = mock(BookingRepository.class);
        BookingItemRepository itemRepo = mock(BookingItemRepository.class);
        BookingService service = newService(bookingRepo, itemRepo, mock(SeatServiceClient.class));

        assertTrue(service.getActiveItemCountsByCategories(List.of()).isEmpty());
        assertTrue(service.getActiveItemCountsByCategories(null).isEmpty());
        verify(itemRepo, never()).countActiveItemsByCategoryIds(any(), any());
    }
}
