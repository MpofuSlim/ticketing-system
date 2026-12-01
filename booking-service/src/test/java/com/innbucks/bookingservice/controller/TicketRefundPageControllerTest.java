package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.refund.PostponementRefundService;
import com.innbucks.bookingservice.service.TicketRenderingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The buyer's refund page (TIC-128): a GET never refunds, the form POST does,
 * and every refusal is a page in the refusal's own words with its status.
 */
class TicketRefundPageControllerTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private PostponementRefundService refunds;
    private TicketRenderingService pages;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        refunds = mock(PostponementRefundService.class);
        pages = mock(TicketRenderingService.class);
        TicketRefundPageController controller = new TicketRefundPageController(refunds, pages);
        ReflectionTestUtils.setField(controller, "publicBaseUrl", "https://api.test");
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private static Booking booking(Booking.BookingStatus status, Booking.CancelReason reason) {
        Booking b = new Booking();
        b.setId(UUID.randomUUID());
        b.setStatus(status);
        b.setCancelReason(reason);
        b.setConfirmationNumber("INN-20261201-ABCDEF");
        b.setLinkToken(TOKEN);
        return b;
    }

    @Test
    void get_showsTheConfirmPage_andRefundsNothing() throws Exception {
        Booking b = booking(Booking.BookingStatus.CONFIRMED, null);
        PostponementRefundService.Offer offer = new PostponementRefundService.Offer("Jazz Night",
                LocalDateTime.of(2026, 12, 14, 7, 15), new BigDecimal("10.00"), "USD", false, false);
        when(refunds.snapshotByViewToken(TOKEN)).thenReturn(b);
        when(refunds.offer(b)).thenReturn(offer);
        when(pages.refundConfirmPageHtml(b, offer, "https://api.test")).thenReturn("<html>confirm</html>");

        mvc.perform(get("/bookings/view/" + TOKEN + "/refund"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string("<html>confirm</html>"));
        verify(refunds, never()).refundByViewToken(any());
    }

    @Test
    void get_whenTheRefundCantBeTaken_saysWhy_withTheRefusalsStatus() throws Exception {
        Booking b = booking(Booking.BookingStatus.CONFIRMED, null);
        when(refunds.snapshotByViewToken(TOKEN)).thenReturn(b);
        when(refunds.offer(b)).thenThrow(new ApiProblemException(HttpStatus.CONFLICT, "REFUND_WINDOW_CLOSED",
                "The time to ask for a refund has passed."));
        when(pages.refundRefusedPageHtml("The time to ask for a refund has passed.", b, "https://api.test"))
                .thenReturn("<html>closed</html>");

        mvc.perform(get("/bookings/view/" + TOKEN + "/refund"))
                .andExpect(status().isConflict())
                .andExpect(content().string("<html>closed</html>"));
    }

    @Test
    void get_ofARefundAlreadyTaken_showsIt() throws Exception {
        Booking b = booking(Booking.BookingStatus.CANCELLED, Booking.CancelReason.POSTPONEMENT_REFUND);
        when(refunds.snapshotByViewToken(TOKEN)).thenReturn(b);
        when(refunds.refundOf(b)).thenReturn(null);
        when(pages.refundDonePageHtml("INN-20261201-ABCDEF", null)).thenReturn("<html>done</html>");

        mvc.perform(get("/bookings/view/" + TOKEN + "/refund"))
                .andExpect(status().isOk())
                .andExpect(content().string("<html>done</html>"));
        verify(refunds, never()).offer(any());
    }

    @Test
    void get_ofAnUnknownToken_is404() throws Exception {
        mvc.perform(get("/bookings/view/" + TOKEN + "/refund")).andExpect(status().isNotFound());
        mvc.perform(get("/bookings/view/not-a-token/refund")).andExpect(status().isNotFound());
    }

    @Test
    void post_takesTheRefund() throws Exception {
        when(refunds.refundByViewToken(TOKEN))
                .thenReturn(new PostponementRefundService.Result("INN-20261201-ABCDEF", "CANCELLED", null));
        when(pages.refundDonePageHtml("INN-20261201-ABCDEF", null)).thenReturn("<html>done</html>");

        mvc.perform(post("/bookings/view/" + TOKEN + "/refund").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string("<html>done</html>"));
    }

    @Test
    void post_refused_unavailable_changed_andUnknown() throws Exception {
        Booking b = booking(Booking.BookingStatus.CONFIRMED, null);
        when(refunds.snapshotByViewToken(TOKEN)).thenReturn(b);
        when(pages.refundRefusedPageHtml(any(), eq(b), eq("https://api.test"))).thenReturn("<html>no</html>");

        when(refunds.refundByViewToken(TOKEN)).thenThrow(new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE,
                "TRY_AGAIN", "We couldn't check the event just now. Please try again."));
        mvc.perform(post("/bookings/view/" + TOKEN + "/refund")).andExpect(status().isServiceUnavailable());

        doThrow(new ObjectOptimisticLockingFailureException(Booking.class, b.getId()))
                .when(refunds).refundByViewToken(TOKEN);
        mvc.perform(post("/bookings/view/" + TOKEN + "/refund")).andExpect(status().isConflict());
        verify(pages).refundRefusedPageHtml(TicketRefundPageController.CHANGED_MESSAGE, b, "https://api.test");

        doThrow(new NotFoundException("Booking not found")).when(refunds).refundByViewToken(TOKEN);
        mvc.perform(post("/bookings/view/" + TOKEN + "/refund")).andExpect(status().isNotFound());
    }
}
