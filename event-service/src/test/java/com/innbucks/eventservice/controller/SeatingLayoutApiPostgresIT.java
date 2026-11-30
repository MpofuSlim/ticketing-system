package com.innbucks.eventservice.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import com.innbucks.eventservice.seating.LayoutFixtures;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.WebApplicationContext;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * Venues and seating layouts end to end (TIC-33, TIC-35): real security chain,
 * real Postgres (V28 and its freeze trigger). Rows are left behind on purpose:
 * an approved version can never be deleted, and every test uses its own ids.
 */
class SeatingLayoutApiPostgresIT extends PostgresIntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired WebApplicationContext wac;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mvc;
    private final UUID organizer = UUID.randomUUID();
    private final UUID otherOrganizer = UUID.randomUUID();
    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(wac).apply(springSecurity()).build();
    }

    private static RequestPostProcessor as(UUID organizerUuid, String... roles) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("someone@example.com",
                null, Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        Map<String, Object> details = new LinkedHashMap<>();
        if (organizerUuid != null) {
            details.put(AuthDetailsKeys.ORGANIZER_UUID, organizerUuid);
        }
        token.setDetails(details);
        return authentication(token);
    }

    private RequestPostProcessor me() {
        return as(organizer, "EVENT_ORGANIZER");
    }

    private RequestPostProcessor them() {
        return as(otherOrganizer, "EVENT_ORGANIZER");
    }

    private static RequestPostProcessor staff() {
        return as(null, "SUPER_ADMIN");
    }

    private static JsonNode data(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString()).get("data");
    }

    private String venue(RequestPostProcessor who, String name) throws Exception {
        MvcResult result = mvc.perform(post("/venues").with(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"city\":\"Harare\"}"))
                .andExpect(status().isCreated()).andReturn();
        return data(result).get("venueId").asText();
    }

    private String layoutBody(String venueId, String name) throws Exception {
        return "{\"venueId\":\"" + venueId + "\",\"name\":\"" + name + "\",\"content\":"
                + JSON.writeValueAsString(LayoutFixtures.stadium()) + "}";
    }

    private JsonNode layout(RequestPostProcessor who, String venueId, String name) throws Exception {
        return data(mvc.perform(post("/seating-layouts").with(who).contentType(MediaType.APPLICATION_JSON)
                        .content(layoutBody(venueId, name)))
                .andExpect(status().isCreated()).andReturn());
    }

    @Test
    void venues_mineAndShared_neverSomeoneElses() throws Exception {
        String shared = venue(staff(), "Shared " + tag);
        String mine = venue(me(), "Mine " + tag);
        String theirs = venue(them(), "Theirs " + tag);

        mvc.perform(get("/venues").with(me()).param("q", tag))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[?(@.venueId=='" + shared + "')].shared").value(true))
                .andExpect(jsonPath("$.data.content[?(@.venueId=='" + shared + "')].editable").value(false))
                .andExpect(jsonPath("$.data.content[?(@.venueId=='" + mine + "')].editable").value(true));
        mvc.perform(get("/venues/" + theirs).with(me())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Venue not found"));
        mvc.perform(put("/venues/" + shared).with(me()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Taken over\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Only InnBucks can change a shared venue."));
        mvc.perform(get("/venues").with(staff()).param("q", tag))
                .andExpect(jsonPath("$.data.totalElements").value(3));
    }

    @Test
    void aProductOfficer_readsButNeverWrites() throws Exception {
        mvc.perform(post("/venues").with(as(null, "PRODUCT_OFFICER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nope\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/venues").with(as(null, "PRODUCT_OFFICER"))).andExpect(status().isOk());
    }

    @Test
    void anonymous_isRefusedEverywhereButTheApprovedRead() throws Exception {
        mvc.perform(get("/venues")).andExpect(status().isUnauthorized());
        mvc.perform(get("/seating-layouts")).andExpect(status().isUnauthorized());
    }

    @Test
    void aDraft_savesWithItsRevision_andASecondStaleSaveIs409() throws Exception {
        String venueId = venue(staff(), "Stadium " + tag);
        JsonNode created = layout(me(), venueId, "Football");
        String layoutId = created.get("layoutId").asText();
        assertThat(created.get("openVersion").get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("openVersion").get("seatCount").asInt()).isPositive();

        long revision = data(mvc.perform(get("/seating-layouts/" + layoutId + "/versions/1").with(me()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.sections[0].code").value("N1"))
                .andReturn()).get("revision").asLong();

        // A real change: an identical map writes nothing, so its revision would not move.
        String map = JSON.writeValueAsString(LayoutFixtures.stadium()).replace("\"capacity\":500", "\"capacity\":400");
        assertThat(map).contains("\"capacity\":400");
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(me())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":" + revision + ",\"content\":" + map + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(revision + 1))
                .andExpect(jsonPath("$.data.standingCapacity").value(400));
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(me())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":" + revision + ",\"content\":" + map + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("LAYOUT_CHANGED"))
                .andExpect(jsonPath("$.data.revision").value(revision + 1));

        // Another organizer sees none of it.
        mvc.perform(get("/seating-layouts/" + layoutId).with(them())).andExpect(status().isNotFound());
    }

    @Test
    void aMisspeltField_isA400NamingItsPlace() throws Exception {
        String venueId = venue(me(), "Hall " + tag);
        String body = layoutBody(venueId, "Hall").replace("\"seatTo\":10", "\"seatsTo\":10");
        mvc.perform(post("/seating-layouts").with(me()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data['content.sections[0].rows[0].seatsTo']")
                        .value("The map has no field called \"seatsTo\"."));
    }

    @Test
    void anApprovedVersion_isPublic_cachedForGood_andNeverEditable() throws Exception {
        String venueId = venue(staff(), "Arena " + tag);
        JsonNode created = layout(staff(), venueId, "Concert");
        String layoutId = created.get("layoutId").asText();
        String versionId = created.get("openVersion").get("versionId").asText();

        mvc.perform(get("/seating-layouts/approved/" + versionId)).andExpect(status().isNotFound());
        // Approval itself is TIC-12; the database lets a draft become APPROVED.
        jdbc.update("UPDATE seating_layout_versions SET status = 'APPROVED', decided_at = now() "
                + "WHERE version_id = ?", UUID.fromString(versionId));

        MvcResult result = mvc.perform(get("/seating-layouts/approved/" + versionId))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andExpect(header().string("ETag", "\"" + versionId + "\""))
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.revision").doesNotExist())
                .andExpect(jsonPath("$.data.content.sections[0].code").value("N1"))
                .andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Concert");
        mvc.perform(get("/seating-layouts/approved/" + versionId).header("If-None-Match", "\"" + versionId + "\""))
                .andExpect(status().isNotModified());

        // Frozen: a save is refused, and a change is a new draft.
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(staff())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":0,\"content\":" + JSON.writeValueAsString(LayoutFixtures.stadium())
                                + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("VERSION_NOT_DRAFT"));
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions").with(staff()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.openVersion.number").value(2))
                .andExpect(jsonPath("$.data.latestApproved.versionId").value(versionId));
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions").with(staff()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("OPEN_VERSION_EXISTS"));

        // An organizer sees the shared layout's approved version, never its draft, and may copy it.
        mvc.perform(get("/seating-layouts/" + layoutId).with(me()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.openVersion").doesNotExist())
                .andExpect(jsonPath("$.data.versions.length()").value(1));
        mvc.perform(get("/seating-layouts/" + layoutId + "/versions/2").with(me()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/seating-layouts/copy").with(me()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromVersionId\":\"" + versionId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Concert (copy)"))
                .andExpect(jsonPath("$.data.shared").value(false))
                .andExpect(jsonPath("$.data.copiedFromVersionId").value(versionId));
    }

    @Test
    void aVenueWithLayouts_cannotBeDeleted_untilTheyAreGone() throws Exception {
        String venueId = venue(me(), "Club " + tag);
        String layoutId = layout(me(), venueId, "Standing").get("layoutId").asText();

        mvc.perform(delete("/venues/" + venueId).with(me()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("VENUE_IN_USE"))
                .andExpect(jsonPath("$.data.layouts").value(1));
        mvc.perform(patch("/seating-layouts/" + layoutId).with(me()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Standing only\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Standing only"));
        mvc.perform(delete("/seating-layouts/" + layoutId).with(me())).andExpect(status().isOk());
        mvc.perform(delete("/venues/" + venueId).with(me())).andExpect(status().isOk());
        mvc.perform(get("/venues/" + venueId).with(me())).andExpect(status().isNotFound());
    }
}
