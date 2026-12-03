package com.innbucks.bookingservice.queue;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** Where a buyer stands in an event's on-sale queue (TIC-52). Absent fields do not apply to the status. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "QueueStanding")
public record QueueStandingDTO(
        @Schema(example = "WAITING", description = "WAITING_FOR_OPEN (the queue opens at opensAt), WAITING (in "
                + "line: position and estimatedWaitSeconds), ADMITTED (your turn: admissionPass, book before "
                + "passExpiresAt) or PASS_EXPIRED (your turn ended: join again).")
        String status,
        @Schema(example = "2026-12-10T09:00:00+02:00", description = "WAITING_FOR_OPEN only: when the queue opens.")
        LocalDateTime opensAt,
        @Schema(example = "1532", description = "WAITING only: your place in line, 1 = next.")
        Long position,
        @Schema(example = "307", description = "WAITING only: about how long until your turn, in seconds.")
        Long estimatedWaitSeconds,
        @Schema(example = "30", description = "Ask again no sooner than this many seconds. Absent once admitted.")
        Integer pollAfterSeconds,
        @Schema(example = "3f1c2b4a5d6e4f708a91b2c3d4e5f607", description = "On joining only: keep it, and send "
                + "it as X-Queue-Token to check your place. It is your place in line: never put it in a URL.")
        String queueToken,
        @Schema(example = "9c8b7a6f5e4d3c2b1a09f8e7d6c5b4a3", description = "ADMITTED only: send it as "
                + "X-Admission-Pass on POST /bookings, with the same phone number. Never put it in a URL.")
        String admissionPass,
        @Schema(example = "2026-12-10T09:42:00+02:00", description = "ADMITTED only: book before this.")
        LocalDateTime passExpiresAt) {

    static QueueStandingDTO of(QueueService.Standing s) {
        return new QueueStandingDTO(s.status(), s.opensAt(), s.position(), s.estimatedWaitSeconds(),
                s.pollAfterSeconds(), s.queueToken(), s.admissionPass(), s.passExpiresAt());
    }
}
