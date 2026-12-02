package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * An organizer's Child and Infant fare age limits (TIC-75) end to end: real
 * security chain, real Postgres (V31 and its CHECKs), and the limits on the
 * event page.
 */
class FareAgeLimitsPostgresIT extends PostgresIntegrationTestBase {

    @Autowired WebApplicationContext wac;
    @Autowired JdbcTemplate jdbc;
    @Autowired EventRepository eventRepository;

    private MockMvc mvc;
    private final UUID organizer = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(wac).apply(springSecurity()).build();
    }

    private static RequestPostProcessor as(UUID organizerUuid, String... roles) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("someone@example.com",
                null, Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        Map<String, Object> details = new LinkedHashMap<>();
        if (organizerUuid != null) details.put(AuthDetailsKeys.ORGANIZER_UUID, organizerUuid);
        token.setDetails(details);
        return authentication(token);
    }

    private Event event(UUID owner) {
        LocalDateTime start = LocalDateTime.now(ZoneOffset.UTC).plusDays(10);
        return eventRepository.save(Event.builder()
                .tenantUserUuid(owner)
                .title("Bus " + UUID.randomUUID())
                .venue("Harare")
                .country("Zimbabwe")
                .category(EventCategory.CONCERT)
                .startDateTime(start)
                .endDateTime(start.plusHours(4))
                .totalCapacity(50)
                .availableTickets(50)
                .active(true)
                .rejected(false)
                .deleted(false)
                .build());
    }

    private static String body(int infant, int child) {
        return "{\"infantMaxAge\":" + infant + ",\"childMaxAge\":" + child + "}";
    }

    @Test
    void organizer_readsDefaults_setsOwn_andBuyersSeeThemOnTheEventPage() throws Exception {
        Event event = event(organizer);
        RequestPostProcessor me = as(organizer, "EVENT_ORGANIZER");

        mvc.perform(get("/event-organizer/fare-age-limits").with(me))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaults").value(true))
                .andExpect(jsonPath("$.data.infantMaxAge").value(1))
                .andExpect(jsonPath("$.data.childMinAge").value(2))
                .andExpect(jsonPath("$.data.childMaxAge").value(11));
        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fareAgeLimits.defaults").value(true))
                .andExpect(jsonPath("$.data.fareAgeLimits.organizerUuid").doesNotExist());

        mvc.perform(put("/event-organizer/fare-age-limits").with(me).contentType(MediaType.APPLICATION_JSON)
                        .content(body(2, 15)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Fare age limits saved"))
                .andExpect(jsonPath("$.data.defaults").value(false))
                .andExpect(jsonPath("$.data.childMinAge").value(3))
                .andExpect(jsonPath("$.data.updatedBy").doesNotExist());
        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(jsonPath("$.data.fareAgeLimits.infantMaxAge").value(2))
                .andExpect(jsonPath("$.data.fareAgeLimits.childMaxAge").value(15))
                .andExpect(jsonPath("$.data.fareAgeLimits.updatedAt").doesNotExist());

        mvc.perform(delete("/event-organizer/fare-age-limits").with(me))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaults").value(true));
        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(jsonPath("$.data.fareAgeLimits.childMaxAge").value(11));
    }

    @Test
    void refusals() throws Exception {
        RequestPostProcessor me = as(organizer, "EVENT_ORGANIZER");
        mvc.perform(put("/event-organizer/fare-age-limits").with(me).contentType(MediaType.APPLICATION_JSON)
                        .content(body(4, 4)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "childMaxAge must be above infantMaxAge: a child is older than an infant on a lap."));
        mvc.perform(put("/event-organizer/fare-age-limits").with(me).contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 18)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.childMaxAge").value("childMaxAge must be 2 to 17"));
        mvc.perform(put("/event-organizer/fare-age-limits").with(me).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"childMaxAge\":11}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.infantMaxAge").value("infantMaxAge is required"));
        mvc.perform(put("/event-organizer/fare-age-limits").with(me).param("organizerUuid", other.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(1, 11)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("You can only change your own fare age limits."));
        mvc.perform(get("/event-organizer/fare-age-limits").with(me).param("organizerUuid", other.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(put("/event-organizer/fare-age-limits").with(as(null, "PRODUCT_OFFICER"))
                        .param("organizerUuid", organizer.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(1, 11)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/event-organizer/fare-age-limits")).andExpect(status().isUnauthorized());
    }

    @Test
    void staff_nameTheOrganizer_andSeeWhoSetThem() throws Exception {
        event(organizer);
        RequestPostProcessor staff = as(null, "SUPER_ADMIN");
        mvc.perform(get("/event-organizer/fare-age-limits").with(staff))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Name the organizer: organizerUuid is required."));
        mvc.perform(put("/event-organizer/fare-age-limits").with(as(null, "PRODUCT_MANAGER"))
                        .param("organizerUuid", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(1, 11)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Organizer not found"));
        mvc.perform(put("/event-organizer/fare-age-limits").with(staff).param("organizerUuid", organizer.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, 12)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updatedBy").value("someone@example.com"));
        mvc.perform(get("/event-organizer/fare-age-limits").with(as(null, "PRODUCT_OFFICER"))
                        .param("organizerUuid", organizer.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.infantMaxAge").value(0))
                .andExpect(jsonPath("$.data.updatedBy").value("someone@example.com"));
        mvc.perform(get("/event-organizer/fare-age-limits").with(as(organizer, "EVENT_ORGANIZER")))
                .andExpect(jsonPath("$.data.childMaxAge").value(12))
                .andExpect(jsonPath("$.data.updatedBy").doesNotExist());
    }

    @Test
    void theDatabaseRefusesLimitsOutOfOrderOrRange() {
        String sql = "INSERT INTO organizer_fare_age_limits (organizer_uuid, infant_max_age, child_max_age, "
                + "updated_at) VALUES (?, ?, ?, now())";
        assertThatThrownBy(() -> jdbc.update(sql, UUID.randomUUID(), 3, 3))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(sql, UUID.randomUUID(), 5, 10))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(sql, UUID.randomUUID(), 1, 18))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
