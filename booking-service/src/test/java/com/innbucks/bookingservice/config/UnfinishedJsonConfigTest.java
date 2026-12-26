package com.innbucks.bookingservice.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.util.ReadInBlocks;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringWriter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A list whose second half can't be read is never an answer that looks like a list of its first half. */
class UnfinishedJsonConfigTest {

    /** As seat-service reads us. */
    private static final ObjectMapper CLIENT = new ObjectMapper();

    @Test
    void aListThatFailsHalfWay_isAnAnswerNothingCanRead() throws Exception {
        assertThat(CLIENT.readTree(whatIsSent(JsonMapper.builder())).get("data")).as("Jackson's own way").hasSize(2);

        JsonMapper.Builder ours = JsonMapper.builder();
        new UnfinishedJsonConfig().leaveUnfinishedJsonOpen().customize(ours);
        String sent = whatIsSent(ours);
        assertThat(sent).endsWith("[1,2");
        assertThatThrownBy(() -> CLIENT.readTree(sent)).isInstanceOf(JsonProcessingException.class);
    }

    /** Written as Spring MVC writes a body: the generator is closed whatever happened. */
    private static String whatIsSent(JsonMapper.Builder mapper) {
        ReadInBlocks<Integer, Integer> list = new ReadInBlocks<>(List.of(1, 2, 3, 4), 2, block -> {
            if (block.contains(3)) {
                throw new IllegalStateException("the database went away");
            }
            return block;
        });
        StringWriter sent = new StringWriter();
        JsonMapper json = mapper.build();
        assertThatThrownBy(() -> {
            try (JsonGenerator generator = json.createGenerator(sent)) {
                json.writeValue(generator, ApiResult.ok("ok", list));
            }
        }).hasRootCauseMessage("the database went away");
        return sent.toString();
    }
}
