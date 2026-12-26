package com.innbucks.eventservice.entity;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins that neither the banner BYTES nor the key of the stored banner (V37) is
 * a mapped field of {@link Event}.
 *
 * <p>The bytes used to be, as a {@code @Basic(fetch = LAZY)} byte[]. That is only
 * lazy with Hibernate bytecode enhancement, which event-service does not run, so
 * every query loading an Event, every list page included, read up to 10 MB of
 * image per event. The bytes now go through {@code EventRepository}'s banner
 * queries only. Mapping them back, under any field name, silently restores the
 * cost: nothing fails and every page gets slower. A mapped key would be written
 * back by whoever saves an Event read earlier, putting an old banner back.
 */
class EventBannerNotMappedTest {

    @Test
    void noFieldOfEventIsBoundToABannerColumn() {
        List<String> bound = Arrays.stream(Event.class.getDeclaredFields())
                .filter(f -> {
                    Column c = f.getAnnotation(Column.class);
                    return (c != null && List.of("banner_image", "banner_key").contains(c.name().toLowerCase(Locale.ROOT)))
                            || List.of("bannerImage", "bannerKey").contains(f.getName());
                })
                .map(Field::getName)
                .toList();
        assertThat(bound).as("fields mapped to events.banner_image or events.banner_key").isEmpty();
    }

    @Test
    void eventHasNoByteArrayField() {
        // Catches the same mapping under an implicit column name (a field named
        // bannerImage with no @Column maps to banner_image by naming strategy).
        List<String> byteArrays = Arrays.stream(Event.class.getDeclaredFields())
                .filter(f -> f.getType() == byte[].class)
                .map(Field::getName)
                .toList();
        assertThat(byteArrays).as("byte[] fields on Event").isEmpty();
    }
}
