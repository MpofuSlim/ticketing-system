package com.innbucks.bookingservice.repository;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.common.ticket.TicketNumbers;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * An event's tickets for the guest list, its export and seat-service's
 * analytics.
 *
 * <p>An event keeps every ticket ever booked on it, lapsed holds included, so
 * no method here answers all of them as rows. A caller that needs the whole
 * list takes the tickets' {@link #ids}, in the list's order, and
 * {@link #load}s a few at a time: each call is a short transaction of its own,
 * so nothing is held while they are written out. (Asking for the next page by
 * position instead would read and sort the whole event once per page.)
 */
@Repository
public class GuestListRows {

    private static final String TICKETS = " FROM bookings b JOIN booking_items i ON i.booking_id = b.id WHERE ";
    private static final String OLDEST_FIRST = " ORDER BY b.created_at, b.id, i.seat_number, i.id";
    private static final String NEWEST_FIRST = " ORDER BY b.created_at DESC NULLS LAST, b.id, i.seat_number, i.id";

    private final NamedParameterJdbcTemplate jdbc;
    private final BookingItemRepository tickets;

    public GuestListRows(NamedParameterJdbcTemplate jdbc, BookingItemRepository tickets) {
        this.jdbc = jdbc;
        this.tickets = tickets;
    }

    /**
     * Which tickets: one event's, one ticket type's, or one ticket type's of an
     * event, narrowed by the booking's status and by what a person typed.
     */
    public record Filter(@Nullable UUID eventId, @Nullable UUID categoryId,
                         @Nullable Booking.BookingStatus status, @Nullable Search search) {

        public Filter {
            if (eventId == null && categoryId == null) {
                throw new IllegalArgumentException("a guest list is of an event or of a ticket type");
            }
        }

        public static Filter event(UUID eventId) {
            return new Filter(eventId, null, null, null);
        }

        public static Filter ticketType(UUID categoryId) {
            return new Filter(null, categoryId, null, null);
        }
    }

    /**
     * What a person typed into the search, read as everything it can be: part
     * of a name, an email or a confirmation number, a whole assigned number,
     * part of a phone number, or a whole ticket number.
     *
     * <p><b>A ticket number is never matched in part.</b> The list shows it
     * masked because it opens the gate, and "whose number contains 7K" would
     * give it away one symbol at a time.
     *
     * @param phone        the digits typed, without leading zeros: numbers are
     *                     stored as {@code +263771234567} and typed as {@code 077 123 4567}
     * @param ticketNumber as issued
     */
    public record Search(String text, @Nullable String phone, @Nullable String ticketNumber) {

        private static final Pattern PHONE = Pattern.compile("[+()\\d\\s-]+");
        /** Fewer digits than this are in half the phone numbers there are. */
        private static final int FEWEST_DIGITS = 4;

        /** Null when nothing was typed. */
        @Nullable
        public static Search of(@Nullable String typed) {
            // Postgres takes no NUL in a text, and nobody types a control character.
            String text = typed == null ? "" : typed.replaceAll("\\p{Cntrl}", " ").strip();
            return text.isEmpty() ? null
                    : new Search(text, phoneIn(text), TicketNumbers.canonical(text).orElse(null));
        }

        @Nullable
        private static String phoneIn(String text) {
            if (!PHONE.matcher(text).matches()) {
                return null;
            }
            String digits = text.replaceAll("\\D", "").replaceFirst("^0+", "");
            return digits.length() < FEWEST_DIGITS ? null : digits;
        }
    }

    // ---- which tickets --------------------------------------------------------------------

    /** The event a ticket type's bookings are for; empty when it has none. */
    @Transactional(readOnly = true)
    public Optional<UUID> eventOf(UUID categoryId) {
        return jdbc.queryForList("SELECT b.event_id" + TICKETS + "i.category_id = :category LIMIT 1",
                Map.of("category", categoryId), UUID.class).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public long count(Filter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        Long count = jdbc.queryForObject("SELECT count(*)" + TICKETS + where(filter, params), params, Long.class);
        return count == null ? 0 : count;
    }

    /** Every ticket, oldest booking first. */
    @Transactional(readOnly = true)
    public List<UUID> ids(Filter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.queryForList("SELECT i.id" + TICKETS + where(filter, params) + OLDEST_FIRST, params, UUID.class);
    }

    /** Those of them with an answer to a booking question, oldest booking first. */
    @Transactional(readOnly = true)
    public List<UUID> answeredIds(Filter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.queryForList("SELECT i.id" + TICKETS + where(filter, params) + " AND i.answers IS NOT NULL"
                + OLDEST_FIRST, params, UUID.class);
    }

    /** One page of the tickets, newest booking first. */
    @Transactional(readOnly = true)
    public List<UUID> pageOfIds(Filter filter, long offset, int size) {
        MapSqlParameterSource params = new MapSqlParameterSource("offset", offset).addValue("size", size);
        return jdbc.queryForList("SELECT i.id" + TICKETS + where(filter, params) + NEWEST_FIRST
                + " LIMIT :size OFFSET :offset", params, UUID.class);
    }

    /** One page of each ticket type's tickets, newest booking first; a type with none on this page is absent. */
    @Transactional(readOnly = true)
    public Map<UUID, List<UUID>> pageOfIdsByTicketType(UUID eventId, long offset, int size) {
        Map<UUID, List<UUID>> byType = new LinkedHashMap<>();
        jdbc.query("SELECT t.category_id, t.id FROM (SELECT i.category_id, i.id, row_number() OVER "
                        + "(PARTITION BY i.category_id" + NEWEST_FIRST + ") AS place" + TICKETS
                        + "b.event_id = :event) t WHERE t.place > :offset AND t.place <= :offset + :size "
                        + "ORDER BY t.category_id, t.place",
                new MapSqlParameterSource("event", eventId).addValue("offset", offset).addValue("size", size),
                rs -> {
                    byType.computeIfAbsent(rs.getObject("category_id", UUID.class), k -> new ArrayList<>())
                            .add(rs.getObject("id", UUID.class));
                });
        return byType;
    }

    // ---- the tickets ------------------------------------------------------------------------

    /** These tickets with their bookings, in the order given. */
    @Transactional(readOnly = true)
    public List<BookingItem> load(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, BookingItem> byId = tickets.findWithBookingByIdIn(ids).stream()
                .collect(Collectors.toMap(BookingItem::getId, Function.identity()));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    /** One ticket's answers to the booking questions, sealed. */
    public record SealedAnswers(UUID ticketId, String answers) {
    }

    /** These tickets' answers, in no order. */
    @Transactional(readOnly = true)
    public List<SealedAnswers> sealedAnswers(Collection<UUID> ids) {
        return ids.isEmpty() ? List.of() : jdbc.query(
                "SELECT id, answers FROM booking_items WHERE id IN (:ids) AND answers IS NOT NULL",
                Map.of("ids", ids),
                (rs, n) -> new SealedAnswers(rs.getObject("id", UUID.class), rs.getString("answers")));
    }

    // ---- per ticket type ----------------------------------------------------------------------

    /**
     * One ticket type's tickets booked in one currency (the stored one: null on
     * a booking made before V50). A ticket with no place, an infant on a lap,
     * is counted among the tickets and not among the places.
     */
    public record TypeTotals(UUID categoryId, @Nullable String currency, long tickets, long pending, long paid,
                             long cancelled, long pendingPlaces, long paidPlaces, BigDecimal pendingRevenue,
                             BigDecimal paidRevenue, @Nullable LocalDateTime lastBookedAt) {
    }

    /** An event's tickets counted and added up per ticket type and currency. */
    @Transactional(readOnly = true)
    public List<TypeTotals> totals(UUID eventId) {
        return jdbc.query("""
                SELECT i.category_id, b.currency, count(*) AS tickets,
                       count(*) FILTER (WHERE b.status = 'PENDING') AS pending,
                       count(*) FILTER (WHERE b.status = 'CONFIRMED') AS paid,
                       count(*) FILTER (WHERE b.status = 'CANCELLED') AS cancelled,
                       count(*) FILTER (WHERE b.status = 'PENDING' AND i.takes_place) AS pending_places,
                       count(*) FILTER (WHERE b.status = 'CONFIRMED' AND i.takes_place) AS paid_places,
                       coalesce(sum(i.price_at_booking) FILTER (WHERE b.status = 'PENDING'), 0) AS pending_revenue,
                       coalesce(sum(i.price_at_booking) FILTER (WHERE b.status = 'CONFIRMED'), 0) AS paid_revenue,
                       max(b.created_at) AS last_booked_at
                  FROM bookings b JOIN booking_items i ON i.booking_id = b.id
                 WHERE b.event_id = :event
                 GROUP BY i.category_id, b.currency
                 ORDER BY i.category_id, b.currency
                """, Map.of("event", eventId), (rs, n) -> new TypeTotals(rs.getObject("category_id", UUID.class),
                rs.getString("currency"), rs.getLong("tickets"), rs.getLong("pending"), rs.getLong("paid"),
                rs.getLong("cancelled"), rs.getLong("pending_places"), rs.getLong("paid_places"),
                rs.getBigDecimal("pending_revenue"), rs.getBigDecimal("paid_revenue"),
                rs.getObject("last_booked_at", LocalDateTime.class)));
    }

    // ---- the filter --------------------------------------------------------------------------

    private static String where(Filter filter, MapSqlParameterSource params) {
        List<String> all = new ArrayList<>();
        if (filter.eventId() != null) {
            all.add("b.event_id = :event");
            params.addValue("event", filter.eventId());
        }
        if (filter.categoryId() != null) {
            all.add("i.category_id = :category");
            params.addValue("category", filter.categoryId());
        }
        if (filter.status() != null) {
            all.add("b.status = :status");
            params.addValue("status", filter.status().name());
        }
        if (filter.search() != null) {
            all.add(matches(filter.search(), params));
        }
        return String.join(" AND ", all);
    }

    private static String matches(Search search, MapSqlParameterSource params) {
        params.addValue("text", contains(search.text())).addValue("whole", search.text());
        List<String> any = new ArrayList<>(List.of("b.customer_name ILIKE :text", "b.user_email ILIKE :text",
                "i.attendee_name ILIKE :text", "i.attendee_email ILIKE :text", "b.confirmation_number ILIKE :text",
                "upper(i.assigned_number) = upper(:whole)"));
        if (search.phone() != null) {
            any.add("b.phone_number LIKE :phone");
            any.add("i.attendee_phone LIKE :phone");
            params.addValue("phone", contains(search.phone()));
        }
        if (search.ticketNumber() != null) {
            any.add("i.ticket_number = :ticketNumber");
            params.addValue("ticketNumber", search.ticketNumber());
        }
        return "(" + String.join(" OR ", any) + ")";
    }

    /** A LIKE pattern for a text holding {@code part}, whose own % and _ are only themselves. */
    private static String contains(String part) {
        return "%" + part.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
