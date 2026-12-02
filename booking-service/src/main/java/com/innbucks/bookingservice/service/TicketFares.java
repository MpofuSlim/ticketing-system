package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Fares bought with a ticket (seat-service V13, booking-service V46, TIC-75).
 *
 * <ul>
 *   <li>{@link #resolve} runs before anything is held: each ticket's
 *       {@code fareType} must be one its category offers (400
 *       {@value #FARES_INVALID}, every problem named at once), and every
 *       infant on a lap needs another ticket in the booking (400
 *       {@value #INFANT_NEEDS_ADULT}).</li>
 *   <li>{@link #priceOf} prices a fare from the price after the tier: FIXED is
 *       the amount (never above that price), PERCENT a share of it rounded
 *       half-up to the cent and never below 0.01, INFANT 0.00. A promo code
 *       then applies, except to an infant, who pays nothing.</li>
 * </ul>
 *
 * <p>The pricing rule exists twice, on purpose: here (what is charged) and in
 * seat-service's {@code CategoryFares.priceOf} (what the listing shows).
 * Change them together.
 */
public final class TicketFares {

    public static final String FARES_INVALID = "FARES_INVALID";
    public static final String INFANT_NEEDS_ADULT = "INFANT_NEEDS_ADULT";
    static final String FARES_INVALID_MESSAGE = "Please check the fares you chose.";
    static final String UNKNOWN_FARE = "Unknown fare. Use CHILD, CONCESSION, DISABILITY or INFANT.";
    static final String NOT_OFFERED = "This ticket type doesn't offer this fare.";
    static final String INFANT_NO_ADD_ONS = "An infant on a lap has no add-ons.";
    static final String INFANT_NO_SEAT = "An infant on a lap takes no seat: leave out sectionCode and seatKey.";

    private static final Set<String> TYPES = Set.of("CHILD", "CONCESSION", "DISABILITY", BookingItem.INFANT_FARE);
    private static final BigDecimal CENT = new BigDecimal("0.01");

    private TicketFares() {
    }

    /** One ticket's fare as bought: its type, its name and its terms. */
    public record Fare(String type, String name, String priceMode, BigDecimal amount, Integer percent) {

        public boolean infant() {
            return BookingItem.INFANT_FARE.equals(type);
        }

        /** Whether the ticket takes a seat or a place in its category's stock. */
        public boolean takesPlace() {
            return !infant();
        }
    }

    /** Whether ticket {@code fare} (null = standard) takes a place. */
    public static boolean takesPlace(Fare fare) {
        return fare == null || fare.takesPlace();
    }

    /**
     * Each ticket's fare, in request order; null for a ticket at the standard
     * fare. Refuses before anything is held.
     */
    public static List<Fare> resolve(List<CreateBookingRequestDTO.SeatItemRequest> seats,
                                     Map<UUID, CategoryLookupDTO> categoryById) {
        Map<String, String> problems = new LinkedHashMap<>();
        List<Fare> fares = new ArrayList<>(seats.size());
        int infants = 0;
        for (int i = 0; i < seats.size(); i++) {
            CreateBookingRequestDTO.SeatItemRequest seat = seats.get(i);
            String key = "seats[" + i + "].fareType";
            String asked = seat.getFareType() == null ? null : seat.getFareType().trim().toUpperCase(Locale.ROOT);
            if (asked == null || asked.isEmpty()) {
                fares.add(null);
                continue;
            }
            if (!TYPES.contains(asked)) {
                problems.put(key, UNKNOWN_FARE);
                fares.add(null);
                continue;
            }
            CategoryLookupDTO category = categoryById.get(seat.getCategoryId());
            CategoryLookupDTO.Fare offered = category == null || category.getFares() == null ? null
                    : category.getFares().stream().filter(f -> asked.equalsIgnoreCase(f.getFareType()))
                            .findFirst().orElse(null);
            if (offered == null) {
                problems.put(key, NOT_OFFERED);
                fares.add(null);
                continue;
            }
            Fare fare = new Fare(asked, offered.getName(), offered.getPriceMode(), offered.getAmount(),
                    offered.getPercent());
            if (fare.infant()) {
                infants++;
                if (seat.getAddOnIds() != null && !seat.getAddOnIds().isEmpty()) {
                    problems.put("seats[" + i + "].addOnIds", INFANT_NO_ADD_ONS);
                }
                if (notBlank(seat.getSectionCode()) || notBlank(seat.getSeatKey())) {
                    problems.put("seats[" + i + "].seatKey", INFANT_NO_SEAT);
                }
            }
            fares.add(fare);
        }
        if (!problems.isEmpty()) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, FARES_INVALID, FARES_INVALID_MESSAGE,
                    Map.<String, Object>of("fares", problems));
        }
        int others = seats.size() - infants;
        if (infants > others) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, INFANT_NEEDS_ADULT,
                    "Each infant on a lap needs another ticket in the same booking: " + infants
                            + (infants == 1 ? " infant, " : " infants, ") + others
                            + (others == 1 ? " other ticket." : " other tickets."),
                    Map.<String, Object>of("infants", infants, "otherTickets", others));
        }
        return fares;
    }

    /**
     * What a ticket at {@code fare} pays, from {@code base} (the category's
     * price after its tier). Null fare = the standard fare = {@code base}.
     */
    public static BigDecimal priceOf(Fare fare, BigDecimal base) {
        if (fare == null) {
            return base;
        }
        if (fare.infant()) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);
        }
        if (base == null) {
            return null;
        }
        if ("FIXED".equalsIgnoreCase(fare.priceMode())) {
            return fare.amount() == null ? base : fare.amount().min(base).setScale(2, RoundingMode.HALF_UP);
        }
        if (fare.percent() == null) {
            return base;
        }
        BigDecimal share = base.multiply(BigDecimal.valueOf(fare.percent())).divide(BigDecimal.valueOf(100), 2,
                RoundingMode.HALF_UP);
        return base.signum() > 0 && share.compareTo(CENT) < 0 ? CENT : share;
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }
}
