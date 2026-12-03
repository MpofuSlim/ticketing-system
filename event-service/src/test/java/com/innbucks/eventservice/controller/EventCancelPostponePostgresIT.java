package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.client.BookingCancellationGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.StaffNotificationGateway;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * TIC-58 end to end against real Postgres (V26) and the real security chain:
 * cancel and postpone through their endpoints, who may call them, the public
 * view of a cancelled event, the CHECK that keeps a cancelled event inactive,
 * the internal cancellations feed and its token.
 */
@Import(EventCancelPostponePostgresIT.Gateways.class)
class EventCancelPostponePostgresIT extends PostgresIntegrationTestBase {

    @TestConfiguration
    static class Gateways {
        @Bean
        @Primary
        BookingCancellationGateway mockCancellations() {
            return Mockito.mock(BookingCancellationGateway.class);
        }

        @Bean
        @Primary
        BookingNotificationGateway mockBookingNotices() {
            return Mockito.mock(BookingNotificationGateway.class);
        }

        @Bean
        @Primary
        StaffNotificationGateway mockStaffNotices() {
            return Mockito.mock(StaffNotificationGateway.class);
        }
    }

    @Autowired WebApplicationContext wac;
    @Autowired EventRepository eventRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired BookingCancellationGateway cancellations;
    @Autowired BookingNotificationGateway bookingNotices;
    @Value("${innbucks.internal-api-token}") String internalToken;

