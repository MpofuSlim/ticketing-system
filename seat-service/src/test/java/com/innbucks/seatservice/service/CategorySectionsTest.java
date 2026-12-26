package com.innbucks.seatservice.service;

import com.innbucks.seatservice.dto.SectionSeatConfigDTO;
import com.innbucks.seatservice.entity.SeatCategorySection;
import com.innbucks.seatservice.exception.ConflictException;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.repository.SeatCategorySectionRepository;
import com.innbucks.seatservice.repository.SeatRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A ticket type's sections: one row each, and how many an event may have. */
class CategorySectionsTest {

    private static final String IMAGE = "https://cdn.example.com/box.png";

    private final SeatCategoryRepository categories = mock(SeatCategoryRepository.class);
    private final SeatCategorySectionRepository rows = mock(SeatCategorySectionRepository.class);
    private final SeatRepository seats = mock(SeatRepository.class);
    private final CategorySections sections = new CategorySections(categories, rows, seats);

    private static SeatCategorySection row(UUID category, int position, String label, int seatCount, String image) {
        return SeatCategorySection.builder().id(UUID.randomUUID()).categoryId(category).position(position)
                .label(label).seatCount(seatCount).imageUrl(image).build();
    }

    private static SeatRepository.SectionCount counted(UUID category, String label, long seatCount) {
        return new SeatRepository.SectionCount() {
            @Override public UUID getCategoryId() { return category; }
            @Override public String getSectionLabel() { return label; }
            @Override public Long getSeatCount() { return seatCount; }
            @Override public String getImageUrl() { return null; }
        };
    }

    private static SectionSeatConfigDTO section(String label, int seatCount, String image) {
        return CategorySections.section(label, seatCount, image);
    }

    @Test
    void sections_comeBackPerTicketType_inTheirOrder_fromOneQuery() {
        UUID vip = UUID.randomUUID();
        UUID general = UUID.randomUUID();
        when(rows.findByCategoryIdInOrderByCategoryIdAscPositionAsc(List.of(vip, general))).thenReturn(List.of(
                row(vip, 0, "STAND", 5, null), row(vip, 1, "BOX", 3, IMAGE), row(general, 0, "FLOOR", 100, null)));

        assertThat(sections.of(List.of(vip, general)))
                .containsEntry(vip, List.of(section("STAND", 5, null), section("BOX", 3, IMAGE)))
                .containsEntry(general, List.of(section("FLOOR", 100, null)));

        verifyNoInteractions(seats);
    }

    @Test
    void aTicketTypeWithNoSectionRows_isCountedFromItsSeatRows_andOnlyThatOneIsAsked() {
        UUID since = UUID.randomUUID();
        UUID byTheImageBefore = UUID.randomUUID();
        UUID empty = UUID.randomUUID();
        when(rows.findByCategoryIdInOrderByCategoryIdAscPositionAsc(anyCollection()))
                .thenReturn(List.of(row(since, 0, "A", 2, null)));
        when(seats.countSections(List.of(byTheImageBefore, empty)))
                .thenReturn(List.of(counted(byTheImageBefore, "B", 4), counted(byTheImageBefore, "A", 3)));

        assertThat(sections.of(List.of(since, byTheImageBefore, empty)))
                .containsOnlyKeys(since, byTheImageBefore)
                .containsEntry(byTheImageBefore, List.of(section("B", 4, null), section("A", 3, null)));
    }

    @Test
    void noTicketTypes_askNothing() {
        assertThat(sections.of(List.of())).isEmpty();
        verifyNoInteractions(rows, seats);
    }

    @Test
    @SuppressWarnings("unchecked")
    void save_writesOneRowASection_whateverItsSize() {
        UUID id = UUID.randomUUID();

        sections.save(id, List.of(section("STAND", 100_000, null), section("BOX", 3, IMAGE)));

        ArgumentCaptor<List<SeatCategorySection>> saved = ArgumentCaptor.forClass(List.class);
        verify(rows).saveAll(saved.capture());
        assertThat(saved.getValue()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("id")
                .containsExactly(row(id, 0, "STAND", 100_000, null), row(id, 1, "BOX", 3, IMAGE));
        verifyNoInteractions(seats);
    }

    @Test
    void anEventHasRoom_forAHundredTicketTypes_andFiveHundredSections() {
        UUID event = UUID.randomUUID();
        when(categories.countByEventIdAndDeletedFalse(event)).thenReturn(99L);
        when(rows.countOnEvent(event)).thenReturn(470L);

        assertThatCode(() -> sections.requireRoom(event, 30)).doesNotThrowAnyException();
        assertThatThrownBy(() -> sections.requireRoom(event, 31)).isInstanceOf(ConflictException.class)
                .hasMessage("This event's ticket types already have 470 sections. Adding 31 more would pass the most "
                        + "an event can have, which is 500.");

        when(categories.countByEventIdAndDeletedFalse(event)).thenReturn(100L);
        assertThatThrownBy(() -> sections.requireRoom(event, 1)).isInstanceOf(ConflictException.class)
                .hasMessage("This event already has 100 ticket types, and an event can have at most 100.");
    }
}
