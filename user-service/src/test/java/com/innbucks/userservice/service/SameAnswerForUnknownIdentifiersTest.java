package com.innbucks.userservice.service;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.client.WhatsAppNotificationClient;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.repository.PendingRegistrationRepository;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.RoleRepository;
import com.innbucks.userservice.repository.StaffProfileRepository;
import com.innbucks.userservice.repository.TenantProfileRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.security.SupportPortalAgents;
import com.innbucks.userservice.security.TokenVersionPublisher;
import com.innbucks.userservice.testsupport.BuiltInRoleRows;
import com.innbucks.userservice.testsupport.InMemoryTokenVersionBumper;
import com.innbucks.userservice.testsupport.RecordingTransactionManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Forgot-password and the business-registration code answer an identifier that
 * has no account exactly as they answer one that does (2026-12-17, bot-abuse
 * batch 5): the same 200 for the first three, the same 429 (message and wait)
 * from the fourth, the same 429 while the cell's SMS ceiling is reached, and no
 * delivery failure that reaches only a real account's caller.
 *
 * <p>Drives the REAL {@link OtpService} quota (over an in-memory table of
 * {@code otps} / {@code otp_retry_attempts} rows keyed like the real ones) under
 * the real {@link PasswordResetService} and {@link BusinessRegistrationService}.
 * Before the change, a number with no account was never counted: its fourth
 * forgot-password was a 200 while an account's was a 429, and the phone-code
 * endpoint answered 409 / 400 / 200 by the kind of account.
 */
class SameAnswerForUnknownIdentifiersTest {

    private static final OtpHasher HASHER = new OtpHasher("test-otp-hmac-secret-unit-tests-0123456789");
    private static final String KNOWN_PHONE = "+263771234567";
    private static final String UNKNOWN_PHONE = "+263771234568";
    private static final String KNOWN_EMAIL = "tariro@example.com";
    private static final String UNKNOWN_EMAIL = "nobody@example.com";

    private final Map<String, Otp> codes = new ConcurrentHashMap<>();
    private final Map<String, OtpRetryAttempt> quotas = new ConcurrentHashMap<>();
    private final List<Runnable> queued = new ArrayList<>();

