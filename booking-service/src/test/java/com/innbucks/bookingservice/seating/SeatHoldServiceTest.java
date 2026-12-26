package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The request rules of keeping seats off sale (TIC-7), and who an organizer is told held a seat. */
class SeatHoldServiceTest {

    @Test
    void seatKeys_areTrimmed_deduplicatedIgnoringCase_andBounded() {
        assertThat(SeatHoldService.typedKeys(List.of(" N1:A:1 ", "n1:a:1", "VIP:T2"))).containsExactly("N1:A:1",
                "VIP:T2");
        assertThatThrownBy(() -> SeatHoldService.typedKeys(null)).isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("at least one seat");
        assertThatThrownBy(() -> SeatHoldService.typedKeys(Arrays.asList("N1:A:1", " ")))
                .hasMessageContaining("Every seat needs its key");
        List<String> many = new ArrayList<>();
        for (int i = 0; i <= SeatHoldService.MAX_SEATS; i++) {
            many.add("N1:A:" + i);
        }
        assertThatThrownBy(() -> SeatHoldService.typedKeys(many)).hasMessageContaining("at most 500");
    }

    @Test
    void aReason_isPlainText_oneLine_atMost200_andRequiredOnlyToHold() {
        assertThat(SeatHoldService.cleanReason(" Camera\n<i>position</i>‮ ", true)).isEqualTo("Camera position");
        assertThat(SeatHoldService.cleanReason("x".repeat(300), true)).hasSize(200);
        assertThatThrownBy(() -> SeatHoldService.cleanReason("  ", true)).hasMessageContaining("Say why");
        assertThat(SeatHoldService.cleanReason(null, false)).isNull();
    }

    @Test
    void aReasonOfAnyLength_isCleanedAtOnce() {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThat(SeatHoldService.cleanReason("<".repeat(1_000_000), true)).isEqualTo("<".repeat(200));
            assertThat(SeatHoldService.cleanReason("Camera " + "<b>".repeat(1_000_000), true)).startsWith("Camera");
        });
    }

    @Test
    void anOrganizer_seesYouOrInnBucks_staffSeeTheAccount() {
        UUID organizer = UUID.randomUUID();
        SeatingPlanEndpoints.Caller org = new SeatingPlanEndpoints.Caller(organizer, false, organizer.toString());
        SeatingPlanEndpoints.Caller staff = new SeatingPlanEndpoints.Caller(null, true, "ops@innbucks.co.zw");
        assertThat(SeatHoldDtos.who(organizer.toString(), org)).isEqualTo("You");
        assertThat(SeatHoldDtos.who("ops@innbucks.co.zw", org)).isEqualTo("InnBucks");
        assertThat(SeatHoldDtos.who("ops@innbucks.co.zw", staff)).isEqualTo("ops@innbucks.co.zw");
    }
}
