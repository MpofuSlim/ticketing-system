package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.dto.BookingAnswerDTO;
import com.innbucks.bookingservice.dto.CategoryBookingDTO;
import com.innbucks.bookingservice.dto.GuestListRequestDTO;
import com.innbucks.bookingservice.dto.TicketTypeBookingsDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.export.Csv;
import com.innbucks.bookingservice.repository.GuestListRows;
import com.innbucks.bookingservice.repository.GuestListRows.Filter;
import com.innbucks.bookingservice.repository.GuestListRows.SealedAnswers;
import com.innbucks.bookingservice.repository.GuestListRows.Search;
import com.innbucks.bookingservice.repository.GuestListRows.TypeTotals;
import com.innbucks.bookingservice.util.ReadInBlocks;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * An event's guest list: one row per ticket, for its organizer and InnBucks
 * staff. Whole, a page at a time, as a CSV file, or counted per ticket type.
 *
 * <p>An event keeps every ticket ever booked on it, lapsed holds included, so
 * a stadium's list is never in memory: it is read {@value #BLOCK} tickets at a
 * time while it is written out, with no transaction open in between.
 *
 * <p>An organizer reads their own events' alone, which is checked before
 * anything is read: here, or, for the file, by whoever sends it
 * ({@link #requireOwner}). {@code organizerUuid} is the caller's and is not
 * looked at when {@code staff} is true.
 */
@Service
public class GuestListService {

    /** Tickets in memory at a time while a whole list is written out. */
    static final int BLOCK = 500;

    static final int DEFAULT_PAGE_SIZE = 50;

    /** The most tickets a page of a ticket type's holds. */
    static final int MAX_TYPE_PAGE_SIZE = 100;

    /** The most tickets one file holds. A longer list is refused, never cut: it may be what the door works from. */
    static final int MAX_EXPORT_TICKETS = 100_000;

    private final GuestListRows rows;
    private final BookingService bookings;
    private final MarketTimeZone marketTimeZone;

    public GuestListService(GuestListRows rows, BookingService bookings, MarketTimeZone marketTimeZone) {
        this.rows = rows;
        this.bookings = bookings;
        this.marketTimeZone = marketTimeZone;
    }

    /** Every ticket of the event, oldest booking first, read while it is walked. */
    public Collection<CategoryBookingDTO> ofEvent(UUID eventId, @Nullable UUID organizerUuid, boolean staff) {
        requireOwner(eventId, organizerUuid, staff);
        return whole(Filter.event(eventId));
    }

    /** Every ticket of the ticket type, oldest booking first, read while it is walked. */
    public Collection<CategoryBookingDTO> ofTicketType(UUID categoryId, @Nullable UUID organizerUuid, boolean staff) {
        if (!staff) {
            // Only its bookings say whose ticket type it is. With none there is nothing to give away.
            UUID eventId = rows.eventOf(categoryId).orElse(null);
            if (eventId == null) {
                return List.of();
            }
            requireOwner(eventId, organizerUuid, false);
        }
        return whole(Filter.ticketType(categoryId));
    }

    private Collection<CategoryBookingDTO> whole(Filter filter) {
        return new ReadInBlocks<>(rows.ids(filter), BLOCK, this::read);
    }

    private List<CategoryBookingDTO> read(List<UUID> ids) {
        return rows.load(ids).stream().map(bookings::guestListRow).toList();
    }

    /** One page of the event's tickets, newest booking first; {@code wanted} null = the first, of everything. */
    public Page<CategoryBookingDTO> page(UUID eventId, @Nullable GuestListRequestDTO wanted,
                                         @Nullable UUID organizerUuid, boolean staff) {
        requireOwner(eventId, organizerUuid, staff);
        PageRequest page = PageRequest.of(wanted == null || wanted.page() == null ? 0 : wanted.page(),
                wanted == null || wanted.size() == null ? DEFAULT_PAGE_SIZE : wanted.size());
        Filter filter = wanted == null ? Filter.event(eventId)
                : new Filter(eventId, wanted.categoryId(), wanted.status(), Search.of(wanted.search()));
        long tickets = rows.count(filter);
        List<UUID> ids = page.getOffset() >= tickets ? List.of()
                : rows.pageOfIds(filter, page.getOffset(), page.getPageSize());
        return new PageImpl<>(read(ids), page, tickets);
    }

    // ---- per ticket type ----------------------------------------------------------------

    /**
     * The event's ticket types that have ever been booked, counted and added
     * up, each with the same page of its tickets, newest booking first.
     */
    public List<TicketTypeBookingsDTO> ticketTypes(UUID eventId, int page, int size, @Nullable UUID organizerUuid,
                                                   boolean staff) {
        requireOwner(eventId, organizerUuid, staff);
        int pageSize = Math.clamp(size, 1, MAX_TYPE_PAGE_SIZE);
        Map<UUID, List<TypeTotals>> totals = rows.totals(eventId).stream()
                .collect(Collectors.groupingBy(TypeTotals::categoryId, LinkedHashMap::new, Collectors.toList()));
        Map<UUID, List<UUID>> ids = rows.pageOfIdsByTicketType(eventId, (long) Math.max(page, 0) * pageSize, pageSize);

        Map<UUID, List<CategoryBookingDTO>> items = new LinkedHashMap<>();
        forEachBlock(ids.values().stream().flatMap(List::stream).toList(), block -> read(block)
                .forEach(t -> items.computeIfAbsent(t.getCategoryId(), k -> new ArrayList<>()).add(t)));
        return totals.entrySet().stream()
                .map(e -> ticketType(e.getKey(), e.getValue(), items.getOrDefault(e.getKey(), List.of())))
                .toList();
    }

    private TicketTypeBookingsDTO ticketType(UUID categoryId, List<TypeTotals> perCurrency,
                                             List<CategoryBookingDTO> items) {
        String cell = bookings.cellCurrency();
        Map<String, TicketTypeBookingsDTO.Revenue> revenue = new TreeMap<>(ReportCurrencies.order(cell));
        LocalDateTime last = null;
        for (TypeTotals t : perCurrency) {
            if (t.pending() + t.paid() > 0) {
                revenue.merge(ReportCurrencies.normalize(t.currency(), cell),
                        new TicketTypeBookingsDTO.Revenue(ReportCurrencies.normalize(t.currency(), cell), t.pending(),
                                t.paid(), t.pendingRevenue(), t.paidRevenue()),
                        (a, b) -> new TicketTypeBookingsDTO.Revenue(a.currency(),
                                a.pendingTickets() + b.pendingTickets(), a.paidTickets() + b.paidTickets(),
                                a.pending().add(b.pending()), a.paid().add(b.paid())));
            }
            if (last == null || t.lastBookedAt() != null && t.lastBookedAt().isAfter(last)) {
                last = t.lastBookedAt();
            }
        }
        return new TicketTypeBookingsDTO(categoryId, sum(perCurrency, TypeTotals::tickets),
                sum(perCurrency, TypeTotals::pending), sum(perCurrency, TypeTotals::paid),
                sum(perCurrency, TypeTotals::cancelled), sum(perCurrency, TypeTotals::pendingPlaces),
                sum(perCurrency, TypeTotals::paidPlaces), last, List.copyOf(revenue.values()), items);
    }

    private static long sum(List<TypeTotals> of, ToLongFunction<TypeTotals> figure) {
        return of.stream().mapToLong(figure).sum();
    }

    // ---- the file --------------------------------------------------------------------------

    /**
     * Writes the event's guest list as CSV, one row per ticket, oldest booking
     * first, with a column for each booking question that was answered.
     *
     * @throws ApiProblemException 400 {@code EXPORT_TOO_LARGE}, before anything is written
     */
    public void writeCsv(UUID eventId, @Nullable UUID categoryId, @Nullable Booking.BookingStatus status,
                         Appendable out) throws IOException {
        Filter filter = new Filter(eventId, categoryId, status, null);
        long tickets = rows.count(filter);
        if (tickets > MAX_EXPORT_TICKETS) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, OrganizerReportService.EXPORT_TOO_LARGE,
                    String.format(Locale.ROOT, "This export has %,d tickets and one file holds at most %,d. Choose "
                            + "one ticket type or one status.", tickets, MAX_EXPORT_TICKETS),
                    Map.of("tickets", tickets, "maxTickets", MAX_EXPORT_TICKETS));
        }
        Map<UUID, String> questions = questions(filter);

        out.append("confirmationNumber,status,bookedAt,customerName,phoneNumber,userEmail,holderName,attendeePhone,"
                + "attendeeEmail,ticketType,priceTier,fare,seat,gate,assignedNumber,ticketNumber,price,currency,"
                + "promoCode,discountAmount,paymentMethod,addOns,soldBy");
        for (String question : questions.values()) {
            out.append(',').append(Csv.cell(question));
        }
        out.append('\n');
        for (CategoryBookingDTO ticket : whole(filter)) {
            out.append(line(ticket, questions.keySet()));
        }
    }

    /** The questions answered on these tickets, in the order first answered, each as it was last asked. */
    private Map<UUID, String> questions(Filter filter) {
        Map<UUID, String> labels = new LinkedHashMap<>();
        forEachBlock(rows.answeredIds(filter), block -> {
            Map<UUID, String> sealed = rows.sealedAnswers(block).stream()
                    .collect(Collectors.toMap(SealedAnswers::ticketId, SealedAnswers::answers));
            block.stream().filter(sealed::containsKey)
                    .flatMap(id -> bookings.openAnswers(id, sealed.get(id)).stream())
                    .filter(a -> a.getQuestionId() != null)
                    .forEach(a -> labels.put(a.getQuestionId(), a.getLabel()));
        });
        return labels;
    }

    private String line(CategoryBookingDTO t, Collection<UUID> questions) {
        List<Object> cells = new ArrayList<>();
        cells.add(t.getConfirmationNumber());
        cells.add(t.getStatus());
        cells.add(bookedAt(t));
        cells.add(t.getCustomerName());
        cells.add(t.getPhoneNumber());
        cells.add(t.getUserEmail());
        cells.add(t.getHolderName());
        cells.add(t.getAttendeePhone());
        cells.add(t.getAttendeeEmail());
        cells.add(t.getCategoryName());
        cells.add(t.getPriceTierName());
        cells.add(t.getFareName());
        cells.add(t.getSeatLabel());
        cells.add(t.getGateLabel());
        cells.add(t.getAssignedNumber());
        cells.add(t.getTicketNumber());
        cells.add(plain(t.getPriceAtBooking()));
        cells.add(t.getCurrency());
        cells.add(t.getPromoCode());
        cells.add(t.getPromoCode() == null ? null : plain(t.getDiscountAmount()));
        cells.add(t.getPaymentMethodLabel());
        cells.add(t.getAddOns().stream().map(BookingAddOnDTO::getName).collect(Collectors.joining("; ")));
        cells.add(t.getSoldBy());
        if (!questions.isEmpty()) {
            Map<UUID, String> answers = new LinkedHashMap<>();
            for (BookingAnswerDTO a : t.getAnswers()) {
                answers.put(a.getQuestionId(), a.getValue());
            }
            questions.forEach(q -> cells.add(answers.get(q)));
        }
        return cells.stream().map(Csv::cell).collect(Collectors.joining(",")) + "\n";
    }

    /** At the market's clock, as every time a person reads: {@code 2026-05-02T17:45:00+02:00}. */
    private String bookedAt(CategoryBookingDTO t) {
        return t.getBookedAt() == null ? null : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                marketTimeZone.atMarketFromUtc(t.getBookedAt().truncatedTo(ChronoUnit.SECONDS)));
    }

    private static String plain(@Nullable BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    // ---- shared ------------------------------------------------------------------------------

    /** 403 unless the caller is staff or organizes the event. */
    public void requireOwner(UUID eventId, @Nullable UUID organizerUuid, boolean staff) {
        if (!staff) {
            bookings.requireEventOwnership(eventId, organizerUuid);
        }
    }

    private static void forEachBlock(List<UUID> ids, Consumer<List<UUID>> each) {
        for (int from = 0; from < ids.size(); from += BLOCK) {
            each.accept(ids.subList(from, Math.min(ids.size(), from + BLOCK)));
        }
    }
}