    private UserRepository users;
    private SmsNotificationClient sms;
    private WhatsAppNotificationClient whatsApp;
    private EmailNotificationClient email;
    private OtpCellCeiling ceiling;
    private OtpService otp;
    private PasswordResetService resets;
    private BusinessRegistrationService businesses;
    private ServiceRequestService serviceRequests;
    private SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() {
        OtpRepository otps = mock(OtpRepository.class);
        when(otps.findByPhoneNumber(anyString())).thenAnswer(i -> Optional.ofNullable(codes.get(i.<String>getArgument(0))));
        when(otps.save(any(Otp.class))).thenAnswer(i -> {
            Otp o = i.getArgument(0);
            codes.put(o.getPhoneNumber(), o);
            return o;
        });
        doAnswer(i -> {
            codes.remove(i.<Otp>getArgument(0).getPhoneNumber());
            return null;
        }).when(otps).delete(any(Otp.class));
        doAnswer(i -> codes.remove(i.<String>getArgument(0)) == null ? 0 : 1)
                .when(otps).deleteByPhoneNumber(anyString());
        OtpRetryAttemptRepository retries = mock(OtpRetryAttemptRepository.class);
        when(retries.findByPhoneNumber(anyString()))
                .thenAnswer(i -> Optional.ofNullable(quotas.get(i.<String>getArgument(0))));
        when(retries.save(any(OtpRetryAttempt.class))).thenAnswer(i -> {
            OtpRetryAttempt a = i.getArgument(0);
            quotas.put(a.getPhoneNumber(), a);
            return a;
        });
        doAnswer(i -> {
            quotas.remove(i.<OtpRetryAttempt>getArgument(0).getPhoneNumber());
            return null;
        }).when(retries).delete(any(OtpRetryAttempt.class));

        users = mock(UserRepository.class);
        sms = mock(SmsNotificationClient.class);
        whatsApp = mock(WhatsAppNotificationClient.class);
        email = mock(EmailNotificationClient.class);
        ceiling = mock(OtpCellCeiling.class);
        when(ceiling.claim(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.ALLOWED, 0));
        when(ceiling.peek(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.ALLOWED, 0));
        meters = new SimpleMeterRegistry();

        otp = new OtpService(otps, HASHER, retries, users, mock(CustomerProfileRepository.class),
                mock(PendingRegistrationRepository.class), mock(LoyaltyServiceClient.class), whatsApp, sms, email);
        otp.setTransactionManager(new RecordingTransactionManager());
        otp.setCellCeiling(ceiling);
        otp.setMeterRegistry(meters);
        // The notification executor, held so a test decides when the message leaves.
        otp.setNotificationExecutor(queued::add);

        RoleRepository roles = mock(RoleRepository.class);
        BuiltInRoleRows.stub(roles);
        resets = new PasswordResetService(otp, users, mock(PasswordEncoder.class), mock(RefreshTokenRepository.class),
                mock(AuditService.class), mock(org.springframework.context.ApplicationEventPublisher.class),
                new InMemoryTokenVersionBumper(mock(TokenVersionPublisher.class)),
                new RoleGrantGuard(users, roles), mock(StaffEligibility.class), mock(SupportPortalAgents.class));

        StaffProfileRepository staffProfiles = mock(StaffProfileRepository.class);
        when(staffProfiles.findAllByContactPhoneIn(any())).thenReturn(List.of());
        serviceRequests = mock(ServiceRequestService.class);
        businesses = new BusinessRegistrationService(users, staffProfiles, mock(TenantProfileRepository.class),
                serviceRequests, otp, mock(AuditService.class));

        User customer = User.builder().id(32L).userUuid(UUID.randomUUID()).phoneNumber(KNOWN_PHONE)
                .email(KNOWN_EMAIL).roles(User.roleNames(User.Role.CUSTOMER)).active(true).approved(true).build();
        when(users.findByPhoneNumber(KNOWN_PHONE)).thenReturn(Optional.of(customer));
        when(users.findByEmail(KNOWN_EMAIL)).thenReturn(Optional.of(customer));
        when(users.findByPhoneNumber(UNKNOWN_PHONE)).thenReturn(Optional.empty());
        when(users.findByEmail(UNKNOWN_EMAIL)).thenReturn(Optional.empty());
    }

