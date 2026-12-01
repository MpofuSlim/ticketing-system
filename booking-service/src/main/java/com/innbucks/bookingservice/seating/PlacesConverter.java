package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.List;

/** A block's row labels, seat keys or unit codes as a JSON array in a TEXT column (V38); none = NULL. */
@Converter
public class PlacesConverter implements AttributeConverter<List<String>, String> {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> LIST = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(List<String> places) {
        if (places == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(places);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a seating plan block's places", e);
        }
    }

    @Override
    public List<String> convertToEntityAttribute(String column) {
        if (column == null || column.isBlank()) {
            return null;
        }
        try {
            List<String> places = JSON.readValue(column, LIST);
            return places == null ? null : List.copyOf(places);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seating plan block's stored places are not a JSON array", e);
        }
    }
}
