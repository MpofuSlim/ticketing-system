package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.config.BookingMetrics;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An event's per-buyer limit (TIC-53), through the real filter chain against
 * Postgres: one unpaid booking per phone for the event, and no more than the
 * limit across the phone's bookings that are not cancelled. Exact under
 * concurrency (the buyer's advisory lock). An event with no limit is
 * unchanged.
 */
class PerPhoneTicketLimitPostgresIT extends BookingStockPostgresTestBase {

    private final UUID limitedEvent = UUID.randomUUID();
    private final UUID freeEvent = UUID.randomUUID();
    private final UUID limitedCategory = UUID.randomUUID();
    private final UUID freeCategory = UUID.randomUUID();
    private final List<String> phones = new ArrayList<>();

    @BeforeEach
    void events() {
        when(eventServiceClient.salesWindow(eq(limitedEvent), any())).thenReturn(ApiResult.ok("ok",
                EventSalesWindowDTO.builder().eventId(limitedEvent).status(EventSalesWindowDTO.ON_SALE)
                        .maxTicketsPerPhone(4).build()));
        category(limitedEvent, limitedCategory, "General", 100);
        category(freeEvent, freeCategory, "General", 100);
    }

    @AfterEach
    void cleanUp() {
        for (String phone : phones) {
            jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE phone_number = ?)",
                    phone);
            jdbc.update("DELETE FROM bookings WHERE phone_number = ?", phone);
        }
        deleteSeeded();
    }

    @Test
    void oneUnpaidBookingPerPhone_thenTheLimitCountsWhatIsPaid() throws Exception {
        String phone = newPhone();
        book(limitedEvent, limitedCategory, phone, 2).andExpect(status().isCreated());

        // While it is unpaid, the phone cannot book the event again.
        book(limitedEvent, limitedCategory, phone, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("OPEN_BOOKING_EXISTS"))
                .andExpect(jsonPath("$.data.holdExpiresAt").exists());

        // Paid: 2 of 4 held, so 3 more is refused and 2 more is fine.
        jdbc.update("UPDATE bookings SET status = 'CONFIRMED', expires_at = NULL WHERE phone_number = ?", phone);
        book(limitedEvent, limitedCategory, phone, 3)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("TICKET_LIMIT_REACHED"))
                .andExpect(jsonPath("$.data.limit").value(4))
                .andExpect(jsonPath("$.data.remaining").value(2))
                .andExpect(jsonPath("$.message").value(
                        "You can book only 2 more tickets for this event with this phone number (the limit is 4 tickets)."));
        book(limitedEvent, limitedCategory, phone, 2).andExpect(status().isCreated());
        assertThat(placesHeld(phone)).isEqualTo(4);
        assertThat(refused("limit")).isPositive();
    }

    @Test
    void askingForMoreThanTheLimitAtOnce_isRefused_andNothingIsHeld() throws Exception {
        String phone = newPhone();
        book(limitedEvent, limitedCategory, phone, 5)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("TICKET_LIMIT_REACHED"))
                .andExpect(jsonPath("$.data.remaining").value(4))
                .andExpect(jsonPath("$.message").value("You can book at most 4 tickets for this event."));
        assertThat(placesHeld(phone)).isZero();
        assertThat(remaining(limitedCategory)).isEqualTo(100);
    }

    @Test
    void aCancelledBooking_freesItsTickets() throws Exception {
        String phone = newPhone();
        book(limitedEvent, limitedCategory, phone, 4).andExpect(status().isCreated());
        jdbc.update("UPDATE bookings SET status = 'CANCELLED', cancel_reason = 'EXPIRED' WHERE phone_number = ?",
                phone);
        book(limitedEvent, limitedCategory, phone, 4).andExpect(status().isCreated());
    }

    @Test
    void anEventWithNoLimit_isUnchanged() throws Exception {
        String phone = newPhone();
        book(freeEvent, freeCategory, phone, 5).andExpect(status().isCreated());
        book(freeEvent, freeCategory, phone, 5).andExpect(status().isCreated());
        assertThat(placesHeld(phone)).isEqualTo(10);
    }

    @Test
    void tenBookingsOfOnePhoneAtOnce_onlyOneGetsThrough() throws Exception {
        String phone = newPhone();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    MvcResult result = book(limitedEvent, limitedCategory, phone, 1).andReturn();
                    return result.getResponse().getStatus();
                }));
            }
            start.countDown();
            int created = 0;
            int conflicts = 0;
            for (Future<Integer> f : results) {
                int code = f.get(60, TimeUnit.SECONDS);
                if (code == 201) {
                    created++;
                } else if (code == 409) {
                    conflicts++;
                }
            }
            assertThat(created).isEqualTo(1);
            assertThat(conflicts).isEqualTo(9);
            assertThat(placesHeld(phone)).isEqualTo(1);
            assertThat(remaining(limitedCategory)).isEqualTo(99);
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- helpers ----------------------------------------------------------------

    private String newPhone() {
        String phone = "+26377" + (1_000_000 + (int) (Math.random() * 8_999_999));
        phones.add(phone);
        return phone;
    }

    private ResultActions book(UUID eventId, UUID categoryId, String phone, int tickets) throws Exception {
        StringBuilder seats = new StringBuilder();
        for (int i = 0; i < tickets; i++) {
            seats.append(i == 0 ? "" : ",").append("{\"categoryId\":\"").append(categoryId).append("\"}");
        }
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[%s]}
                """.formatted(eventId, phone, seats)));
    }

    private long placesHeld(String phone) {
        Long n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM booking_items i JOIN bookings b ON b.id = i.booking_id
                WHERE b.phone_number = ? AND b.status <> 'CANCELLED'
                """, Long.class, phone);
        return n == null ? 0 : n;
    }

    private double refused(String reason) {
        return meterRegistry.get(BookingMetrics.TICKET_LIMIT_REFUSED).tag("reason", reason).counter().count();
    }
}
