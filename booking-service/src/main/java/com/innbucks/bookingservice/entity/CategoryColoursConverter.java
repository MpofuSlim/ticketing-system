package com.innbucks.bookingservice.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** A seating plan's ticket type colours (TIC-133) as a JSON object in a TEXT column (V44); none = NULL. */
@Converter
public class CategoryColoursConverter implements AttributeConverter<Map<UUID, String>, String> {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<LinkedHashMap<UUID, String>> MAP = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(Map<UUID, String> colours) {
        if (colours == null || colours.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(colours);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a seating plan's colours", e);
        }
    }

    @Override
    public Map<UUID, String> convertToEntityAttribute(String column) {
        if (column == null || column.isBlank()) {
            return Map.of();
        }
        try {
            Map<UUID, String> colours = JSON.readValue(column, MAP);
            return colours == null ? Map.of() : Collections.unmodifiableMap(colours);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seating plan's stored colours are not a JSON object", e);
        }
    }
}
