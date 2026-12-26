package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.queue.QueueAdmissionJob;
import com.innbucks.bookingservice.queue.QueueStore;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /bookings on an event with an on-sale queue (TIC-52), through the real
 * filter chain against Postgres: no pass, a pass for another phone or event,
 * or one that ran out is refused before anything is held; the pass the queue
 * gave this phone books. An event with no queue needs none. The queue's
 * Redis store is mocked here; QueueRedisIT runs its scripts against Redis.
 */
class QueuedEventBookingPostgresIT extends BookingStockPostgresTestBase {

    @MockitoBean QueueStore queueStore;
    // The admission job ticks once as the context starts, on the scheduler's
    // thread, and calls the mocked store while @BeforeEach is stubbing it:
    // Mockito then reports a stub on the wrong method (WrongTypeOfReturnValue).
    // The job is QueueRedisIT's subject, not this test's.
    @MockitoBean QueueAdmissionJob queueAdmissionJob;

    private final UUID queued = UUID.randomUUID();
    private final UUID open = UUID.randomUUID();
    private final UUID queuedCategory = UUID.randomUUID();
    private final UUID openCategory = UUID.randomUUID();
    private final String phone = "+26377" + (1_000_000 + (int) (Math.random() * 8_999_999));

    @BeforeEach
    void events() {
        when(eventServiceClient.salesWindow(eq(queued), any())).thenReturn(ApiResult.ok("ok",
                EventSalesWindowDTO.builder().eventId(queued).status(EventSalesWindowDTO.ON_SALE)
                        .queueAdmitPerMinute(300).build()));
        category(queued, queuedCategory, "General", 100);
        category(open, openCategory, "General", 100);
        when(queueStore.pass(anyString())).thenReturn(Optional.empty());
        when(queueStore.pass(hash("good-pass"))).thenReturn(Optional.of(
                new QueueStore.Pass(queued, phone, System.currentTimeMillis() + 600_000)));
        when(queueStore.pass(hash("old-pass"))).thenReturn(Optional.of(
                new QueueStore.Pass(queued, phone, System.currentTimeMillis() - 1_000)));
        when(queueStore.pass(hash("other-phone"))).thenReturn(Optional.of(
                new QueueStore.Pass(queued, "+263779999999", System.currentTimeMillis() + 600_000)));
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE phone_number = ?)",
                phone);
        jdbc.update("DELETE FROM bookings WHERE phone_number = ?", phone);
        deleteSeeded();
    }

    @Test
    void aQueuedEvent_needsThePassThisPhoneWasGiven() throws Exception {
        book(queued, queuedCategory, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.errorCode").value("ADMISSION_PASS_REQUIRED"));
        book(queued, queuedCategory, "made-up")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.errorCode").value("ADMISSION_PASS_INVALID"));
        book(queued, queuedCategory, "other-phone")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.errorCode").value("ADMISSION_PASS_INVALID"));
        book(queued, queuedCategory, "old-pass")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.errorCode").value("ADMISSION_PASS_INVALID"));
        assertThat(remaining(queuedCategory)).isEqualTo(100);

        book(queued, queuedCategory, "good-pass").andExpect(status().isCreated());
        assertThat(remaining(queuedCategory)).isEqualTo(99);
    }

    /** The answer the documentation shows ({@code QueueController}). */
    @Test
    void aFullQueue_saysSo_andWhenToAskAgain() throws Exception {
        when(queueStore.entryOf(any(), anyString())).thenReturn(Optional.empty());
        when(queueStore.join(any(), anyString(), anyString(), any(), anyLong(), any(), any(), any()))
                .thenReturn(new QueueStore.Join(QueueStore.JoinOutcome.FULL, "none"));

        mvc.perform(post("/bookings/queue/" + queued).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"%s\"}".formatted(phone)))
                .andExpect(status().isConflict())
                .andExpect(content().json("""
                        {"code":"409 CONFLICT",
                         "message":"The queue for this event is full right now. Please try again in a few minutes.",
                         "data":{"errorCode":"QUEUE_FULL","retryAfterSeconds":60}}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void anEventWithNoQueue_needsNoPass() throws Exception {
        book(open, openCategory, null).andExpect(status().isCreated());
    }

    private ResultActions book(UUID eventId, UUID categoryId, String pass) throws Exception {
        var request = post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[{"categoryId":"%s"}]}
                """.formatted(eventId, phone, categoryId));
        if (pass != null) {
            request.header("X-Admission-Pass", pass);
        }
        return mvc.perform(request);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
