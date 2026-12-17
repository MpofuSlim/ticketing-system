package com.innbucks.userservice.service;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.client.WhatsAppNotificationClient;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.repository.PendingRegistrationRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.testsupport.RecordingTransactionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * How {@link OtpService} uses the cell-wide ceiling ({@link OtpCellCeiling}):
 * asked for every code to a phone once the number's own quota has counted it,
 * never for an email reset, and a refusal sends nothing and puts the number's
 * code and count back, so the refusal costs the number nothing.
 */
class OtpServiceCellCeilingTest {

    private static final String PHONE = "+263771234567";
    private static final OtpHasher HASHER = new OtpHasher("test-otp-hmac-secret-unit-tests-0123456789");

    private OtpRepository otps;
    private OtpRetryAttemptRepository retries;
    private SmsNotificationClient sms;
    private WhatsAppNotificationClient whatsApp;
    private EmailNotificationClient email;
    private OtpCellCeiling ceiling;
    private OtpService service;
    private final AtomicReference<Otp> storedOtp = new AtomicReference<>();
    private final AtomicReference<OtpRetryAttempt> storedRetry = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        otps = mock(OtpRepository.class);
        retries = mock(OtpRetryAttemptRepository.class);
        // Rows behave like a table of one: what was saved is what is read back.
        when(otps.findByPhoneNumber(anyString())).thenAnswer(i -> Optional.ofNullable(storedOtp.get()));
        when(otps.save(any(Otp.class))).thenAnswer(i -> { storedOtp.set(i.getArgument(0)); return i.getArgument(0); });
        doAnswer(i -> { storedOtp.set(null); return null; }).when(otps).delete(any(Otp.class));
        doAnswer(i -> { storedOtp.set(null); return null; }).when(otps).deleteByPhoneNumber(anyString());
        when(retries.findByPhoneNumber(anyString())).thenAnswer(i -> Optional.ofNullable(storedRetry.get()));
        when(retries.save(any(OtpRetryAttempt.class)))
                .thenAnswer(i -> { storedRetry.set(i.getArgument(0)); return i.getArgument(0); });
        doAnswer(i -> { storedRetry.set(null); return null; }).when(retries).delete(any(OtpRetryAttempt.class));