    /** Five requests; what each answered: "ok", or the 429's message. */
    private static List<String> fiveAnswers(Runnable request) {
        List<String> answers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Throwable t = catchThrowable(request::run);
            if (t == null) {
                answers.add("ok");
            } else {
                assertThat(t).isInstanceOf(OtpService.OtpRateLimitException.class);
                // The lockout's minutes left round down as the clock moves (30, then 29
                // a moment later): a 30-minute lockout reads 29 or 30, account or not.
                answers.add(t.getMessage().replace("in 29 minute", "in 30 minute"));
            }
        }
        return answers;
    }

    private static final List<String> THREE_THEN_LOCKED = List.of("ok", "ok", "ok",
            "Too many OTP requests. Try again in 30 minute(s).",
            "Too many OTP requests. Try again in 30 minute(s).");

    @Test
    @DisplayName("forgot-password by phone: the 4th request is the same 429 for a number with no account")
    void forgotPasswordByPhone_answersAlike() {
        List<String> known = fiveAnswers(() -> resets.requestReset(KNOWN_PHONE, null));
        List<String> unknown = fiveAnswers(() -> resets.requestReset(UNKNOWN_PHONE, null));

        assertThat(known).isEqualTo(THREE_THEN_LOCKED);
        assertThat(unknown).isEqualTo(known);
        // The unknown number's lockout is stored exactly like the account's.
        assertThat(quotas.get(UNKNOWN_PHONE).getLockedUntil()).isNotNull();
        assertThat(quotas.get(UNKNOWN_PHONE).getAttemptCount()).isEqualTo(quotas.get(KNOWN_PHONE).getAttemptCount());
        // Only the account was ever issued a code.
        assertThat(codes).containsOnlyKeys(KNOWN_PHONE);
    }

    @Test
    @DisplayName("forgot-password by email: the 4th request is the same 429 for an address with no account")
    void forgotPasswordByEmail_answersAlike() {
        List<String> known = fiveAnswers(() -> resets.requestReset(null, KNOWN_EMAIL));
        List<String> unknown = fiveAnswers(() -> resets.requestReset(null, UNKNOWN_EMAIL));

        assertThat(known).isEqualTo(THREE_THEN_LOCKED);
        assertThat(unknown).isEqualTo(known);
        assertThat(codes).containsOnlyKeys(KNOWN_EMAIL);
        // An email never touches the cell's SMS ceiling, account or not.
        verify(ceiling, never()).claim(any());
        verify(ceiling, never()).peek(any());
    }

    @Test
    @DisplayName("the daily cap: the 21st request in a day is the same 429 for an identifier with no account")
    void theDailyCap_answersAlike() {
        for (String key : List.of(KNOWN_PHONE, UNKNOWN_PHONE)) {
            for (int i = 0; i < 20; i++) {
                // Each in a fresh 10-minute window, as the IT does with nextTenMinutes.
                OtpRetryAttempt row = quotas.get(key);
                if (row != null) {
                    row.setWindowStartsAt(row.getWindowStartsAt().minus(java.time.Duration.ofMinutes(11)));
                    row.setLockedUntil(null);
                }
                resets.requestReset(key, null);
            }
        }
        Throwable known = catchThrowable(() -> resets.requestReset(KNOWN_PHONE, null));
        Throwable unknown = catchThrowable(() -> resets.requestReset(UNKNOWN_PHONE, null));

        assertThat(known).isInstanceOf(OtpService.OtpRateLimitException.class);
        assertThat(unknown).isInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage(known.getMessage());
        assertThat(known.getMessage()).matches("Too many OTP requests\\. Try again in 14[0-9]{2} minute\\(s\\)\\.");
    }

    @Test
    @DisplayName("the cell's SMS ceiling: the same 429 for a number with no account, and its count is put back")
    void theCellCeiling_answersAlike() {
        when(ceiling.claim(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.REFUSED, 17));
        when(ceiling.peek(any())).thenReturn(new OtpCellCeiling.Decision(OtpCellCeiling.Outcome.REFUSED, 17));

        Throwable known = catchThrowable(() -> resets.requestReset(KNOWN_PHONE, null));
        Throwable unknown = catchThrowable(() -> resets.requestReset(UNKNOWN_PHONE, null));
        Throwable business = catchThrowable(() -> businesses.sendCode("0771234568"));

        assertThat(known).hasMessage("Too many OTP requests. Try again in 17 minute(s).");
        assertThat(unknown).isInstanceOf(OtpService.OtpRateLimitException.class).hasMessage(known.getMessage());
        assertThat(business).isInstanceOf(OtpService.OtpRateLimitException.class).hasMessage(known.getMessage());
        // A refusal costs neither number anything, as a real send's refusal costs nothing.
        assertThat(quotas).isEmpty();
        assertThat(codes).isEmpty();
        // Only a code that would be sent takes a place under the ceiling.
        verify(ceiling).claim(any());
    }

    @Test
    @DisplayName("a reset code leaves off the request thread: the answer never waits for, or depends on, the send")
    void theResetMessage_leavesAfterTheAnswer_andAFailureNeverReachesTheCaller() {
        doThrow(new NotificationDeliveryException("SMS down")).when(sms).sendSms(anyString(), anyString(), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp down")).when(whatsApp)
                .sendCustomNotification(anyString(), anyString());

        assertThatCode(() -> resets.requestReset(KNOWN_PHONE, null)).doesNotThrowAnyException();
        // Answered: the code is issued and counted, nothing has been sent yet.
        assertThat(codes).containsKey(KNOWN_PHONE);
        assertThat(quotas.get(KNOWN_PHONE).getDailySendCount()).isEqualTo(1);
        verifyNoInteractions(sms, whatsApp);

        // The send runs, fails, and is put back: no code, nothing charged.
        assertThat(queued).hasSize(1);
        assertThatCode(() -> queued.get(0).run()).doesNotThrowAnyException();
        assertThat(codes).isEmpty();
        assertThat(quotas).doesNotContainKey(KNOWN_PHONE);
        assertThat(meters.get(OtpService.BACKGROUND_DELIVERY_METRIC).tag("outcome", "failed").counter().count())
                .isEqualTo(1);
        assertThat(meters.get(OtpService.BACKGROUND_DELIVERY_METRIC).tag("outcome", "sent").counter().count())
                .isZero();
    }

    @Test
    @DisplayName("a delivered reset code is counted sent; an email reset leaves off the thread too")
    void aDeliveredCode_isCountedSent() {
        resets.requestReset(KNOWN_PHONE, null);
        resets.requestReset(null, KNOWN_EMAIL);
        verifyNoInteractions(sms, email);

        queued.forEach(Runnable::run);

        verify(sms).sendSms(eq(KNOWN_PHONE), anyString(), anyString());
        verify(email).sendEmail(eq(KNOWN_EMAIL), anyString(), anyString(), anyString(), any(), any());
        assertThat(meters.get(OtpService.BACKGROUND_DELIVERY_METRIC).tag("outcome", "sent").counter().count())
                .isEqualTo(2);
    }

    @Test
    @DisplayName("the business code: every kind of number spends the same quota and meets the same 429")
    void theBusinessCode_answersEveryKindOfNumberAlike() {
        // An app customer gets codes; a number with no account, and one whose
        // registration is already waiting, are only counted. Same answers.
        when(users.findByPhoneNumber("+263771234569")).thenReturn(Optional.of(User.builder().id(40L)
                .phoneNumber("+263771234569").roles(User.roleNames(User.Role.CUSTOMER)).active(true).approved(true)
                .build()));
        when(serviceRequests.hasPending(eq(40L), anyCollection())).thenReturn(true);

        List<String> customer = fiveAnswers(() -> businesses.sendCode("0771234567"));
        List<String> nobody = fiveAnswers(() -> businesses.sendCode("0771234568"));
        List<String> waiting = fiveAnswers(() -> businesses.sendCode("0771234569"));

        assertThat(customer).isEqualTo(THREE_THEN_LOCKED);
        assertThat(nobody).isEqualTo(customer);
        assertThat(waiting).isEqualTo(customer);
        assertThat(codes).containsOnlyKeys("business-registration:" + KNOWN_PHONE);
        // The message to the customer leaves after the answer.
        verifyNoInteractions(sms, whatsApp);
        assertThat(queued).hasSize(3);
    }

    @Test
    @DisplayName("metrics: registered at zero, then counted by outcome")
    void outcomes_areCounted() {
        resets.setMeterRegistry(meters);
        businesses.setMeterRegistry(meters);
        Supplier<Double> resetSent = () -> meters.get(PasswordResetService.REQUEST_METRIC)
                .tag("outcome", "sent").counter().count();
        Supplier<Double> resetNotSent = () -> meters.get(PasswordResetService.REQUEST_METRIC)
                .tag("outcome", "not_sent").counter().count();
        Supplier<Double> codeNotSent = () -> meters.get(BusinessRegistrationService.CODE_METRIC)
                .tag("outcome", "not_sent").counter().count();
        assertThat(resetSent.get()).isZero();
        assertThat(resetNotSent.get()).isZero();
        assertThat(codeNotSent.get()).isZero();
        assertThat(meters.get(BusinessRegistrationService.CODE_METRIC).tag("outcome", "sent").counter().count())
                .isZero();

        resets.requestReset(KNOWN_PHONE, null);
        resets.requestReset(UNKNOWN_PHONE, null);
        businesses.sendCode("0771234568");

        assertThat(resetSent.get()).isEqualTo(1);
        assertThat(resetNotSent.get()).isEqualTo(1);
        assertThat(codeNotSent.get()).isEqualTo(1);
    }
}
