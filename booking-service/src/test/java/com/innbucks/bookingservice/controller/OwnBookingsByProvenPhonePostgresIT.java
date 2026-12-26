package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "My booking" is a booking on the phone number the session proved: on the list,
 * by id, by confirmation number, on a cancel and on a postponement refund. The
 * email on a booking is whatever the buyer or the seller typed, so an email that
 * matches the caller's sign-in name opens nothing.
 *
 * <p>Through the real filter chain with real signed JWTs, against Postgres.
 */
class OwnBookingsByProvenPhonePostgresIT extends BookingStockPostgresTestBase {

    private static final String OTHER_PHONE = "+263772999888";

    private final UUID category = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        category(UUID.randomUUID(), category, "General", 5);
    }

    @AfterEach
    void tearDown() {
        deleteSeeded();
    }

    @Test
    void theEmailOnABooking_opensNothing_onAnotherPhone() throws Exception {
        Booking hold = hold("buyer@example.com");

        opensNothing(hold, appSession("buyer@example.com", OTHER_PHONE));
    }

    @Test
    void aPasswordSession_opensNothing_evenOnTheBookingsOwnEmailAndNumber() throws Exception {
        Booking hold = hold("buyer@example.com");

        opensNothing(hold, bearer("buyer@example.com", List.of("CUSTOMER"), Map.of("phoneNumber", BUYER_PHONE)));
    }

    @Test
    void anAgent_neverReadsASaleAsTheirOwn_whateverTheyTypeAsTheEmail() throws Exception {
        UUID agentId = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        // The agent's email, and the agent's own number in the email's place:
        // the sign-in name of an app account with an email, and of one without.
        for (String typed : List.of("agent@example.com", OTHER_PHONE)) {
            Booking sale = hold(typed);
            jdbc.update("UPDATE bookings SET sold_by_agent_id = ?, sold_by_user_uuid = ?, sold_by_name = 'Agent' "
                    + "WHERE id = ?", agentId, account, sale.getId());

            opensNothing(sale, appSession(typed, OTHER_PHONE));
        }
    }

    @Test
    void theBuyer_readsAndCancelsABookingOnTheirPhone_whateverItsEmail() throws Exception {
        String buyer = appSession(BUYER_PHONE, BUYER_PHONE);
        for (String typed : new String[]{"someone.else@example.com", null}) {
            Booking hold = hold(typed);

            mvc.perform(get("/bookings/" + hold.getId()).header("Authorization", buyer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].qrCode").value(startsWith("data:image/png;base64,")));
            mvc.perform(get("/bookings/confirmation/" + hold.getConfirmationNumber()).header("Authorization", buyer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].qrCode").value(startsWith("data:image/png;base64,")));
            mvc.perform(patch("/bookings/" + hold.getId() + "/cancel").header("Authorization", buyer))
                    .andExpect(status().isOk());
            assertThat(statusOf(hold.getId())).isEqualTo("CANCELLED");
        }
    }

    @Test
    void myBookings_areTheOnesMadeInTheAppOnThatPhone_beforeAndAfterTheAccountHadAnEmail() throws Exception {
        // The app stamps the sign-in name, which is the phone until the account
        // has an email.
        Booking before = hold(BUYER_PHONE);
        Booking after = hold("buyer@example.com");
        // Bought as a guest with another email: on "my tickets" once paid, as
        // it always was, not on this list.
        hold("guest@example.com");

        mvc.perform(get("/bookings/my").header("Authorization", appSession("buyer@example.com", BUYER_PHONE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].confirmationNumber",
                        containsInAnyOrder(before.getConfirmationNumber(), after.getConfirmationNumber())));
    }

    @Test
    void myBookings_comeNewestFirst_aPageAtATime_withAQrOnAPaidOneOnly() throws Exception {
        LocalDateTime start = LocalDateTime.now(ZoneOffset.UTC).minusHours(1);
        Booking oldest = madeAt(hold(BUYER_PHONE), start);
        // Two made at the same instant keep one order between them, page after page.
        Booking[] together = {madeAt(hold(BUYER_PHONE), start.plusMinutes(1)),
                madeAt(hold(BUYER_PHONE), start.plusMinutes(1))};
        Booking paid = madeAt(hold(BUYER_PHONE), start.plusMinutes(2));
        jdbc.update("UPDATE bookings SET status = 'CONFIRMED' WHERE id = ?", paid.getId());
        List<String> sameInstant = jdbc.queryForList("SELECT confirmation_number FROM bookings WHERE id IN (?, ?) "
                + "ORDER BY id DESC", String.class, together[0].getId(), together[1].getId());
        String session = appSession(BUYER_PHONE, BUYER_PHONE);

        mvc.perform(get("/bookings/my").param("size", "2").header("Authorization", session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].confirmationNumber",
                        contains(paid.getConfirmationNumber(), sameInstant.get(0))))
                .andExpect(jsonPath("$.data[0].items[0].qrCode").value(startsWith("data:image/png;base64,")))
                .andExpect(jsonPath("$.data[1].status").value("PENDING"))
                .andExpect(jsonPath("$.data[1].items[0].ticketNumber").isNotEmpty())
                .andExpect(jsonPath("$.data[1].items[0].qrCode").value(nullValue()));
        mvc.perform(get("/bookings/my").param("size", "2").param("page", "1").header("Authorization", session))
                .andExpect(jsonPath("$.data[*].confirmationNumber",
                        contains(sameInstant.get(1), oldest.getConfirmationNumber())));
        for (String beyond : List.of("2", String.valueOf(Integer.MAX_VALUE))) {
            mvc.perform(get("/bookings/my").param("size", "2").param("page", beyond).header("Authorization", session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(0)));
        }
        // A client that asks for no page still gets them all in one.
        mvc.perform(get("/bookings/my").header("Authorization", session))
                .andExpect(jsonPath("$.data", hasSize(4)));
    }

    @Test
    void aReadByPhone_isTheNewestTwoHundredPaidBookings_andMyBookingsTheNewestHundred() throws Exception {
        Booking old = madeAt(hold(BUYER_PHONE), LocalDateTime.now(ZoneOffset.UTC).minusDays(2));
        jdbc.update("UPDATE bookings SET status = 'CONFIRMED' WHERE id = ?", old.getId());
        // 200 newer paid ones and 20 unpaid ones newer still, with no tickets.
        jdbc.update("""
                INSERT INTO bookings (id, user_email, phone_number, event_id, confirmation_number, status,
                                      total_amount, created_at, updated_at, version)
                SELECT gen_random_uuid(), ?, ?, ?, 'INN-LIST-' || n, CASE WHEN n <= 200 THEN 'CONFIRMED' ELSE 'PENDING' END,
                       10, now() AT TIME ZONE 'UTC' - make_interval(mins => 300 - n), now() AT TIME ZONE 'UTC', 0
                FROM generate_series(1, 220) n
                """, BUYER_PHONE, BUYER_PHONE, old.getEventId());
        try {
            String session = appSession(BUYER_PHONE, BUYER_PHONE);

            mvc.perform(get("/bookings/phone/" + BUYER_PHONE).header("Authorization", session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(200)))
                    .andExpect(jsonPath("$.data[0].confirmationNumber").value("INN-LIST-200"))
                    .andExpect(jsonPath("$.data[199].confirmationNumber").value("INN-LIST-1"));
            mvc.perform(get("/bookings/me/tickets").header("Authorization", session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(200)));
            mvc.perform(get("/bookings/my").param("size", "5000").header("Authorization", session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(100)))
                    .andExpect(jsonPath("$.data[0].confirmationNumber").value("INN-LIST-220"));
        } finally {
            jdbc.update("DELETE FROM bookings WHERE confirmation_number LIKE 'INN-LIST-%'");
        }
    }

    private Booking madeAt(Booking booking, LocalDateTime when) {
        jdbc.update("UPDATE bookings SET created_at = ? WHERE id = ?", when, booking.getId());
        return booking;
    }

    /** An unpaid hold on {@link #BUYER_PHONE} with this typed email. */
    private Booking hold(String typedEmail) {
        Booking hold = seedBooking(Booking.BookingStatus.PENDING,
                LocalDateTime.now(ZoneOffset.UTC).plusMinutes(10), category);
        jdbc.update("UPDATE bookings SET user_email = ? WHERE id = ?", typedEmail, hold.getId());
        return hold;
    }

    private void opensNothing(Booking booking, String session) throws Exception {
        mvc.perform(get("/bookings/my").header("Authorization", session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        mvc.perform(get("/bookings/" + booking.getId()).header("Authorization", session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(get("/bookings/confirmation/" + booking.getConfirmationNumber())
                        .header("Authorization", session))
                .andExpect(status().isNotFound());
        mvc.perform(post("/bookings/" + booking.getId() + "/postponement-refund").header("Authorization", session))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/bookings/" + booking.getId() + "/cancel").header("Authorization", session))
                .andExpect(status().isForbidden());
        assertThat(statusOf(booking.getId())).isEqualTo("PENDING");
        assertThat(remaining(category)).as("nothing went back on sale").isEqualTo(5);
    }
}