    private MockMvc mvc;
    private final UUID organizer = UUID.randomUUID();
    private final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(wac).apply(springSecurity()).build();
        Mockito.reset(cancellations, bookingNotices);
        Mockito.when(cancellations.cancelBookings(any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new BookingCancellationGateway.Progress(4, 3, true)));
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM event_sales_window_changes WHERE event_id IN (SELECT event_id FROM events "
                + "WHERE tenant_user_uuid = ?)", organizer);
        jdbc.update("DELETE FROM events WHERE tenant_user_uuid = ?", organizer);
    }

    private Event live(String title) {
        return eventRepository.save(Event.builder()
                .tenantUserUuid(organizer).title(title).venue("Reps Theatre").country("Zimbabwe")
                .category(EventCategory.CONCERT)
                .startDateTime(now.plusDays(10)).endDateTime(now.plusDays(10).plusHours(4))
                .totalCapacity(100).availableTickets(100).active(true).deleted(false)
                .approvedAt(now.minusDays(3)).build());
    }

    private static RequestPostProcessor as(String principal, UUID organizerUuid, String... roles) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken(principal, null,
                Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        Map<String, Object> details = new LinkedHashMap<>();
        if (organizerUuid != null) {
            details.put(AuthDetailsKeys.ORGANIZER_UUID, organizerUuid);
        }
        token.setDetails(details);
        return authentication(token);
    }

    private RequestPostProcessor theOrganizer() {
        return as("organizer@example.com", organizer, "EVENT_ORGANIZER");
    }

    @Test
    void cancel_stopsSales_staysReadableByTheBuyers_andCannotBeUndone() throws Exception {
        Event event = live("Jazz Night");

        mvc.perform(post("/events/" + event.getEventId() + "/cancel").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"The act is ill.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.event.salesStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.data.event.cancellationReason").value("The act is ill."))
                .andExpect(jsonPath("$.data.bookings.status").value("DONE"))
                .andExpect(jsonPath("$.data.bookings.refundsOwed").value(3));

        // Anyone may still open it, and is told why; who cancelled it is not public.
        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.salesStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.data.cancelledBy").doesNotExist());
        // It cannot be published, or deleted, again.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/events/" + event.getEventId() + "/activate").with(theOrganizer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("EVENT_CANCELLED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/events/" + event.getEventId()).with(theOrganizer()))
                .andExpect(status().isConflict());
        // The sales window booking-service asks says so.
        mvc.perform(get("/events/internal/sales-window").param("eventId", event.getEventId().toString())
                        .header("X-Internal-Token", internalToken))
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.cancelledAt").exists());
    }

    @Test
    void cancel_isRefusedToAnotherOrganizer_andToAProductOfficer() throws Exception {
        Event event = live("Jazz Night");

        mvc.perform(post("/events/" + event.getEventId() + "/cancel")
                        .with(as("other@example.com", UUID.randomUUID(), "EVENT_ORGANIZER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/events/" + event.getEventId() + "/cancel")
                        .with(as("officer@innbucks.co.zw", null, "PRODUCT_OFFICER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/events/" + event.getEventId() + "/cancel").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        assertThat(eventRepository.findById(event.getEventId()).orElseThrow().isCancelled()).isFalse();
    }

    /** TIC-37: a pause keeps the event listed, reads SALES_PAUSED everywhere, and resumes to ON_SALE. */
    @Test
    void pauseAndResumeSales_throughTheRealChain() throws Exception {
        Event event = live("Jazz Night");

        mvc.perform(post("/events/" + event.getEventId() + "/pause-sales")
                        .with(as("officer@innbucks.co.zw", null, "PRODUCT_OFFICER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/events/" + event.getEventId() + "/pause-sales").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Adding seats.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.salesStatus").value("SALES_PAUSED"))
                .andExpect(jsonPath("$.data.salesPauseReason").value("Adding seats."));

        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.salesStatus").value("SALES_PAUSED"))
                .andExpect(jsonPath("$.data.salesPausedAt").exists());
        mvc.perform(get("/events/internal/sales-window").param("eventId", event.getEventId().toString())
                        .header("X-Internal-Token", internalToken))
                .andExpect(jsonPath("$.data.status").value("SALES_PAUSED"));
        assertThat(jdbc.queryForObject("SELECT sales_paused_by FROM events WHERE event_id = ?", String.class,
                event.getEventId())).isEqualTo("organizer@example.com");

        mvc.perform(post("/events/" + event.getEventId() + "/resume-sales").with(theOrganizer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.salesStatus").value("ON_SALE"))
                .andExpect(jsonPath("$.data.salesPausedAt").doesNotExist());
    }

    /** TIC-53: staff set the per-buyer limit before sales open; it reaches the event and the sales window. */
    @Test
    void ticketLimit_throughTheRealChain() throws Exception {
        Event event = live("Dynamos v Highlanders");
        jdbc.update("UPDATE events SET sales_start_at = ? WHERE event_id = ?", now.plusDays(2),
                event.getEventId());

        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxTicketsPerPhone\":4}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit")
                        .with(as("officer@innbucks.co.zw", null, "PRODUCT_OFFICER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxTicketsPerPhone\":4}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit")
                        .with(as("pm@innbucks.co.zw", null, "PRODUCT_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxTicketsPerPhone\":101}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.maxTicketsPerPhone").value("The limit can be at most 100 tickets."));
        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit")
                        .with(as("pm@innbucks.co.zw", null, "PRODUCT_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxTicketsPerPhone\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maxTicketsPerPhone").value(4));

        mvc.perform(get("/events/" + event.getEventId()))
                .andExpect(jsonPath("$.data.maxTicketsPerPhone").value(4));
        mvc.perform(get("/events/internal/sales-window").param("eventId", event.getEventId().toString())
                        .header("X-Internal-Token", internalToken))
                .andExpect(jsonPath("$.data.maxTicketsPerPhone").value(4));
        assertThatThrownBy(() -> jdbc.update("UPDATE events SET max_tickets_per_phone = 0 WHERE event_id = ?",
                event.getEventId())).hasMessageContaining("chk_events_max_tickets_per_phone");

        // Once sales open it can be raised or removed, never set or lowered.
        jdbc.update("UPDATE events SET sales_start_at = NULL WHERE event_id = ?", event.getEventId());
        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit")
                        .with(as("admin@innbucks.co.zw", null, "SUPER_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxTicketsPerPhone\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("SALES_ALREADY_OPEN"));
        mvc.perform(put("/events/" + event.getEventId() + "/ticket-limit")
                        .with(as("admin@innbucks.co.zw", null, "SUPER_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maxTicketsPerPhone").doesNotExist());
    }

    @Test
    void postpone_movesTheEventInPlace_andTellsTheBuyers() throws Exception {
        Event event = live("Jazz Night");
        LocalDateTime originalStart = event.getStartDateTime();

        mvc.perform(post("/events/" + event.getEventId() + "/postpone").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"startDateTime":"2030-06-01T19:00:00","endDateTime":"2030-06-01T23:00:00",
                                 "refundWindowDays":14,"reason":"The venue flooded."}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.salesStatus").value("ON_SALE"))
                .andExpect(jsonPath("$.data.postponedAt").exists())
                .andExpect(jsonPath("$.data.refundWindowUntil").exists());

        Event stored = eventRepository.findById(event.getEventId()).orElseThrow();
        assertThat(stored.getStartDateTime()).isEqualTo(LocalDateTime.of(2030, 6, 1, 17, 0));
        assertThat(stored.getOriginalStartDateTime()).isEqualTo(originalStart);
        assertThat(stored.isActive()).isTrue();
        Mockito.verify(bookingNotices).notifyPostponed(eq(event.getEventId()), eq("Jazz Night"),
                eq("Sat 1 Jun 2030 at 19:00"), anyString(), eq("The venue flooded."));
    }

    @Test
    void aCancelledEvent_isNeverActive() {
        Event event = live("Jazz Night");
        assertThatThrownBy(() -> jdbc.update("UPDATE events SET cancelled_at = now() WHERE event_id = ?",
                event.getEventId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_events_cancelled_inactive");
    }

    @Test
    void theCancellationsFeed_needsTheInternalToken_andListsCancelledEvents() throws Exception {
        Event event = live("Jazz Night");
        mvc.perform(post("/events/" + event.getEventId() + "/cancel").with(theOrganizer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Storm\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/events/internal/cancellations").param("since", now.minusDays(1).toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/events/internal/cancellations").param("since", now.minusDays(1).toString())
                        .header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.eventId == '" + event.getEventId() + "')].reason").value("Storm"));
    }
}
