package com.innbucks.bookingservice.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.seating.PlanFeature;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.List;

/** A seating plan's own features (TIC-141) as a JSON array in a TEXT column (V48); none = NULL. */
@Converter
public class PlanFeaturesConverter implements AttributeConverter<List<PlanFeature>, String> {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final TypeReference<List<PlanFeature>> LIST = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(List<PlanFeature> features) {
        if (features == null || features.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(features);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a seating plan's features", e);
        }
    }

    @Override
    public List<PlanFeature> convertToEntityAttribute(String column) {
        if (column == null || column.isBlank()) {
            return List.of();
        }
        try {
            List<PlanFeature> features = JSON.readValue(column, LIST);
            return features == null ? List.of() : List.copyOf(features);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seating plan's stored features are not a JSON array", e);
        }
    }
}
