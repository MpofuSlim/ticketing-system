package com.innbucks.bookingservice.repository;

import com.innbucks.bookingservice.entity.Booking;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What the organizer and sales-agent reports read, already added up by
 * Postgres. A report returns a handful of rows whatever it covers, so its
 * memory never grows with an event's sales: loading the bookings themselves,
 * with every ticket, held a stadium's whole on-sale in the heap once per
 * report on the page.
 *
 * <p>Each method answers <b>groups</b>, split by the raw stored values
 * ({@code currency} may be null, a rail is the stored rail). Folding them into
 * the figures a report shows (the cell's currency for a null one, a rail's
 * words, weeks, which row comes first) stays in the services, in one place.
 * Groups come in the order each first sold, which is the order the reports
 * list equal rows in.
 *
 * <p><b>Money is summed per booking, never over a join to its tickets</b>
 * (that would count a booking's total once per ticket): the inner query is one
 * row per booking with its ticket count, the outer one adds those up.
 *
 * <p>Every query takes only the conditions its {@link ReportScope} sets, so no
 * parameter is ever bound null.
 */
@Repository
public class OrganizerReportRows {

    /** How many rows the driver holds at a time while a long result is read. */
    static final int FETCH_SIZE = 500;

    private final NamedParameterJdbcTemplate jdbc;
    /** Reads a long result a block at a time (needs a transaction open: the driver ignores it otherwise). */
    private final NamedParameterJdbcTemplate streaming;
    private final OrganizerReportRepository bookings;

    public OrganizerReportRows(NamedParameterJdbcTemplate jdbc, OrganizerReportRepository bookings) {
        this.jdbc = jdbc;
        this.bookings = bookings;
        this.streaming = jdbc == null ? null : streaming(jdbc);
    }

    private static NamedParameterJdbcTemplate streaming(NamedParameterJdbcTemplate jdbc) {
        JdbcTemplate template = new JdbcTemplate(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        template.setFetchSize(FETCH_SIZE);
        return new NamedParameterJdbcTemplate(template);
    }

    // ---- confirmed sales and refunds --------------------------------------------

    /** What confirmed sales are split by, besides the currency they were paid in. */
    public enum SalesBy {
        PAYMENT_RAIL("b.payment_rail"),
        EVENT("b.event_id"),
        DAY("CAST(b.created_at AS date)");

        private final String column;

        SalesBy(String column) {
            this.column = column;
        }
    }

    /** Confirmed bookings of one group; of the three splits only the one asked for is set. */
    public record Sales(@Nullable String currency, @Nullable String paymentRail, @Nullable UUID eventId,
                        @Nullable LocalDate day, long bookings, long tickets, BigDecimal total, BigDecimal cash,
                        BigDecimal points) {
    }

    /** CONFIRMED bookings made in the window. */
    @Transactional(readOnly = true)
    public List<Sales> sales(ReportScope scope, SalesBy by) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("""
                SELECT s.currency, s.split, count(*) AS bookings, sum(s.tickets) AS tickets,
                       sum(s.total_amount) AS total, sum(s.cash_amount) AS cash, sum(s.points_used) AS points
                  FROM (SELECT b.currency, %s AS split, b.created_at, b.total_amount, b.cash_amount,
                               b.points_used, count(i.id) AS tickets
                          FROM bookings b LEFT JOIN booking_items i ON i.booking_id = b.id
                         WHERE b.status = 'CONFIRMED'%s
                         GROUP BY b.id) s
                 GROUP BY s.currency, s.split
                 ORDER BY min(s.created_at), s.split
                """.formatted(by.column, made(scope, params)), params, (rs, n) -> new Sales(rs.getString("currency"),
                by == SalesBy.PAYMENT_RAIL ? rs.getString("split") : null,
                by == SalesBy.EVENT ? uuid(rs, "split") : null,
                by == SalesBy.DAY ? rs.getObject("split", LocalDate.class) : null,
                rs.getLong("bookings"), rs.getLong("tickets"), money(rs, "total"), money(rs, "cash"),
                money(rs, "points")));
    }

    /** Refunded bookings of one event in one currency. */
    public record Refunds(@Nullable String currency, UUID eventId, long bookings, BigDecimal total) {
    }

    /**
     * Refunded bookings made in the window: CANCELLED with
     * {@code availability_released}, which only a refund and a box office void
     * set, so an unpaid hold that lapsed is never one.
     */
    @Transactional(readOnly = true)
    public List<Refunds> refunds(ReportScope scope) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("""
                SELECT b.currency, b.event_id, count(*) AS bookings, sum(b.total_amount) AS total
                  FROM bookings b
                 WHERE b.status = 'CANCELLED' AND b.availability_released%s
                 GROUP BY b.currency, b.event_id
                 ORDER BY min(b.created_at), b.event_id
                """.formatted(made(scope, params)), params, (rs, n) -> new Refunds(rs.getString("currency"),
                uuid(rs, "event_id"), rs.getLong("bookings"), money(rs, "total")));
    }

    // ---- ticket types and add-ons -------------------------------------------------

    /**
     * Confirmed tickets of one ticket type at one price tier. The ids are null
     * when the types are read by name; {@code fullPrice} says a ticket was sold
     * at no tier either way.
     */
    public record TicketTypeSales(@Nullable String currency, @Nullable UUID categoryId,
                                  @Nullable String categoryName, @Nullable UUID priceTierId,
                                  @Nullable String priceTierName, boolean fullPrice, long tickets,
                                  BigDecimal revenue) {
    }

    /** Tickets of CONFIRMED bookings made in the window, by ticket type and tier: by their names, or by id. */
    @Transactional(readOnly = true)
    public List<TicketTypeSales> ticketTypes(ReportScope scope, boolean byName) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("""
                SELECT t.currency, t.category_id, t.category_name, t.price_tier_id, t.price_tier_name, t.full_price,
                       count(*) AS tickets, sum(t.price_at_booking) AS revenue
                  FROM (SELECT b.currency, %s AS category_id, i.category_name, %s AS price_tier_id,
                               i.price_tier_name, i.price_tier_id IS NULL AS full_price, i.price_at_booking,
                               %s AS place
                          FROM bookings b JOIN booking_items i ON i.booking_id = b.id
                         WHERE b.status = 'CONFIRMED'%s) t
                 GROUP BY t.currency, t.category_id, t.category_name, t.price_tier_id, t.price_tier_name, t.full_price
                 ORDER BY min(t.place), t.category_name, t.price_tier_name
                """.formatted(byName ? "CAST(NULL AS uuid)" : "i.category_id",
                byName ? "CAST(NULL AS uuid)" : "i.price_tier_id", PLACE, made(scope, params)),
                params, (rs, n) -> new TicketTypeSales(rs.getString("currency"), uuid(rs, "category_id"),
                        rs.getString("category_name"), uuid(rs, "price_tier_id"), rs.getString("price_tier_name"),
                        rs.getBoolean("full_price"), rs.getLong("tickets"), money(rs, "revenue")));
    }

    /**
     * One add-on sold for one event, under one name. {@code latest} orders the
     * rows by their newest sale, so a renamed add-on is shown as it is called now.
     */
    public record AddOnSales(@Nullable String currency, UUID eventId, @Nullable UUID addOnId, @Nullable String name,
                             @Nullable String categoryName, long sold, BigDecimal revenue, long latest) {
    }

    /** Add-ons on tickets of CONFIRMED bookings made in the window. */
    @Transactional(readOnly = true)
    public List<AddOnSales> addOns(ReportScope scope) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("""
                SELECT t.currency, t.event_id, t.add_on_id, t.name, t.category_name, count(*) AS sold,
                       sum(t.price) AS revenue, row_number() OVER (ORDER BY max(t.place), t.name) AS latest
                  FROM (SELECT b.currency, b.event_id, CAST(a.elem ->> 'addOnId' AS uuid) AS add_on_id,
                               a.elem ->> 'name' AS name,
                               i.category_name, CAST(a.elem ->> 'price' AS numeric) AS price, %s AS place
                          FROM bookings b JOIN booking_items i ON i.booking_id = b.id
                               CROSS JOIN LATERAL jsonb_array_elements(CAST(i.add_ons AS jsonb)) AS a(elem)
                         WHERE b.status = 'CONFIRMED' AND i.add_ons IS NOT NULL%s) t
                 GROUP BY t.currency, t.event_id, t.add_on_id, t.name, t.category_name
                 ORDER BY min(t.place), t.name
                """.formatted(PLACE, made(scope, params)), params, (rs, n) -> new AddOnSales(rs.getString("currency"),
                uuid(rs, "event_id"), uuid(rs, "add_on_id"), rs.getString("name"),
                rs.getString("category_name"), rs.getLong("sold"), money(rs, "revenue"), rs.getLong("latest")));
    }

    /** When a ticket was sold, to the ticket: its booking's moment, then its place in the booking. */
    private static final String PLACE = "ARRAY[extract(epoch FROM b.created_at), i.seat_number]";

    // ---- the box office's cash ------------------------------------------------------

    /**
     * Cash one person took ({@code handedBack} false) or handed back in the
     * window. {@code agentId} is set for a sales agent's sale, whose void is
     * the agent's too; an organizer account's void is by whoever voided it.
     */
    public record CashByPerson(boolean handedBack, @Nullable String name, @Nullable UUID agentId,
                               @Nullable String currency, long bookings, long tickets, BigDecimal total) {
    }

    /** One cash sale, or one void of it. */
    public record CashMove(boolean handedBack, LocalDateTime at, @Nullable String name, UUID bookingId,
                           String confirmationNumber, UUID eventId, @Nullable String customerName, long tickets,
                           BigDecimal amount, @Nullable String voidReason, @Nullable String currency) {
    }

    /**
     * Box office cash (V35): a sale counts when the cash was taken, a void when
     * it was handed back. A box office ONLINE sale names its seller too, but no
     * cash changed hands, so the rail decides.
     */
    private static final String CASH_MOVES = """
            WITH cash AS (
                SELECT b.id, b.confirmation_number, b.event_id, b.customer_name, b.currency, b.total_amount,
                       b.sold_by_name, b.sold_by_agent_id, b.voided_by_name, b.void_reason, b.cancel_reason,
                       b.created_at, b.voided_at, count(i.id) AS tickets
                  FROM bookings b LEFT JOIN booking_items i ON i.booking_id = b.id
                 WHERE b.sold_by_user_uuid IS NOT NULL AND b.payment_rail = 'CASH'
                   AND ((b.created_at >= :start AND b.created_at < :end)
                        OR (b.voided_at >= :start AND b.voided_at < :end))%s
                 GROUP BY b.id),
            moves AS (
                SELECT FALSE AS handed_back, c.created_at AS at, c.sold_by_name AS name, c.* FROM cash c
                 WHERE c.created_at >= :start AND c.created_at < :end
                UNION ALL
                SELECT TRUE, c.voided_at,
                       CASE WHEN c.sold_by_agent_id IS NULL THEN c.voided_by_name ELSE c.sold_by_name END, c.*
                  FROM cash c
                 WHERE c.cancel_reason = 'CASH_VOIDED' AND c.voided_at >= :start AND c.voided_at < :end)
            """;

    /** What each person took and handed back in the window. {@code scope} must have both ends. */
    @Transactional(readOnly = true)
    public List<CashByPerson> cashByPerson(ReportScope scope) {
        MapSqlParameterSource params = window(scope);
        return jdbc.query(CASH_MOVES.formatted(owned(scope, params)) + """
                SELECT m.handed_back, m.name, m.sold_by_agent_id, m.currency, count(*) AS bookings,
                       sum(m.tickets) AS tickets, sum(m.total_amount) AS total
                  FROM moves m
                 GROUP BY m.handed_back, m.name, m.sold_by_agent_id, m.currency
                 ORDER BY min(m.created_at), m.handed_back, m.name
                """, params, (rs, n) -> new CashByPerson(rs.getBoolean("handed_back"), rs.getString("name"),
                uuid(rs, "sold_by_agent_id"), rs.getString("currency"), rs.getLong("bookings"),
                rs.getLong("tickets"), money(rs, "total")));
    }

    /** The newest {@code limit} sales and voids of the window, newest first. {@code scope} must have both ends. */
    @Transactional(readOnly = true)
    public List<CashMove> cashMoves(ReportScope scope, int limit) {
        MapSqlParameterSource params = window(scope).addValue("limit", limit);
        return jdbc.query(CASH_MOVES.formatted(owned(scope, params)) + """
                SELECT m.* FROM moves m ORDER BY m.at DESC, m.handed_back DESC, m.id LIMIT :limit
                """, params, (rs, n) -> new CashMove(rs.getBoolean("handed_back"), at(rs, "at"), rs.getString("name"),
                uuid(rs, "id"), rs.getString("confirmation_number"), uuid(rs, "event_id"),
                rs.getString("customer_name"), rs.getLong("tickets"), money(rs, "total_amount"),
                rs.getBoolean("handed_back") ? rs.getString("void_reason") : null, rs.getString("currency")));
    }

    // ---- sales agents -----------------------------------------------------------------

    /**
     * One sales agent's figures in one currency (V36), as
     * {@code SalesAgentReportService} defines them. {@code name} is the one the
     * agent's newest named sale of the window was made under, at {@code namedAt}.
     */
    public record AgentTotals(UUID agentId, @Nullable String currency, long tickets, BigDecimal cashTaken,
                              BigDecimal cashVoided, BigDecimal online, BigDecimal commission,
                              @Nullable String name, @Nullable LocalDateTime namedAt) {
    }

    /** Sales agents' sales made or voided in the window; {@code seller} null = every agent's. Both ends are needed. */
    @Transactional(readOnly = true)
    public List<AgentTotals> agentTotals(ReportScope scope, @Nullable UUID seller) {
        MapSqlParameterSource params = window(scope);
        return jdbc.query("""
                SELECT s.sold_by_agent_id, s.currency,
                       sum(s.tickets) FILTER (WHERE s.made AND s.paid) AS tickets,
                       sum(s.total_amount) FILTER (WHERE s.made AND s.cash) AS cash_taken,
                       sum(s.total_amount) FILTER (WHERE s.voided) AS cash_voided,
                       sum(s.total_amount) FILTER (WHERE s.made AND s.paid AND NOT s.cash) AS online,
                       sum(s.agent_commission_amount) FILTER (WHERE s.made AND s.paid) AS commission,
                       (array_agg(s.sold_by_name ORDER BY s.created_at DESC)
                           FILTER (WHERE s.sold_by_name IS NOT NULL))[1] AS name,
                       max(s.created_at) FILTER (WHERE s.sold_by_name IS NOT NULL) AS named_at
                  FROM (SELECT b.sold_by_agent_id, b.currency, b.total_amount, b.agent_commission_amount,
                               b.sold_by_name, b.created_at, count(i.id) AS tickets,
                               b.status = 'CONFIRMED' AS paid,
                               b.payment_rail IS NOT DISTINCT FROM 'CASH' AS cash,
                               b.created_at >= :start AND b.created_at < :end AS made,
                               b.cancel_reason = 'CASH_VOIDED' AND b.voided_at >= :start AND b.voided_at < :end
                                   AS voided
                          FROM bookings b LEFT JOIN booking_items i ON i.booking_id = b.id
                         WHERE %s
                         GROUP BY b.id) s
                 GROUP BY s.sold_by_agent_id, s.currency
                 ORDER BY min(s.created_at), s.sold_by_agent_id
                """.formatted(agentSales(scope, seller, params)), params, (rs, n) -> new AgentTotals(
                uuid(rs, "sold_by_agent_id"), rs.getString("currency"), rs.getLong("tickets"),
                money(rs, "cash_taken"), money(rs, "cash_voided"), money(rs, "online"), money(rs, "commission"),
                rs.getString("name"), at(rs, "named_at")));
    }

    /** One sale by a sales agent, whatever became of it. */
    public record AgentSale(UUID bookingId, String confirmationNumber, UUID eventId, LocalDateTime createdAt,
                            @Nullable String customerName, @Nullable String phoneNumber, long tickets,
                            BigDecimal amount, @Nullable String paymentRail, Booking.BookingStatus status,
                            boolean cashVoided, @Nullable BigDecimal commissionPercent,
                            @Nullable BigDecimal commissionAmount, @Nullable String currency) {
    }

    /** The newest {@code limit} of one account's sales made or voided in the window, newest first. */
    @Transactional(readOnly = true)
    public List<AgentSale> agentSales(ReportScope scope, UUID seller, int limit) {
        MapSqlParameterSource params = window(scope).addValue("limit", limit);
        return jdbc.query("""
                SELECT b.id, b.confirmation_number, b.event_id, b.created_at, b.customer_name, b.phone_number,
                       b.total_amount, b.payment_rail, b.status, b.agent_commission_percent,
                       b.agent_commission_amount, b.currency,
                       b.cancel_reason IS NOT DISTINCT FROM 'CASH_VOIDED' AS cash_voided,
                       (SELECT count(*) FROM booking_items i WHERE i.booking_id = b.id) AS tickets
                  FROM bookings b
                 WHERE %s
                 ORDER BY b.created_at DESC NULLS LAST, b.id
                 LIMIT :limit
                """.formatted(agentSales(scope, seller, params)), params, (rs, n) -> new AgentSale(uuid(rs, "id"),
                rs.getString("confirmation_number"), uuid(rs, "event_id"), at(rs, "created_at"),
                rs.getString("customer_name"), rs.getString("phone_number"), rs.getLong("tickets"),
                money(rs, "total_amount"), rs.getString("payment_rail"),
                Booking.BookingStatus.valueOf(rs.getString("status")), rs.getBoolean("cash_voided"),
                rs.getBigDecimal("agent_commission_percent"), rs.getBigDecimal("agent_commission_amount"),
                rs.getString("currency")));
    }

    private static String agentSales(ReportScope scope, @Nullable UUID seller, MapSqlParameterSource params) {
        String sql = "b.sold_by_agent_id IS NOT NULL AND ((b.created_at >= :start AND b.created_at < :end) "
                + "OR (b.voided_at >= :start AND b.voided_at < :end))" + owned(scope, params);
        if (seller != null) {
            sql += " AND b.sold_by_user_uuid = :seller";
            params.addValue("seller", seller);
        }
        return sql;
    }

    // ---- the bookings ledger ------------------------------------------------------------

    /** Where a page of the ledger starts: after this booking. */
    public record LedgerPlace(LocalDateTime createdAt, UUID bookingId) {
    }

    /** Some of the ledger's bookings with their tickets, and where the next ones start (null = that was the last). */
    public record LedgerPage(List<Booking> bookings, @Nullable LedgerPlace next) {
    }

    /** How many CONFIRMED bookings were made in the window. */
    @Transactional(readOnly = true)
    public long countConfirmed(ReportScope scope) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        Long count = jdbc.queryForObject("SELECT count(*) FROM bookings b WHERE b.status = 'CONFIRMED'"
                + made(scope, params), params, Long.class);
        return count == null ? 0 : count;
    }

    /** At most {@code size} CONFIRMED bookings made in the window, oldest first, after {@code place} (null = the first). */
    @Transactional(readOnly = true)
    public LedgerPage confirmedPage(ReportScope scope, @Nullable LedgerPlace place, int size) {
        MapSqlParameterSource params = new MapSqlParameterSource("size", size);
        String after = "";
        if (place != null) {
            after = " AND b.created_at >= :place AND (b.created_at > :place OR b.id > :placeId)";
            params.addValue("place", place.createdAt()).addValue("placeId", place.bookingId());
        }
        List<LedgerPlace> places = jdbc.query("SELECT b.created_at, b.id FROM bookings b "
                + "WHERE b.status = 'CONFIRMED'" + made(scope, params) + after
                + " ORDER BY b.created_at, b.id LIMIT :size", params,
                (rs, n) -> new LedgerPlace(at(rs, "created_at"), uuid(rs, "id")));
        if (places.isEmpty()) {
            return new LedgerPage(List.of(), null);
        }
        Map<UUID, Booking> byId = bookings.findWithItemsByIdIn(places.stream().map(LedgerPlace::bookingId).toList())
                .stream().collect(Collectors.toMap(Booking::getId, Function.identity()));
        return new LedgerPage(places.stream().map(p -> byId.get(p.bookingId())).filter(Objects::nonNull).toList(),
                places.size() < size ? null : places.get(places.size() - 1));
    }

    // ---- booking questions ---------------------------------------------------------------

    /** Bookings that accepted one version of the event's terms. */
    public record TermsAccepted(int version, long bookings) {
    }

    /** Tickets on CONFIRMED bookings. */
    @Transactional(readOnly = true)
    public long countConfirmedTickets(ReportScope scope) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        Long count = jdbc.queryForObject("SELECT count(*) FROM bookings b JOIN booking_items i ON i.booking_id = b.id "
                + "WHERE b.status = 'CONFIRMED'" + made(scope, params), params, Long.class);
        return count == null ? 0 : count;
    }

    /** CONFIRMED bookings per terms version they accepted, newest version first. */
    @Transactional(readOnly = true)
    public List<TermsAccepted> termsAccepted(ReportScope scope) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return jdbc.query("SELECT b.terms_version, count(*) AS bookings FROM bookings b "
                + "WHERE b.status = 'CONFIRMED' AND b.terms_version IS NOT NULL"
                + " AND EXISTS (SELECT 1 FROM booking_items i WHERE i.booking_id = b.id)" + made(scope, params)
                + " GROUP BY b.terms_version ORDER BY b.terms_version DESC", params,
                (rs, n) -> new TermsAccepted(rs.getInt("terms_version"), rs.getLong("bookings")));
    }

    /**
     * Hands every ticket's sealed answers to {@code each} (the ticket's id, its
     * answers), newest booking first, a block at a time. Must run in a
     * transaction: without one the driver reads the whole result at once.
     */
    @Transactional(readOnly = true)
    public void forEachAnswers(ReportScope scope, BiConsumer<UUID, String> each) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        streaming.query("SELECT i.id, i.answers FROM bookings b JOIN booking_items i ON i.booking_id = b.id "
                + "WHERE b.status = 'CONFIRMED' AND i.answers IS NOT NULL" + made(scope, params)
                + " ORDER BY b.created_at DESC, i.id", params,
                rs -> {
                    each.accept(uuid(rs, "id"), rs.getString("answers"));
                });
    }

    // ---- the scope ------------------------------------------------------------------------

    /** " AND ..." for whose bookings and which events, and when they were made. */
    private static String made(ReportScope scope, MapSqlParameterSource params) {
        StringBuilder sql = new StringBuilder(owned(scope, params));
        if (scope.start() != null) {
            sql.append(" AND b.created_at >= :start");
            params.addValue("start", scope.start());
        }
        if (scope.end() != null) {
            sql.append(" AND b.created_at < :end");
            params.addValue("end", scope.end());
        }
        return sql.toString();
    }

    /** " AND ..." for whose bookings and which events. */
    private static String owned(ReportScope scope, MapSqlParameterSource params) {
        StringBuilder sql = new StringBuilder();
        if (scope.organizerUuid() != null) {
            sql.append(" AND b.tenant_user_uuid = :organizer");
            params.addValue("organizer", scope.organizerUuid());
        }
        if (scope.eventIds() != null) {
            // One array, not one parameter per event: a long series has hundreds of dates.
            sql.append(" AND b.event_id = ANY (CAST(:events AS uuid[]))");
            params.addValue("events", array(scope.eventIds()));
        }
        return sql.toString();
    }

    private static MapSqlParameterSource window(ReportScope scope) {
        return new MapSqlParameterSource("start", Objects.requireNonNull(scope.start(), "start"))
                .addValue("end", Objects.requireNonNull(scope.end(), "end"));
    }

    private static String array(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static LocalDateTime at(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    /** A sum: 0 when every value in it was null, or there was none. */
    private static BigDecimal money(ResultSet rs, String column) throws SQLException {
        BigDecimal value = rs.getBigDecimal(column);
        return value == null ? BigDecimal.ZERO : value;
    }
}
