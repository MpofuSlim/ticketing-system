package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TIC-45: which events have a published seating plan, for event-service's {@code seatingMap}. */
class SeatingPlanInternalControllerTest {

    private final SeatingPlanService service = mock(SeatingPlanService.class);
    private final SeatingPlanRepository plans = mock(SeatingPlanRepository.class);

    private SeatingPlanInternalController controller(boolean seatingEnabled) {
        return new SeatingPlanInternalController(service, plans, "token", seatingEnabled);
    }

    @Test
    void listsOnlyPublishedPlans_withTheirMapVersion() {
        UUID published = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        when(plans.findByEventIdIn(any())).thenReturn(List.of(
                SeatingPlan.builder().eventId(published).layoutVersionId(version)
                        .status(SeatingPlanStatus.PUBLISHED).build(),
                SeatingPlan.builder().eventId(draft).layoutVersionId(UUID.randomUUID())
                        .status(SeatingPlanStatus.DRAFT).build()));

        var body = controller(true).published(List.of(published, draft, UUID.randomUUID()), "token").getBody();

        assertThat(body.getData()).containsExactly(new SeatingPlanDtos.PublishedMap(published, version));
    }

    @Test
    void aWrongToken_is401_seatSalesOff_isEmpty_andAtMost100Ids() {
        assertThat(controller(true).published(List.of(UUID.randomUUID()), "wrong").getStatusCode().value())
                .isEqualTo(401);

        assertThat(controller(false).published(List.of(UUID.randomUUID()), "token").getBody().getData()).isEmpty();
        assertThat(controller(true).published(null, "token").getBody().getData()).isEmpty();
        verify(plans, never()).findByEventIdIn(any());

        List<UUID> tooMany = new ArrayList<>();
        for (int i = 0; i <= SeatingPlanInternalController.MAX_EVENT_IDS; i++) {
            tooMany.add(UUID.randomUUID());
        }
        assertThatThrownBy(() -> controller(true).published(tooMany, "token"))
                .isInstanceOf(BadRequestException.class);
    }
}
