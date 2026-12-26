package com.innbucks.seatservice.service;

import com.innbucks.seatservice.dto.SectionSeatConfigDTO;
import com.innbucks.seatservice.entity.SeatCategorySection;
import com.innbucks.seatservice.exception.ConflictException;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.repository.SeatCategorySectionRepository;
import com.innbucks.seatservice.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The sections of each ticket type (V15): how many seats, under which label,
 * with which image. One row a section, whatever its size, so the cost of a
 * ticket type, and of the copy a series puts on each of its dates, does not
 * depend on how many seats it has.
 */
@Component
@RequiredArgsConstructor
public class CategorySections {

    /**
     * How much one event may hold. A venue's map has at most 500 sections, and
     * an event a handful of ticket types; every date of a series carries its
     * own copy of all of them.
     */
    public static final int MAX_CATEGORIES_PER_EVENT = 100;
    public static final int MAX_SECTIONS_PER_EVENT = 500;

    private final SeatCategoryRepository categoryRepository;
    private final SeatCategorySectionRepository sectionRepository;
    private final SeatRepository seatRepository;

    /**
     * Each ticket type's sections in the order they were listed, in one query.
     * A ticket type with none is absent. One that has no section rows was made
     * by the image before V15 while this one was being rolled out: its
     * sections are counted from its seat rows, as they were then.
     */
    public Map<UUID, List<SectionSeatConfigDTO>> of(Collection<UUID> categoryIds) {
        Map<UUID, List<SectionSeatConfigDTO>> sections = new LinkedHashMap<>();
        if (categoryIds.isEmpty()) {
            return sections;
        }
        for (SeatCategorySection row
                : sectionRepository.findByCategoryIdInOrderByCategoryIdAscPositionAsc(categoryIds)) {
            sections.computeIfAbsent(row.getCategoryId(), id -> new ArrayList<>())
                    .add(section(row.getLabel(), row.getSeatCount(), row.getImageUrl()));
        }
        List<UUID> without = categoryIds.stream().filter(id -> !sections.containsKey(id)).toList();
        if (!without.isEmpty()) {
            for (SeatRepository.SectionCount row : seatRepository.countSections(without)) {
                sections.computeIfAbsent(row.getCategoryId(), id -> new ArrayList<>())
                        .add(section(row.getSectionLabel(),
                                row.getSeatCount() == null ? 0 : row.getSeatCount().intValue(), row.getImageUrl()));
            }
        }
        return sections;
    }

    /** Stores a new ticket type's sections, in this order. */
    public void save(UUID categoryId, List<SectionSeatConfigDTO> sections) {
        List<SeatCategorySection> rows = new ArrayList<>(sections.size());
        for (SectionSeatConfigDTO section : sections) {
            rows.add(SeatCategorySection.builder()
                    .categoryId(categoryId)
                    .position(rows.size())
                    .label(section.getSection())
                    .seatCount(section.getSeatCount())
                    .imageUrl(section.getImageUrl())
                    .build());
        }
        sectionRepository.saveAll(rows);
    }

    /** Refuses a ticket type with {@code more} sections when the event has no room for it. */
    public void requireRoom(UUID eventId, int more) {
        long categories = categoryRepository.countByEventIdAndDeletedFalse(eventId);
        if (categories >= MAX_CATEGORIES_PER_EVENT) {
            throw new ConflictException("This event already has " + categories
                    + " ticket types, and an event can have at most " + MAX_CATEGORIES_PER_EVENT + ".");
        }
        long sections = sectionRepository.countOnEvent(eventId);
        if (sections + more > MAX_SECTIONS_PER_EVENT) {
            throw new ConflictException("This event's ticket types already have " + sections + " sections. Adding "
                    + more + " more would pass the most an event can have, which is " + MAX_SECTIONS_PER_EVENT + ".");
        }
    }

    /** Drops the seat rows a ticket type made before V15 still has. */
    public void dropSeatRows(UUID categoryId) {
        seatRepository.deleteByCategoryId(categoryId);
    }

    static SectionSeatConfigDTO section(String label, int seatCount, String imageUrl) {
        SectionSeatConfigDTO section = new SectionSeatConfigDTO();
        section.setSection(label);
        section.setSeatCount(seatCount);
        section.setImageUrl(imageUrl);
        return section;
    }
}
