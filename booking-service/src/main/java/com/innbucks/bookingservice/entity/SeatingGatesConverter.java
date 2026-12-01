package com.innbucks.bookingservice.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.dto.SeatingGateDTO;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.List;

/** A seated ticket's gates as a JSON array in a TEXT column (V42); none = NULL. */
@Converter
public class SeatingGatesConverter implements AttributeConverter<List<SeatingGateDTO>, String> {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<SeatingGateDTO>> LIST = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(List<SeatingGateDTO> gates) {
        if (gates == null || gates.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(gates);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a ticket's gates", e);
        }
    }

    @Override
    public List<SeatingGateDTO> convertToEntityAttribute(String column) {
        if (column == null || column.isBlank()) {
            return List.of();
        }
        try {
            List<SeatingGateDTO> gates = JSON.readValue(column, LIST);
            return gates == null ? List.of() : List.copyOf(gates);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A ticket's stored gates are not a JSON array", e);
        }
    }
}
