package com.innbucks.bookingservice.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.seating.SeatingMapContent;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.List;

/** A standing zone's outline (TIC-141) as a JSON array of points in a TEXT column (V48); none = NULL. */
@Converter
public class ZoneShapeConverter implements AttributeConverter<List<SeatingMapContent.Point>, String> {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final TypeReference<List<SeatingMapContent.Point>> LIST = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(List<SeatingMapContent.Point> shape) {
        if (shape == null || shape.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(shape);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a zone's outline", e);
        }
    }

    @Override
    public List<SeatingMapContent.Point> convertToEntityAttribute(String column) {
        if (column == null || column.isBlank()) {
            return null;
        }
        try {
            List<SeatingMapContent.Point> shape = JSON.readValue(column, LIST);
            return shape == null || shape.isEmpty() ? null : List.copyOf(shape);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A zone's stored outline is not a JSON array", e);
        }
    }
}
