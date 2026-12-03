package com.innbucks.bookingservice.queue;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** POST /bookings/queue/{eventId} (TIC-52). */
@Schema(name = "JoinQueueRequest")
public record JoinQueueRequestDTO(
        @NotBlank(message = "Please provide your phone number.")
        @Size(max = 32, message = "That phone number is too long.")
        @Schema(example = "+263772000000", requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Required. The phone number you will book with: the admission pass works only "
                        + "with it.")
        String phoneNumber) {
}
