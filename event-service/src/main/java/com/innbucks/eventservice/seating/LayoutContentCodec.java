package com.innbucks.eventservice.seating;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.innbucks.eventservice.exception.FieldErrorsException;

import java.util.Map;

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
            // 1.5 for a seat number or a capacity is a mistake, never 1.
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    private LayoutContentCodec() {
    }

    /** The stored form of a valid layout, stamped with the current schema version. */
    public static String write(LayoutContent content) {
        LayoutContent stamped = new LayoutContent(LayoutContent.SCHEMA_VERSION, content.gates(), content.sections(),
                content.vehicle(), content.features(), content.scale());
        try {
            return JSON.writeValueAsString(stamped);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a seating layout as JSON", e);
        }
    }

    /**
     * A document a client sent (TIC-33), as the request body's JSON tree, read
     * as strictly as a stored one. A property the layout does not have, or a
     * value of the wrong type, is a 400 naming its place
     * ({@code content.sections[0].seatsTo}), never silently dropped. The layout
     * itself is checked afterwards by {@link LayoutValidator}.
     *
     * @param tree  the request's {@code content} value (maps, lists, numbers, strings)
     * @param field the request field it came in, for the error's key
     */
    public static LayoutContent parse(Object tree, String field) {
        if (tree == null) {
            throw new FieldErrorsException(Map.of(field, "Send the map."));
        }
        if (!(tree instanceof Map<?, ?>)) {
            throw new FieldErrorsException(Map.of(field, "The map must be a JSON object."));
        }
        try {
            return JSON.readValue(JSON.writeValueAsString(tree), LayoutContent.class);
        } catch (UnrecognizedPropertyException e) {
            throw new FieldErrorsException(Map.of(path(field, e),
                    "The map has no field called \"" + e.getPropertyName() + "\"."));
        } catch (InvalidFormatException e) {
            Class<?> target = e.getTargetType();
            if (target != null && target.isEnum()) {
                // An unknown type from a newer portal is refused here, at save, never at review (TIC-138).
                String allowed = java.util.Arrays.stream(target.getEnumConstants()).map(Object::toString)
                        .collect(java.util.stream.Collectors.joining(", "));
                throw new FieldErrorsException(Map.of(path(field, e),
                        "Unknown value \"" + e.getValue() + "\". Use one of: " + allowed + "."));
            }
            throw new FieldErrorsException(Map.of(path(field, e), "This value has the wrong type."));
        } catch (JsonMappingException e) {
            throw new FieldErrorsException(Map.of(path(field, e), "This value has the wrong type."));
        } catch (JsonProcessingException e) {
            throw new FieldErrorsException(Map.of(field, "The map is not valid JSON."));
        }
    }

    private static String path(String field, JsonMappingException e) {
        StringBuilder path = new StringBuilder(field);
        for (JsonMappingException.Reference ref : e.getPath()) {
            if (ref.getFieldName() != null) {
                path.append('.').append(ref.getFieldName());
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        return path.toString();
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
