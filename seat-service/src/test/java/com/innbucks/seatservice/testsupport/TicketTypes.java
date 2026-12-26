package com.innbucks.seatservice.testsupport;

import com.innbucks.seatservice.client.BookingServiceClient.TicketTypeBookings;
import com.innbucks.seatservice.client.BookingServiceClient.TicketTypeBookings.Revenue;
import com.innbucks.seatservice.dto.CategoryBookingDTO;
import com.innbucks.seatservice.dto.CategoryBookingDTO.BookingStatus;
import org.mockito.stubbing.Answer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** booking-service's ticket types, worked out from the tickets a test has: its own tests pin that it answers so. */
public final class TicketTypes {

    private static final String CELL = "USD";

    private TicketTypes() {
    }

    /** For {@code when(client.fetchTicketTypes(...))}: the page asked for of these tickets' types. */
    public static Answer<Optional<List<TicketTypeBookings>>> of(CategoryBookingDTO... tickets) {
        return call -> Optional.of(List.of(tickets).stream()
                .collect(Collectors.groupingBy(CategoryBookingDTO::getCategoryId)).values().stream()
                .map(ofOneType -> type(ofOneType, call.<Integer>getArgument(1), call.<Integer>getArgument(2)))
                .toList());
    }

    private static TicketTypeBookings type(List<CategoryBookingDTO> tickets, int page, int size) {
        long pending = count(tickets, BookingStatus.PENDING);
        long paid = count(tickets, BookingStatus.CONFIRMED);
        Map<String, List<CategoryBookingDTO>> byCurrency = tickets.stream()
                .filter(t -> t.getStatus() != BookingStatus.CANCELLED)
                .collect(Collectors.groupingBy(t -> Objects.requireNonNullElse(t.getCurrency(), CELL),
                        () -> new TreeMap<>(Comparator.<String, Boolean>comparing(c -> !c.equals(CELL))
                                .thenComparing(Comparator.naturalOrder())), Collectors.toList()));
        List<Revenue> revenue = new ArrayList<>();
        byCurrency.forEach((currency, of) -> revenue.add(new Revenue(currency, count(of, BookingStatus.PENDING),
                count(of, BookingStatus.CONFIRMED), sum(of, BookingStatus.PENDING),
                sum(of, BookingStatus.CONFIRMED))));
        LocalDateTime last = tickets.stream().map(CategoryBookingDTO::getBookedAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        List<CategoryBookingDTO> items = tickets.stream().sorted(Comparator.comparing(
                        CategoryBookingDTO::getBookedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .skip((long) page * size).limit(size).toList();
        return new TicketTypeBookings(tickets.get(0).getCategoryId(), tickets.size(), pending, paid,
                count(tickets, BookingStatus.CANCELLED), pending, paid, last, revenue, items);
    }

    private static long count(List<CategoryBookingDTO> tickets, BookingStatus status) {
        return tickets.stream().filter(t -> t.getStatus() == status).count();
    }

    private static BigDecimal sum(List<CategoryBookingDTO> tickets, BookingStatus status) {
        return tickets.stream().filter(t -> t.getStatus() == status).map(CategoryBookingDTO::getPriceAtBooking)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
