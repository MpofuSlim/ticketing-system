package com.innbucks.eventservice.seating;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * Reads and writes a layout document for {@code seating_layout_versions.content}.
 *
 * <p>Strict on purpose: an unknown property is refused rather than dropped, so a
 * misspelt field ({@code "seatsTo"}) never saves a layout without the thing the
 * organizer meant. The document written is always the current
 * {@link LayoutContent#SCHEMA_VERSION}.
 */
public final class LayoutContentCodec {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private LayoutContentCodec() {
    }

    /** The stored form of a valid layout, stamped with the current schema version. */
    public static String write(LayoutContent content) {
        LayoutContent stamped = new LayoutContent(LayoutContent.SCHEMA_VERSION, content.gates(), content.sections());
        try {
            return JSON.writeValueAsString(stamped);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a seating layout as JSON", e);
        }
    }

    /** A stored document. One that cannot be read is a broken row, never a caller's mistake. */
    public static LayoutContent read(String stored) {
        try {
            return JSON.readValue(stored, LayoutContent.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored seating layout is not a layout document", e);
        }
    }
}
