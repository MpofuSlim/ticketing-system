package com.innbucks.bookingservice.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The email typed on a booking is refused only when it could not be stored (bookings.user_email, 255). */
class CreateBookingRequestEmailTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void anEmailTooLongToStore_isRefusedByName() {
        assertThat(validator.validate(booking("a".repeat(244) + "@example.com")))
                .singleElement().satisfies(problem -> {
                    assertThat(problem.getPropertyPath()).hasToString("userEmail");
                    assertThat(problem.getMessage()).isEqualTo("Email must be at most 255 characters");
                });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "alice@example.com", "alice@", "not an email"})
    void anyOther_isTakenAsItAlwaysWas(String email) {
        assertThat(validator.validate(booking(email))).isEmpty();
        assertThat(validator.validate(booking("a".repeat(243) + "@example.com"))).isEmpty();
    }

    private static CreateBookingRequestDTO booking(String email) {
        CreateBookingRequestDTO.SeatItemRequest seat = new CreateBookingRequestDTO.SeatItemRequest();
        seat.setCategoryId(UUID.randomUUID());
        CreateBookingRequestDTO request = new CreateBookingRequestDTO();
        request.setEventId(UUID.randomUUID());
        request.setUserEmail(email);
        request.setSeats(List.of(seat));
        return request;
    }
}