        sms = mock(SmsNotificationClient.class);
        whatsApp = mock(WhatsAppNotificationClient.class);
        email = mock(EmailNotificationClient.class);
        ceiling = mock(OtpCellCeiling.class);
        service = new OtpService(otps, HASHER, retries, mock(UserRepository.class),
                mock(CustomerProfileRepository.class), mock(PendingRegistrationRepository.class),
                mock(LoyaltyServiceClient.class), whatsApp, sms, email);
        service.setTransactionManager(new RecordingTransactionManager());
        service.setCellCeiling(ceiling);
    }

    private void ceilingSays(OtpCellCeiling.Outcome outcome, long wait) {
        when(ceiling.claim(any())).thenReturn(new OtpCellCeiling.Decision(outcome, wait));
    }

    @Test
    void underTheCeiling_theCodeIsSent() {
        ceilingSays(OtpCellCeiling.Outcome.ALLOWED, 0);

        service.sendOtp(PHONE);

        verify(sms).sendSms(org.mockito.ArgumentMatchers.eq(PHONE), anyString(), anyString());
        assertThat(storedRetry.get().getDailySendCount()).isEqualTo(1);
    }

    @Test
    void atTheCeiling_nothingIsSent_theNumbersCountIsPutBack_andTheAnswerIsTheQuotas429() {
        ceilingSays(OtpCellCeiling.Outcome.REFUSED, 17);

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage("Too many OTP requests. Try again in 17 minute(s).");

        verifyNoInteractions(sms, whatsApp);
        // The number had no row before: the refusal leaves none, so its quota and
        // day are untouched, and no code it never received can be guessed.
        assertThat(storedRetry.get()).isNull();
        assertThat(storedOtp.get()).isNull();
    }

    @Test
    void atTheCeiling_aNumbersEarlierCodeStillWorks() {
        ceilingSays(OtpCellCeiling.Outcome.ALLOWED, 0);
        service.sendOtp(PHONE);
        Otp first = storedOtp.get();
        int countAfterFirst = storedRetry.get().getAttemptCount();

        ceilingSays(OtpCellCeiling.Outcome.REFUSED, 5);
        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(OtpService.OtpRateLimitException.class);

        assertThat(storedOtp.get().getCode()).isEqualTo(first.getCode());
        assertThat(storedRetry.get().getAttemptCount()).isEqualTo(countAfterFirst);
        assertThat(storedRetry.get().getDailySendCount()).isEqualTo(1);
    }

    @Test
    void everyPhoneChannelAsks_theGateAndBusinessCodesToo() {
        ceilingSays(OtpCellCeiling.Outcome.ALLOWED, 0);

        service.sendGateSignInCode(PHONE);
        service.sendBusinessRegistrationCode(PHONE);
        service.sendPasswordResetOtpToPhone(PHONE);

        verify(ceiling, org.mockito.Mockito.times(3)).claim(any());
    }

    @Test
    void anEmailReset_isNotCountedAgainstTheCell() {
        ceilingSays(OtpCellCeiling.Outcome.REFUSED, 30);

        service.sendPasswordResetOtpToEmail("someone@example.com");

        verify(ceiling, never()).claim(any());
    }

    @Test
    void watchModeAndAnUnavailableCeiling_stillSend() {
        ceilingSays(OtpCellCeiling.Outcome.OVER_CEILING, 0);
        service.sendOtp(PHONE);
        ceilingSays(OtpCellCeiling.Outcome.UNAVAILABLE, 0);
        service.sendOtp("+263771234568");

        verify(sms, org.mockito.Mockito.times(2)).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void aNumberOverItsOwnQuota_neverAsksTheCell() {
        ceilingSays(OtpCellCeiling.Outcome.ALLOWED, 0);
        for (int i = 0; i < 3; i++) {
            service.sendOtp(PHONE);
        }
        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(OtpService.OtpRateLimitException.class);

        // three sends asked; the quota's refusal did not
        verify(ceiling, org.mockito.Mockito.times(3)).claim(any());
    }

    // ---- count-only requests (2026-12-17, bot-abuse batch 5) ----------------------

    @Test
    void aCountOnlyRequestByPhone_readsTheCeilingWithoutClaiming_andIsRefusedAlike() {
        when(ceiling.peek(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.REFUSED, 17));

        for (Runnable count : java.util.List.<Runnable>of(
                () -> service.countGateSignInRequest(PHONE),
                () -> service.countBusinessRegistrationRequest(PHONE),
                () -> service.countPasswordResetRequest(PHONE, true))) {
            assertThatThrownBy(count::run)
                    .isInstanceOf(OtpService.OtpRateLimitException.class)
                    .hasMessage("Too many OTP requests. Try again in 17 minute(s).");
            // Put back, as a real send's refusal is: it cost the number nothing.
            assertThat(storedRetry.get()).isNull();
        }
        verify(ceiling, never()).claim(any());
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    void aCountOnlyRequest_underTheCeiling_isCounted_andIssuesNoCode() {
        when(ceiling.peek(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.ALLOWED, 0));

        service.countBusinessRegistrationRequest(PHONE);

        assertThat(storedRetry.get().getAttemptCount()).isEqualTo(1);
        assertThat(storedRetry.get().getDailySendCount()).isEqualTo(1);
        assertThat(storedOtp.get()).isNull();
        verify(ceiling, never()).claim(any());
    }

    @Test
    void aCountOnlyEmailRequest_neverAsksTheCell() {
        service.countPasswordResetRequest("someone@example.com", false);

        verifyNoInteractions(ceiling);
        assertThat(storedRetry.get().getAttemptCount()).isEqualTo(1);
    }
}
