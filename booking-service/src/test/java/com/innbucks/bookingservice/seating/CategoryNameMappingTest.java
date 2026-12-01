package com.innbucks.bookingservice.seating;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CategoryNameMappingTest {

    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID kids = UUID.randomUUID();
    private final UUID dateVip = UUID.randomUUID();
    private final UUID dateGeneral = UUID.randomUUID();
    private final UUID dateKidsA = UUID.randomUUID();
    private final UUID dateKidsB = UUID.randomUUID();

    @Test
    void mapsByName_inAnyCase_andLeavesOutWhatTheDateLacksOrHasTwice() {
        Map<UUID, String> template = new LinkedHashMap<>();
        template.put(vip, "VIP");
        template.put(general, " General ");
        template.put(kids, "Kids");
        Map<UUID, String> date = new LinkedHashMap<>();
        date.put(dateVip, "vip");
        date.put(dateGeneral, "General");
        date.put(dateKidsA, "Kids");
        date.put(dateKidsB, "KIDS");

        Map<UUID, UUID> mapped = CategoryNameMapping.byName(template, date);

        assertThat(mapped).containsExactly(Map.entry(vip, dateVip), Map.entry(general, dateGeneral));
        assertThat(CategoryNameMapping.unmappedNames(template, mapped)).containsExactly("Kids");
        assertThat(CategoryNameMapping.missing(CategoryNameMapping.unmappedNames(template, mapped)).getErrorCode())
                .isEqualTo(SeatingPlanService.TICKET_TYPES_DIFFER);
    }
}
