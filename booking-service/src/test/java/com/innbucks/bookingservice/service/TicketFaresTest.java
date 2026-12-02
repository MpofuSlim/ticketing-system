package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketFaresTest {

    private final UUID category = UUID.randomUUID();
    private final Map<UUID, CategoryLookupDTO> categories = Map.of(category, CategoryLookupDTO.builder()
            .seatCategoryId(category).name("Standard").price(new BigDecimal("25.00"))
            .fares(List.of(
                    CategoryLookupDTO.Fare.builder().fareType("CHILD").name("Child").priceMode("PERCENT")
                            .percent(50).build(),
                    CategoryLookupDTO.Fare.builder().fareType("DISABILITY").name("Disability").priceMode("FIXED")
                            .amount(new BigDecimal("30.00")).build(),
                    CategoryLookupDTO.Fare.builder().fareType("INFANT").name("Infant on a lap").build()))
            .build());

    private CreateBookingRequestDTO.SeatItemRequest seat(String fare) {
        CreateBookingRequestDTO.SeatItemRequest s = new CreateBookingRequestDTO.SeatItemRequest();
        s.setCategoryId(category);
        s.setFareType(fare);
        return s;
    }

    private static TicketFares.Fare fare(String type, String mode, String amount, Integer percent) {
        return new TicketFares.Fare(type, type, mode, amount == null ? null : new BigDecimal(amount), percent);
    }

    @Test
    void aFareIsPricedFromThePriceAfterTheTier() {
        BigDecimal earlyBird = new BigDecimal("15.00");
        assertThat(TicketFares.priceOf(null, earlyBird)).isEqualByComparingTo("15.00");
        assertThat(TicketFares.priceOf(fare("CHILD", "PERCENT", null, 50), earlyBird)).isEqualByComparingTo("7.50");
        // FIXED never costs more than the ticket it replaces.
        assertThat(TicketFares.priceOf(fare("CONCESSION", "FIXED", "18.00", null), earlyBird))
                .isEqualByComparingTo("15.00");
        assertThat(TicketFares.priceOf(fare("CONCESSION", "FIXED", "12.00", null), earlyBird))
                .isEqualByComparingTo("12.00");
        // Half-up to the cent, and never below a cent.
        assertThat(TicketFares.priceOf(fare("CHILD", "PERCENT", null, 33), new BigDecimal("10.05")))
                .isEqualByComparingTo("3.32");
        assertThat(TicketFares.priceOf(fare("CHILD", "PERCENT", null, 1), new BigDecimal("0.10")))
                .isEqualByComparingTo("0.01");
        assertThat(TicketFares.priceOf(fare("INFANT", null, null, null), earlyBird)).isEqualByComparingTo("0.00");
    }

    @Test
    void resolve_readsEachTicketsFare_inAnyLetterCase() {
        List<TicketFares.Fare> fares = TicketFares.resolve(
                List.of(seat(null), seat(" child "), seat("Infant"), seat("")), categories);
        assertThat(fares.get(0)).isNull();
        assertThat(fares.get(1).type()).isEqualTo("CHILD");
        assertThat(fares.get(1).name()).isEqualTo("Child");
        assertThat(fares.get(2).infant()).isTrue();
        assertThat(fares.get(2).takesPlace()).isFalse();
        assertThat(fares.get(3)).isNull();
    }

    @Test
    void resolve_namesEveryProblemAtOnce() {
        CreateBookingRequestDTO.SeatItemRequest infantWithExtras = seat("INFANT");
        infantWithExtras.setAddOnIds(List.of(UUID.randomUUID()));
        infantWithExtras.setSeatKey("L:3");
        assertThatThrownBy(() -> TicketFares.resolve(
                List.of(seat(null), seat(null), seat("STUDENT"), seat("CONCESSION"), infantWithExtras), categories))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(TicketFares.FARES_INVALID);
                    @SuppressWarnings("unchecked")
                    Map<String, String> problems = (Map<String, String>) e.getExtra().get("fares");
                    assertThat(problems).containsEntry("seats[2].fareType", TicketFares.UNKNOWN_FARE)
                            .containsEntry("seats[3].fareType", TicketFares.NOT_OFFERED)
                            .containsEntry("seats[4].addOnIds", TicketFares.INFANT_NO_ADD_ONS)
                            .containsEntry("seats[4].seatKey", TicketFares.INFANT_NO_SEAT);
                });
    }

    @Test
    void anInfantNeedsAnotherTicket_oneEach() {
        assertThat(TicketFares.resolve(List.of(seat(null), seat("INFANT")), categories)).hasSize(2);
        assertThat(TicketFares.resolve(List.of(seat("CHILD"), seat("INFANT")), categories)).hasSize(2);
        assertThatThrownBy(() -> TicketFares.resolve(List.of(seat(null), seat("INFANT"), seat("INFANT")), categories))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(TicketFares.INFANT_NEEDS_ADULT));
    }

    @Test
    void theTicketNamesItsFare_andAnInfantSitsOnALap() {
        BookingItem child = BookingItem.builder().categoryName("VIP").priceTierName("Early bird")
                .fareType("CHILD").fareName("Child").build();
        assertThat(child.ticketTypeLabel()).isEqualTo("VIP, Child (Early bird)");
        BookingItem infant = BookingItem.builder().categoryName("Standard").fareType("INFANT")
                .fareName("Infant on a lap").placeTaken(false).rowLabel("LAP").seatNumber(3).build();
        assertThat(infant.ticketTypeLabel()).isEqualTo("Standard, Infant on a lap");
        assertThat(infant.placeText()).isEqualTo("On a lap");
        assertThat(infant.takesPlace()).isFalse();
        assertThat(BookingItem.builder().categoryName("VIP").build().takesPlace()).isTrue();
        assertThat(TicketDeliveryService.placeCaption(child)).isEqualTo(", Child");
        assertThat(TicketDeliveryService.placeCaption(BookingItem.builder().categoryName("VIP").build())).isEmpty();
    }
}
