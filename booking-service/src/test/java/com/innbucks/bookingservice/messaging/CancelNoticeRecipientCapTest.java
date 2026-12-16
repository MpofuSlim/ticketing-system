package com.innbucks.bookingservice.messaging;

import com.innbucks.bookingservice.client.EmailNotificationClient;
import com.innbucks.bookingservice.client.SmsNotificationClient;
import com.innbucks.bookingservice.client.WhatsAppNotificationClient;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.repository.BookingRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * TIC-187: the cancel notice of an UNPAID hold goes to one email address, and to
 * one phone number, at most three times a day, whoever booked. A refund, a voided
 * cash sale and an organizer's cancellation are never capped, and a Redis that
 * cannot answer sends the notice as before.
 */
class CancelNoticeRecipientCapTest {

    private final BookingRepository repo = mock(BookingRepository.class);
    private final EmailNotificationClient email = mock(EmailNotificationClient.class);
    private final SmsNotificationClient sms = mock(SmsNotificationClient.class);
    private final WhatsAppNotificationClient wa = mock(WhatsAppNotificationClient.class);
    private final NoticeRecipientBudget budget = mock(NoticeRecipientBudget.class);
    private final BookingCancelledNotificationListener listener =
            new BookingCancelledNotificationListener(repo, email, sms, wa);

    {
        listener.setRecipientBudget(budget);
    }

    private Booking booking(Booking.CancelReason reason, boolean availabilityReleased) {
        Booking b = new Booking();
        b.setId(UUID.randomUUID());
        b.setPhoneNumber("+263771234567");
        b.setUserEmail("victim@example.com");
        b.setConfirmationNumber("INN-20261216-A1B2C3");
        b.setStatus(Booking.BookingStatus.CANCELLED);
        b.setCancelReason(reason);
        b.setAvailabilityReleased(availabilityReleased);
        b.setPaymentOpenUntil(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        when(repo.findById(b.getId())).thenReturn(Optional.of(b));
        return b;
    }

    private void fire(Booking b) {
        listener.onBookingCancelled(BookingDomainEvent.BookingCancelled.of(b, b.getCancelReason()));
    }

    @Test
    void aLapsedHold_whoseRecipientsHadTheirAllowance_messagesNobody() {
        when(budget.trySpend(any(), any())).thenReturn(false);

        fire(booking(Booking.CancelReason.EXPIRED, false));

        verify(budget).trySpend(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com");
        verify(budget).trySpend(NoticeRecipientBudget.Channel.PHONE, "+263771234567");
        verifyNoInteractions(email, sms, wa);
    }

    @Test
    void eachSideIsCappedOnItsOwn() {
        when(budget.trySpend(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com")).thenReturn(false);
        when(budget.trySpend(NoticeRecipientBudget.Channel.PHONE, "+263771234567")).thenReturn(true);

        fire(booking(Booking.CancelReason.EXPIRED, false));

        verifyNoInteractions(email);
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void aCustomerCancel_ofAnUnpaidHold_isCappedToo() {
        when(budget.trySpend(any(), any())).thenReturn(false);

        fire(booking(Booking.CancelReason.CUSTOMER_CANCELLED, false));

        verifyNoInteractions(email, sms, wa);
    }

    @Test
    void withinTheAllowance_bothSidesAreSent() {
        when(budget.trySpend(any(), any())).thenReturn(true);

        fire(booking(Booking.CancelReason.EXPIRED, false));

        verify(email).sendEmail(eq("victim@example.com"), anyString(), anyString(), anyString());
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void aRefund_isNeverCapped() {
        fire(booking(Booking.CancelReason.ADMIN_REVERSED, true));

        verifyNoInteractions(budget);
        verify(email).sendEmail(eq("victim@example.com"), anyString(), anyString(), anyString());
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void aVoidedCashSale_isNeverCapped() {
        fire(booking(Booking.CancelReason.CASH_VOIDED, false));

        verifyNoInteractions(budget);
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void anOrganizersCancellation_isNeverCapped() {
        fire(booking(Booking.CancelReason.ORGANIZER_CANCELLED, true));

        verifyNoInteractions(budget);
        verify(email).sendEmail(eq("victim@example.com"), anyString(), anyString(), anyString());
    }

    @Test
    void aRedisThatCannotAnswer_sendsTheNotice() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        NoticeRecipientBudget real = new NoticeRecipientBudget(redis, registry, 3, Duration.ofHours(24));

        assertThat(real.trySpend(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com")).isTrue();
        assertThat(registry.get("booking.cancel_notice.budget_unavailable").counter().count()).isEqualTo(1.0);
    }

    @Test
    void theCountersAreRegisteredAtZero_andTheFourthIsCounted() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L, 2L, 3L, 4L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        NoticeRecipientBudget real = new NoticeRecipientBudget(redis, registry, 3, Duration.ofHours(24));
        assertThat(registry.get("booking.cancel_notice.capped").tag("channel", "email").counter().count())
                .isZero();
        assertThat(registry.get("booking.cancel_notice.capped").tag("channel", "phone").counter().count())
                .isZero();

        for (int i = 0; i < 3; i++) {
            assertThat(real.trySpend(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com")).isTrue();
        }
        assertThat(real.trySpend(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com")).isFalse();
        assertThat(registry.get("booking.cancel_notice.capped").tag("channel", "email").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void aBlankRecipient_neverReachesRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        NoticeRecipientBudget real = new NoticeRecipientBudget(redis, new SimpleMeterRegistry(), 3,
                Duration.ofHours(24));

        assertThat(real.trySpend(NoticeRecipientBudget.Channel.PHONE, " ")).isTrue();
        verifyNoInteractions(redis);
    }

    @Test
    void theKeyIsAHash_neverTheRecipient() {
        String key = NoticeRecipientBudget.key(NoticeRecipientBudget.Channel.EMAIL, "victim@example.com");
        assertThat(key).startsWith("notice:cancel:").hasSize("notice:cancel:".length() + 32)
                .doesNotContain("victim");
        assertThat(List.of(NoticeRecipientBudget.normalise(NoticeRecipientBudget.Channel.EMAIL, " A@B.co "),
                NoticeRecipientBudget.normalise(NoticeRecipientBudget.Channel.PHONE, "+263 77-123")))
                .containsExactly("a@b.co", "26377123");
    }
}
