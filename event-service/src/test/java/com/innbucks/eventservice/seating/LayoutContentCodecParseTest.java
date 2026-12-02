package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.exception.FieldErrorsException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A map sent in a request (TIC-33) is read as strictly as a stored one, and every refusal names its place. */
class LayoutContentCodecParseTest {

    private static Map<String, Object> standing(Object capacity) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("code", "S");
        section.put("name", "Terrace");
        section.put("type", "STANDING");
        section.put("capacity", capacity);
        section.put("shape", List.of(Map.of("x", 0.1, "y", 0.1), Map.of("x", 0.4, "y", 0.1),
                Map.of("x", 0.4, "y", 0.3)));
        return section;
    }

    @Test
    void aValidTree_isRead() {
        LayoutContent content = LayoutContentCodec.parse(Map.of("sections", List.of(standing(500))), "content");
        assertThat(content.sections()).hasSize(1);
        assertThat(content.sections().get(0).capacity()).isEqualTo(500);
    }

    @Test
    void anUnknownField_isRefusedByItsPlace_neverDropped() {
        Map<String, Object> section = standing(500);
        section.put("capactiy", 10);
        assertThatThrownBy(() -> LayoutContentCodec.parse(Map.of("sections", List.of(section)), "content"))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content.sections[0].capactiy", "The map has no field called \"capactiy\"."));
    }

    @Test
    void aFractionForAWholeNumber_isAWrongType_notTruncated() {
        assertThatThrownBy(() -> LayoutContentCodec.parse(Map.of("sections", List.of(standing(1.5))), "content"))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content.sections[0].capacity", "This value has the wrong type."));
    }

    @Test
    void anUnknownFeatureType_isRefusedAtSave_withTheTypesThisBuildKnows() {
        Map<String, Object> feature = Map.of("type", "HELIPAD", "shape", standing(1).get("shape"));
        assertThatThrownBy(() -> LayoutContentCodec.parse(
                Map.of("sections", List.of(standing(500)), "features", List.of(feature)), "content"))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .hasEntrySatisfying("content.features[0].type", message -> assertThat(message)
                                .startsWith("Unknown value \"HELIPAD\". Use one of: PITCH, TRACK,")
                                .contains("LABEL, OTHER.")));
    }

    @Test
    void missingOrNotAnObject_isRefused() {
        assertThatThrownBy(() -> LayoutContentCodec.parse(null, "content"))
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content", "Send the map."));
        assertThatThrownBy(() -> LayoutContentCodec.parse(List.of(1, 2), "content"))
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content", "The map must be a JSON object."));
    }
}
