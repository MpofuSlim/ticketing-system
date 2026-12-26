package com.innbucks.bookingservice.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.answers.BookingAnswersCipher;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.Booking.BookingStatus;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.innbucks.common.ticket.TicketNumbers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * An event's guest list over HTTP, against Postgres: whole and in order
 * however long it is, a page at a time, searched, as a file and counted per
 * ticket type; always its own organizer's, and never with a whole ticket
 * number. The event has more tickets than are read at once.
 */
class GuestListPostgresIT extends BookingStockPostgresTestBase {

    private static final int BOOKINGS = 230;
    private static final LocalDateTime FIRST = LocalDateTime.of(2026, 10, 1, 8, 0);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private BookingAnswersCipher answersCipher;

    private final BookingReferences references = new BookingReferences();
    private final UUID organizer = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final UUID otherOrganizer = UUID.randomUUID();
    private final UUID otherEvent = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID otherType = UUID.randomUUID();
    private final UUID size = UUID.randomUUID();
    private final UUID meal = UUID.randomUUID();

    /** The event's tickets, oldest booking first. */
    private List<BookingItem> tickets;
    private Map<UUID, Integer> places;
    private BookingItem elsewhere;

    @BeforeEach
    void setUp() {
        ownedBy(eventId, organizer);
        ownedBy(otherEvent, otherOrganizer);
        record Made(Booking booking, LocalDateTime at) {
        }
        List<Made> made = new ArrayList<>();
        for (int i = 0; i < BOOKINGS; i++) {
            // Two at a time share a moment, and a page or a block ends inside a booking.
            made.add(new Made(booking(i, eventId, List.of(vip, general, general)), FIRST.plusMinutes(i / 2)));
        }
        Booking other = booking(0, otherEvent, List.of(otherType));
        elsewhere = other.getItems().get(0);
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            made.forEach(m -> bookingRepository.save(m.booking()));
            bookingRepository.save(other);
        });
        // The entity stamps its own created_at.
        jdbc.batchUpdate("UPDATE bookings SET created_at = ? WHERE id = ?",
                made.stream().map(m -> new Object[] {m.at(), m.booking().getId()}).toList());
        // Postgres orders uuids as their text reads, Java as two signed numbers.
        tickets = made.stream().sorted(Comparator.comparing(Made::at).thenComparing(m -> m.booking().getId().toString()))
                .flatMap(m -> m.booking().getItems().stream()).toList();
        places = IntStream.range(0, tickets.size()).boxed()
                .collect(Collectors.toMap(i -> tickets.get(i).getId(), Function.identity()));
        assertThat(tickets).hasSizeGreaterThan(GuestListService.BLOCK);
    }

    private void ownedBy(UUID event, UUID owner) {
        when(eventServiceClient.getEventInternal(eq(event), any())).thenReturn(ApiResult.ok("ok",
                EventLookupDTO.builder().eventId(event).tenantUserUuid(owner).build()));
    }

    private Booking booking(int i, UUID event, List<UUID> types) {
        BookingStatus status = List.of(BookingStatus.CONFIRMED, BookingStatus.PENDING, BookingStatus.CONFIRMED,
                BookingStatus.CANCELLED).get(i % 4);
        String currency = List.of("", "USD", "ZWG").get(i % 3);
        Booking booking = Booking.builder()
                .eventId(event).status(status).customerName("Guest " + i).phoneNumber("+26377100%04d".formatted(i))
                .confirmationNumber(confirmationNumber())
                .totalAmount(new BigDecimal("30.00"))
                .currency(currency.isEmpty() ? null : currency)
                .zwgPricing("ZWG".equals(currency) ? "OWN_PRICES" : null)
                .build();
        booking.setItems(new ArrayList<>());
        for (int place = 1; place <= types.size(); place++) {
            // The last ticket of every fifth booking is an infant's, on a lap.
            boolean infant = place == 3 && i % 5 == 0;
            booking.getItems().add(BookingItem.builder().booking(booking).seatId(UUID.randomUUID())
                    .categoryId(types.get(place - 1)).categoryName(types.get(place - 1).equals(vip) ? "VIP" : "General")
                    .rowLabel("GA").seatNumber(place).isActive(status != BookingStatus.CANCELLED)
                    .ticketNumber(references.nextTicketNumber())
                    .placeTaken(!infant).fareType(infant ? "INFANT" : null).fareName(infant ? "Infant on a lap" : null)
                    .priceAtBooking(infant ? BigDecimal.ZERO : new BigDecimal("%d.%02d".formatted(10 + place, i % 100)))
                    .answersCiphertext(answers(i, place))
                    .build());
        }
        return booking;
    }

    /** In letters no ticket number has and no digits, so that a search for either never finds one by chance. */
    private static String confirmationNumber() {
        return "INN-" + ThreadLocalRandom.current().ints(20, 0, 4).mapToObj(i -> "ILOU".substring(i, i + 1))
                .collect(Collectors.joining());
    }

    /** The organizer renamed the first question half way, and asked the second from then on. */
    private String answers(int i, int place) {
        if (place != 1) {
            return null;
        }
        String first = "{\"questionId\":\"%s\",\"label\":\"%s\",\"type\":\"CHOICE\",\"value\":\"%s\"}".formatted(size,
                i < BOOKINGS / 2 ? "Size" : "T-shirt size", i % 2 == 0 ? "M" : "L");
        return answersCipher.encrypt(i < BOOKINGS / 2 ? "[" + first + "]" : "[" + first
                + ",{\"questionId\":\"%s\",\"label\":\"Meal, or none\",\"type\":\"TEXT\",\"value\":\"=1+1\"}]".formatted(meal));
    }

    /** The database is shared by every IT. */
    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id IN (?, ?))",
                eventId, otherEvent);
        jdbc.update("DELETE FROM bookings WHERE event_id IN (?, ?)", eventId, otherEvent);
    }

    // ---- whole ------------------------------------------------------------------------------

    @Test
    void theWholeList_hasEveryTicketOnce_oldestBookingFirst_itsNumberMasked() throws Exception {
        JsonNode list = read(get("/bookings/by-event/" + eventId)).get("data");

        assertThat(ids(list)).isEqualTo(idsOf(tickets));
        for (int i = 0; i < tickets.size(); i++) {
            BookingItem ticket = tickets.get(i);
            JsonNode row = list.get(i);
            assertThat(row.get("ticketNumber").asText()).isEqualTo(TicketNumbers.forDisplay(ticket.getTicketNumber()))
                    .contains("*****");
            assertThat(row.get("bookingId").asText()).isEqualTo(ticket.getBooking().getId().toString());
            assertThat(row.get("customerName").asText()).isEqualTo(ticket.getBooking().getCustomerName());
            assertThat(row.get("priceAtBooking").decimalValue()).isEqualByComparingTo(ticket.getPriceAtBooking());
        }
        assertThat(list.get(0).get("answers").get(0).get("label").asText()).isEqualTo("Size");
    }

    @Test
    void aTicketTypesList_isItsTicketsAlone() throws Exception {
        assertThat(ids(read(get("/bookings/by-category/" + general)).get("data")))
                .isEqualTo(idsOf(only(t -> t.getCategoryId().equals(general))));
        // Nothing says whose a type is that nobody has booked, and there is nothing to give away.
        assertThat(ids(read(get("/bookings/by-category/" + UUID.randomUUID())).get("data"))).isEmpty();
    }

    @Test
    void aListThatBreaksAfterItsFirstTickets_cannotBeReadAsAWholeOne() throws Exception {
        jdbc.update("UPDATE booking_items SET add_ons = 'not a list' WHERE id = ?", last(tickets).getId());

        MockHttpServletResponse response = perform(get("/bookings/by-event/" + eventId), organizerSession());

        // The answer had started, so its status is out; what follows is what the client is left with.
        assertThat(response.getStatus()).isEqualTo(200);
        String body = response.getContentAsString();
        assertThat(body).contains(tickets.get(0).getId().toString()).doesNotContain(last(tickets).getId().toString());
        assertThatThrownBy(() -> new ObjectMapper().readTree(body)).as("what seat-service reads with")
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertThatThrownBy(() -> tools.jackson.databind.json.JsonMapper.shared().readTree(body))
                .isInstanceOf(tools.jackson.core.JacksonException.class);
    }

    @Test
    void aListThatBreaksInItsFirstTickets_andAFileThatBreaksAnywhere_areOrdinaryErrors() throws Exception {
        jdbc.update("UPDATE booking_items SET add_ons = 'not a list' WHERE id = ?", tickets.get(3).getId());
        assertError(perform(get("/bookings/by-event/" + eventId), organizerSession()), 500);

        jdbc.update("UPDATE booking_items SET add_ons = NULL WHERE id = ?", tickets.get(3).getId());
        jdbc.update("UPDATE booking_items SET add_ons = 'not a list' WHERE id = ?", last(tickets).getId());
        MockHttpServletResponse file = perform(get(export(eventId)), organizerSession());
        assertError(file, 500);
        assertThat(file.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
    }

    // ---- a page at a time ---------------------------------------------------------------------

    @Test
    void thePages_togetherAreEveryTicketOnce_newestBookingFirst() throws Exception {
        List<String> read = new ArrayList<>();
        int pages = (tickets.size() + 199) / 200;
        for (int page = 0; page < pages; page++) {
            JsonNode data = page("{\"page\":%d,\"size\":200}".formatted(page));
            assertThat(data.get("totalElements").asInt()).isEqualTo(tickets.size());
            assertThat(data.get("totalPages").asInt()).isEqualTo(pages);
            assertThat(data.get("number").asInt()).isEqualTo(page);
            read.addAll(ids(data.get("content")));
        }
        assertThat(read).isEqualTo(idsOf(newestFirst(tickets)));

        // Nothing asked for is the first 50, and a page past the end is empty with the same total.
        MockHttpServletResponse first = perform(post(guestList(eventId)), organizerSession());
        assertThat(first.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(ids(JSON.readTree(first.getContentAsString()).at("/data/content")))
                .isEqualTo(idsOf(newestFirst(tickets).subList(0, 50)));
        JsonNode past = page("{\"page\":99}");
        assertThat(past.get("content")).isEmpty();
        assertThat(past.get("totalElements").asInt()).isEqualTo(tickets.size());
    }

    @Test
    void aPage_isNarrowedByStatusAndTicketType() throws Exception {
        assertPage("{\"size\":200,\"status\":\"CANCELLED\"}",
                only(t -> t.getBooking().getStatus() == BookingStatus.CANCELLED));
        assertPage("{\"size\":200,\"status\":\"CONFIRMED\",\"categoryId\":\"%s\"}".formatted(vip),
                only(t -> t.getBooking().getStatus() == BookingStatus.CONFIRMED && t.getCategoryId().equals(vip)));
        // Another event's ticket type is nothing here.
        assertPage("{\"categoryId\":\"%s\"}".formatted(otherType), List.of());
    }

    @Test
    void aSearch_findsAPersonHoweverTheyAreTyped_andOnlyWholeTicketNumbers() throws Exception {
        BookingItem buyers = tickets.get(300);
        UUID bookingId = buyers.getBooking().getId();
        List<BookingItem> theirs = only(t -> t.getBooking().getId().equals(bookingId));
        BookingItem guests = theirs.get(1);
        jdbc.update("""
                UPDATE bookings SET customer_name = 'Rufaro O''Brien', user_email = 'r.obrien@example.com',
                       phone_number = '+263772555123' WHERE id = ?""", bookingId);
        jdbc.update("""
                UPDATE booking_items SET attendee_name = 'Tendai 100%_Sure', attendee_email = 'tendai@guests.example',
                       attendee_phone = '+263773999888', assigned_number = 'T014', number_label = 'Bib'
                 WHERE id = ?""", guests.getId());

        for (String typed : List.of("o'brien", "  RUFARO ", "r.obrien@", "077 255 5123", "+263 (77) 255-5123", "5551",
                buyers.getBooking().getConfirmationNumber().toLowerCase())) {
            assertSearch(typed, theirs);
        }
        for (String typed : List.of("tendai", "@guests.EXAMPLE", "0773999888", "t014", "100%_s", "%", "_")) {
            assertSearch(typed, List.of(guests));
        }
        String number = guests.getTicketNumber();
        assertSearch(number, List.of(guests));
        assertSearch(number.replace("-", "").toLowerCase(), List.of(guests));
        // It opens the gate: neither a part of one, nor another event's, finds anything.
        for (String typed : List.of(number.substring(0, 14), number.substring(9), number.substring(15), "T01",
                elsewhere.getTicketNumber(), "555", "nobody", "\\", "' OR '1'='1")) {
            assertSearch(typed, List.of());
        }
        assertPage("{\"search\":\"   \",\"size\":1}", List.of(newestFirst(tickets).get(0)), tickets.size());
        assertPage("{\"search\":\"rufaro\",\"categoryId\":\"%s\"}".formatted(vip), List.of(theirs.get(0)));
    }

    @Test
    void whatIsOutOfRange_isRefusedByName() throws Exception {
        for (String body : List.of("{\"size\":0}", "{\"size\":201}")) {
            assertInvalid(body, "size", "must be between 1 and 200");
        }
        assertInvalid("{\"page\":-1}", "page", "must be 0 or more");
        assertInvalid("{\"search\":\"%s\"}".formatted("x".repeat(101)), "search", "must be at most 100 characters");
        for (Map.Entry<String, String> unreadable : Map.of("status", "PAID", "categoryId", "vip").entrySet()) {
            JsonNode error = assertError(perform(post(guestList(eventId)).contentType(MediaType.APPLICATION_JSON)
                    .content(JSON.writeValueAsString(Map.of(unreadable.getKey(), unreadable.getValue()))),
                    organizerSession()), 400);
            assertThat(error.get("data").has(unreadable.getKey())).as(error.toString()).isTrue();
        }
    }

    // ---- as a file ------------------------------------------------------------------------------

    @Test
    void theFile_isEveryTicketOnce_withAColumnPerQuestion_andNoWholeTicketNumber() throws Exception {
        MockHttpServletResponse response = perform(get(export(eventId)), organizerSession());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("text/csv");
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("attachment; filename=\"guest-list_"
                + eventId + "_" + LocalDate.now(ZoneId.of("Africa/Harare")) + ".csv\"");
        List<String> lines = response.getContentAsString().lines().toList();
        // Named as last asked, in the order first asked.
        assertThat(lines.get(0)).endsWith(",ticketNumber,price,currency,promoCode,discountAmount,paymentMethod,addOns,"
                + "soldBy,T-shirt size,\"Meal, or none\"");
        assertThat(lines.stream().skip(1).map(l -> l.substring(0, l.indexOf(','))).toList())
                .isEqualTo(tickets.stream().map(t -> t.getBooking().getConfirmationNumber()).toList());
        assertThat(lines.get(1)).matches(".*,(CONFIRMED|PENDING),2026-10-01T10:00:00\\+02:00,.*,[ML],");
        // A formula an attendee typed is text in a spreadsheet.
        assertThat(last(lines.stream().filter(l -> l.contains("1+1")).toList())).endsWith(",'=1+1");
        assertThat(response.getContentAsString()).contains("-*****-**")
                .doesNotContain(tickets.stream().map(BookingItem::getTicketNumber).toList());
    }

    @Test
    void theFile_isNarrowedLikeThePage() throws Exception {
        MockHttpServletResponse response = perform(get(export(eventId)).param("status", "CONFIRMED")
                .param("categoryId", vip.toString()), organizerSession());

        assertThat(response.getContentAsString().lines().count()).isEqualTo(1 + only(t ->
                t.getBooking().getStatus() == BookingStatus.CONFIRMED && t.getCategoryId().equals(vip)).size());
    }

    // ---- per ticket type ---------------------------------------------------------------------------

    @Test
    void theTicketTypes_addUpToTheirTickets_perCurrency_withTheirNewestTickets() throws Exception {
        JsonNode types = read(get("/bookings/by-event/" + eventId + "/ticket-types").param("size", "7")).get("data");

        assertThat(types).hasSize(2);
        for (JsonNode type : types) {
            UUID id = UUID.fromString(type.get("categoryId").asText());
            List<BookingItem> all = only(t -> t.getCategoryId().equals(id));
            assertThat(type.get("tickets").asInt()).isEqualTo(all.size());
            for (var figure : Map.of("pendingTickets", BookingStatus.PENDING, "paidTickets", BookingStatus.CONFIRMED,
                    "cancelledTickets", BookingStatus.CANCELLED).entrySet()) {
                assertThat(type.get(figure.getKey()).asInt()).as(figure.getKey()).isPositive()
                        .isEqualTo(in(all, figure.getValue()).size());
            }
            // An infant on a lap has a ticket and no place.
            for (var figure : Map.of("pendingPlaces", BookingStatus.PENDING, "paidPlaces", BookingStatus.CONFIRMED)
                    .entrySet()) {
                assertThat(type.get(figure.getKey()).asLong()).as(figure.getKey())
                        .isEqualTo(in(all, figure.getValue()).stream().filter(BookingItem::takesPlace).count());
            }
            assertThat(type.get("revenue")).hasSize(2);
            for (int c = 0; c < 2; c++) {
                JsonNode revenue = type.get("revenue").get(c);
                // The cell's currency first, a booking from before V50 in it.
                String currency = c == 0 ? "USD" : "ZWG";
                assertThat(revenue.get("currency").asText()).isEqualTo(currency);
                List<BookingItem> paidIn = all.stream()
                        .filter(t -> t.getBooking().currencyOr("USD").equals(currency)).toList();
                assertThat(revenue.get("paidTickets").asInt()).isEqualTo(in(paidIn, BookingStatus.CONFIRMED).size());
                assertThat(revenue.get("pendingTickets").asInt()).isEqualTo(in(paidIn, BookingStatus.PENDING).size());
                assertThat(revenue.get("paid").decimalValue())
                        .isEqualByComparingTo(sum(in(paidIn, BookingStatus.CONFIRMED)));
                assertThat(revenue.get("pending").decimalValue())
                        .isEqualByComparingTo(sum(in(paidIn, BookingStatus.PENDING)));
            }
            assertThat(type.get("lastBookedAt").asText()).isEqualTo("2026-10-01T11:54:00+02:00");
            assertThat(ids(type.get("items"))).isEqualTo(idsOf(newestFirst(all).subList(0, 7)));
        }

        JsonNode second = read(get("/bookings/by-event/" + eventId + "/ticket-types").param("page", "1")
                .param("size", "7")).get("data").get(0);
        UUID id = UUID.fromString(second.get("categoryId").asText());
        assertThat(ids(second.get("items")))
                .isEqualTo(idsOf(newestFirst(only(t -> t.getCategoryId().equals(id))).subList(7, 14)));
        // Past the end, the figures stay.
        JsonNode past = read(get("/bookings/by-event/" + eventId + "/ticket-types").param("page", "999")).get("data");
        assertThat(past).hasSize(2).allSatisfy(t -> assertThat(t.get("items")).isEmpty())
                .allSatisfy(t -> assertThat(t.get("tickets").asInt()).isPositive());
    }

    // ---- whose it is ----------------------------------------------------------------------------------

    @Test
    void onlyItsOrganizerAndStaff_readAnEventsGuests() throws Exception {
        List<Supplier<MockHttpServletRequestBuilder>> lists = List.of(
                () -> get("/bookings/by-event/" + eventId),
                () -> get("/bookings/by-event/" + eventId).param("ticketNumber", tickets.get(0).getTicketNumber()),
                () -> get("/bookings/by-category/" + vip), () -> post(guestList(eventId)), () -> get(export(eventId)),
                () -> get("/bookings/by-event/" + eventId + "/ticket-types"));
        for (Supplier<MockHttpServletRequestBuilder> list : lists) {
            for (String session : List.of(session("EVENT_ORGANIZER", otherOrganizer),
                    session("EVENT_ORGANIZER", null), session("CUSTOMER", null))) {
                assertThat(assertError(perform(list.get(), session), 403).get("message").asText())
                        .isEqualTo("Forbidden - insufficient role");
            }
            assertThat(assertError(mvc.perform(list.get()).andReturn().getResponse(), 401).get("message").asText())
                    .isEqualTo("Invalid token");
            assertThat(perform(list.get(), session("PRODUCT_OFFICER", null)).getStatus()).isEqualTo(200);
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------------

    private static String guestList(UUID event) {
        return "/bookings/by-event/" + event + "/guest-list";
    }

    private static String export(UUID event) {
        return guestList(event) + "/export";
    }

    private String organizerSession() {
        return session("EVENT_ORGANIZER", organizer);
    }

    private String session(String role, UUID organizerUuid) {
        return bearer(role.toLowerCase() + "@example.com", List.of(role),
                organizerUuid == null ? Map.of() : Map.of("organizerUuid", organizerUuid.toString()));
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String session) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, session)).andReturn().getResponse();
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = perform(request, organizerSession());
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    private JsonNode page(String body) throws Exception {
        return read(post(guestList(eventId)).contentType(MediaType.APPLICATION_JSON).content(body)).get("data");
    }

    private void assertSearch(String typed, List<BookingItem> found) throws Exception {
        JsonNode data = page(JSON.writeValueAsString(Map.of("search", typed, "size", 200)));
        assertThat(ids(data.get("content"))).as("what \"%s\" finds", typed).isEqualTo(idsOf(newestFirst(found)));
    }

    private void assertPage(String body, List<BookingItem> found) throws Exception {
        assertPage(body, newestFirst(found).stream().limit(200).toList(), found.size());
    }

    private void assertPage(String body, List<BookingItem> shown, int inAll) throws Exception {
        JsonNode data = page(body);
        assertThat(data.get("totalElements").asInt()).as(body).isEqualTo(inAll);
        assertThat(ids(data.get("content"))).as(body).isEqualTo(idsOf(shown));
    }

    private void assertInvalid(String body, String field, String message) throws Exception {
        JsonNode error = assertError(perform(post(guestList(eventId)).contentType(MediaType.APPLICATION_JSON)
                .content(body), organizerSession()), 400);
        assertThat(error.get("message").asText()).isEqualTo("Validation failed");
        assertThat(error.get("data").get(field).asText()).isEqualTo(message);
    }

    private static JsonNode assertError(MockHttpServletResponse response, int status) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return JSON.readTree(response.getContentAsString());
    }

    private List<BookingItem> only(Predicate<BookingItem> wanted) {
        return tickets.stream().filter(wanted).toList();
    }

    private static List<BookingItem> in(List<BookingItem> of, BookingStatus status) {
        return of.stream().filter(t -> t.getBooking().getStatus() == status).toList();
    }

    private static BigDecimal sum(List<BookingItem> of) {
        return of.stream().map(BookingItem::getPriceAtBooking).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Newest booking first; the two bookings of one moment, and the tickets of a booking, stay in their order. */
    private List<BookingItem> newestFirst(List<BookingItem> of) {
        return of.stream().sorted(Comparator.<BookingItem>comparingInt(t -> places.get(t.getId()) / 6).reversed()
                .thenComparing(t -> places.get(t.getId()))).toList();
    }

    private static <T> T last(List<T> of) {
        return of.get(of.size() - 1);
    }

    private static List<String> idsOf(Collection<BookingItem> of) {
        return of.stream().map(t -> t.getId().toString()).toList();
    }

    private static List<String> ids(JsonNode rows) {
        List<String> ids = new ArrayList<>();
        rows.forEach(r -> ids.add(r.get("bookingItemId").asText()));
        return ids;
    }
}
