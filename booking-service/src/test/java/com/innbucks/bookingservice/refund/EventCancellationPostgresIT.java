package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.AvailabilityResponseDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TIC-58 against real Postgres (V37, its CHECKs and the V5 trigger), through
 * the real controllers: an event's cancellation cancels every booking and
 * records what each paid buyer is owed, once; a payment landing afterwards is
 * a refund owed, never a ticket; a postponement refund works inside the
 * organizer's window and is refused outside it; and the refunds-owed list is
 * scoped to the caller.
 */
class EventCancellationPostgresIT extends BookingStockPostgresTestBase {

    private final UUID eventId = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();
    private final UUID category = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        holdTheSweepLock();
        category(eventId, category, "General", 20);
        AvailabilityResponseDTO released = new AvailabilityResponseDTO();
        released.setAvailableTickets(10);
        when(eventServiceClient.releaseAvailability(any(), anyInt(), anyString())).thenReturn(ApiResult.ok(released));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM booking_refunds WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM event_cancellations WHERE event_id = ?", eventId);
        releaseTheSweepLock();
        deleteSeeded();
    }

    private Booking onEvent(Booking.BookingStatus status) {
        Booking booking = seedBooking(status,
                status == Booking.BookingStatus.PENDING ? LocalDateTime.now(ZoneOffset.UTC).plusMinutes(10) : null,
                category);
        jdbc.update("UPDATE bookings SET event_id = ?, tenant_user_uuid = ? WHERE id = ?",
                eventId, organizer, booking.getId());
        return booking;
    }

    private org.springframework.test.web.servlet.ResultActions handOver() throws Exception {
        return mvc.perform(post("/bookings/internal/events/" + eventId + "/cancellation")
                .header("X-Internal-Token", internalToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"organizerUuid":"%s","title":"Jazz Night","startDateTime":"2026-12-05T17:00:00Z",
                         "cancelledAt":"%s","reason":"The act is ill."}
                        """.formatted(organizer, LocalDateTime.now(ZoneOffset.UTC) + "Z")));
    }

    private String cancelReasonOf(UUID bookingId) {
        return jdbc.queryForObject("SELECT cancel_reason FROM bookings WHERE id = ?", String.class, bookingId);
    }

    private Map<String, Object> refundOf(UUID bookingId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM booking_refunds WHERE booking_id = ?", bookingId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Test
    void cancelling_cancelsEveryBooking_recordsWhatPaidBuyersAreOwed_once() throws Exception {
        Booking paid = onEvent(Booking.BookingStatus.CONFIRMED);
        Booking cash = onEvent(Booking.BookingStatus.CONFIRMED);
        jdbc.update("UPDATE bookings SET payment_rail = 'CASH' WHERE id = ?", cash.getId());
        Booking hold = onEvent(Booking.BookingStatus.PENDING);
        int before = remaining(category);

        handOver().andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookingsCancelled").value(3))
                .andExpect(jsonPath("$.data.refundsOwed").value(2))
                .andExpect(jsonPath("$.data.complete").value(true));

        for (Booking b : List.of(paid, cash, hold)) {
            assertThat(statusOf(b.getId())).isEqualTo("CANCELLED");
            assertThat(cancelReasonOf(b.getId())).isEqualTo("ORGANIZER_CANCELLED");
        }
        assertThat(remaining(category)).isEqualTo(before + 3);
        assertThat(refundOf(paid.getId())).containsEntry("refunded_by", "INNBUCKS")
                .containsEntry("reason", "EVENT_CANCELLED").containsEntry("status", "OWED");
        assertThat((BigDecimal) refundOf(paid.getId()).get("amount")).isEqualByComparingTo("10.00");
        assertThat(refundOf(cash.getId())).containsEntry("refunded_by", "ORGANIZER");
        assertThat(refundOf(hold.getId())).as("an unpaid hold is owed nothing").isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_items WHERE booking_id = ? AND is_active",
                Integer.class, paid.getId())).as("the gate refuses its tickets").isZero();

        handOver().andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookingsCancelled").value(3))
                .andExpect(jsonPath("$.data.refundsOwed").value(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_refunds WHERE event_id = ?",
                Integer.class, eventId)).isEqualTo(2);
        assertThat(remaining(category)).as("released once").isEqualTo(before + 3);
    }

    @Test
    void aPaymentLandingAfterTheCancel_isARefundOwed_neverATicket() throws Exception {
        Booking hold = onEvent(Booking.BookingStatus.PENDING);
        handOver().andExpect(status().isOk());

        for (int i = 0; i < 2; i++) {
            mvc.perform(patch("/bookings/internal/" + hold.getId() + "/confirm")
                            .header("X-Internal-Token", internalToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"paymentRail\":\"ECOCASH\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        }

        assertThat(statusOf(hold.getId())).isEqualTo("CANCELLED");
        assertThat(refundOf(hold.getId())).containsEntry("reason", "PAID_AFTER_CANCEL")
                .containsEntry("payment_rail", "ECOCASH").containsEntry("refunded_by", "INNBUCKS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_refunds WHERE booking_id = ?",
                Integer.class, hold.getId())).isEqualTo(1);
    }

    private void postponed(LocalDateTime postponedAt, LocalDateTime refundUntil) {
        when(eventServiceClient.salesWindow(eq(eventId), anyString())).thenReturn(ApiResult.ok(
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .title("Jazz Night").postponedAt(postponedAt).refundWindowUntil(refundUntil)
                        .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(20))
                        .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(20).plusHours(4)).build()));
    }

    private org.springframework.test.web.servlet.ResultActions askRefund(UUID bookingId, String subject,
                                                                         String phone) throws Exception {
        return mvc.perform(post("/bookings/" + bookingId + "/postponement-refund")
                .header("Authorization", appSession(subject, phone)));
    }

    private org.springframework.test.web.servlet.ResultActions askRefund(UUID bookingId) throws Exception {
        return askRefund(bookingId, "buyer@example.com", BUYER_PHONE);
    }

    @Test
    void aPostponementRefund_insideTheWindow_cancelsAndRecords_once() throws Exception {
        Booking paid = onEvent(Booking.BookingStatus.CONFIRMED);
        jdbc.update("UPDATE bookings SET created_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(3), paid.getId());
        postponed(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), LocalDateTime.now(ZoneOffset.UTC).plusDays(5));
        int before = remaining(category);

        askRefund(paid.getId(), "stranger@example.com", "+263772999888").andExpect(status().isNotFound());
        // The email on the booking, on another phone: typed, so it is no proof.
        askRefund(paid.getId(), "buyer@example.com", "+263772999888").andExpect(status().isNotFound());
        askRefund(paid.getId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.amount").value(10.00))
                .andExpect(jsonPath("$.data.refundedBy").value("INNBUCKS"));
        askRefund(paid.getId()).andExpect(status().isOk());

        assertThat(cancelReasonOf(paid.getId())).isEqualTo("POSTPONEMENT_REFUND");
        assertThat(refundOf(paid.getId())).containsEntry("reason", "EVENT_POSTPONED");
        assertThat(remaining(category)).as("the seat is back on sale, once").isEqualTo(before + 1);
    }

    @Test
    void aPostponementRefund_isRefusedOutsideTheWindow_withNoWindow_andAfterThePostponement() throws Exception {
        Booking paid = onEvent(Booking.BookingStatus.CONFIRMED);
        jdbc.update("UPDATE bookings SET created_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(3), paid.getId());

        postponed(LocalDateTime.now(ZoneOffset.UTC).minusDays(2), LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        askRefund(paid.getId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("REFUND_WINDOW_CLOSED"));

        postponed(LocalDateTime.now(ZoneOffset.UTC).minusDays(2), null);
        askRefund(paid.getId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("NO_REFUND_OFFERED"));

        postponed(LocalDateTime.now(ZoneOffset.UTC).minusDays(4), LocalDateTime.now(ZoneOffset.UTC).plusDays(4));
        askRefund(paid.getId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("BOUGHT_AFTER_POSTPONEMENT"));

        assertThat(statusOf(paid.getId())).isEqualTo("CONFIRMED");
        assertThat(refundOf(paid.getId())).isNull();
    }

    /**
     * TIC-128: the buyer's ticket link (the page the postponement message
     * points at) offers the refund, a GET of the refund page changes nothing,
     * and its form takes the refund once.
     */
    @Test
    void theTicketPage_offersTheRefund_andItsFormTakesIt_once() throws Exception {
        Booking paid = onEvent(Booking.BookingStatus.CONFIRMED);
        jdbc.update("UPDATE bookings SET created_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(3), paid.getId());
        String token = jdbc.queryForObject("SELECT link_token FROM bookings WHERE id = ?", String.class, paid.getId());
        int before = remaining(category);

        when(eventServiceClient.salesWindow(eq(eventId), anyString())).thenReturn(ApiResult.ok(
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .title("Jazz Night").build()));
        mvc.perform(get("/bookings/view/" + token + "/tickets")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("Get a refund"))));
        mvc.perform(get("/bookings/view/" + token + "/refund")).andExpect(status().isConflict())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("hasn&#39;t been postponed")));

        postponed(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), LocalDateTime.now(ZoneOffset.UTC).plusDays(5));
        mvc.perform(get("/bookings/view/" + token + "/tickets")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/bookings/view/" + token + "/refund\">Get a refund")));
        mvc.perform(get("/bookings/view/" + token + "/refund")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "<form method=\"post\" action=\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("You will get USD 10.00 back")));
        assertThat(statusOf(paid.getId())).as("a GET changes nothing").isEqualTo("CONFIRMED");

        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/bookings/view/" + token + "/refund")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString(
                            "is cancelled, as you asked")));
        }
        assertThat(cancelReasonOf(paid.getId())).isEqualTo("POSTPONEMENT_REFUND");
        assertThat(refundOf(paid.getId())).containsEntry("reason", "EVENT_POSTPONED");
        assertThat(remaining(category)).as("the seat is back on sale, once").isEqualTo(before + 1);

        mvc.perform(get("/bookings/view/" + token + "/tickets")).andExpect(status().isNotFound());
        mvc.perform(get("/bookings/view/" + token + "/refund")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("is cancelled, as you asked")));
        mvc.perform(get("/bookings/view/" + "0".repeat(32) + "/refund")).andExpect(status().isNotFound());
        mvc.perform(post("/bookings/view/" + "0".repeat(32) + "/refund")).andExpect(status().isNotFound());
    }

    @Test
    void theRefundsList_isEveryonesForStaff_andOnlyTheirOwnForAnOrganizer() throws Exception {
        onEvent(Booking.BookingStatus.CONFIRMED);
        onEvent(Booking.BookingStatus.CONFIRMED);
        handOver().andExpect(status().isOk());

        mvc.perform(get("/bookings/refunds").param("eventId", eventId.toString())
                        .header("Authorization", bearer("admin@innbucks.co.zw", List.of("SUPER_ADMIN"), Map.of())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[0].buyerName").value("Rufaro Moyo"))
                .andExpect(jsonPath("$.data.content[0].eventTitle").value("Jazz Night"));
        mvc.perform(get("/bookings/refunds").param("eventId", eventId.toString())
                        .header("Authorization", bearer("organizer@example.com", List.of("EVENT_ORGANIZER"),
                                Map.of("organizerUuid", organizer.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get("/bookings/refunds").param("eventId", eventId.toString())
                        .header("Authorization", bearer("other@example.com", List.of("EVENT_ORGANIZER"),
                                Map.of("organizerUuid", UUID.randomUUID().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get("/bookings/refunds/export").param("eventId", eventId.toString())
                        .header("Authorization", bearer("admin@innbucks.co.zw", List.of("SUPER_ADMIN"), Map.of())))
                .andExpect(status().isOk());
    }

    @Test
    void theHandOver_needsTheInternalToken() throws Exception {
        mvc.perform(post("/bookings/internal/events/" + eventId + "/cancellation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cancelledAt\":\"2026-11-30T07:00:00Z\"}"))
                .andExpect(status().isUnauthorized());
    }
}
