package com.innbucks.userservice.notification;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.event.AccountLockedEvent;
import com.innbucks.userservice.event.AccountSecurityAlertEvent;
import com.innbucks.userservice.event.UserDeactivatedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AccountSecurityNotificationListenerTest {

    private EmailNotificationClient email;
    private SmsNotificationClient sms;
    private AccountSecurityNotificationListener listener;

    @BeforeEach
    void setUp() {
        email = mock(EmailNotificationClient.class);
        sms = mock(SmsNotificationClient.class);
        listener = new AccountSecurityNotificationListener(email, sms);
    }

    private static AccountLockedEvent event(boolean customer, String email, String phone) {
        return new AccountLockedEvent(1L, "Tariro", email, phone, customer,
                Instant.parse("2026-06-24T09:30:00Z"));
    }

    @Test
    void customerLock_usesInnBucksBrand_onBothChannels() {
        listener.onAccountLocked(event(true, "a@b.com", "+263771234567"));

        verify(email).sendEmail(eq("a@b.com"), contains("InnBucks"), contains("InnBucks"),
                startsWith("ACCOUNT-LOCKED-"));
        verify(sms).sendSms(eq("+263771234567"), contains("InnBucks"), startsWith("ACCOUNT-LOCKED-"));
    }

    @Test
    void systemUserLock_usesFoundryBrand() {
        listener.onAccountLocked(event(false, "ops@b.com", null));

        verify(email).sendEmail(eq("ops@b.com"), contains("InnBucks Foundry"), contains("InnBucks Foundry"), anyString());
        verify(sms, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void noEmail_smsOnly() {
        listener.onAccountLocked(event(true, null, "+263771234567"));

        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
        verify(email, never()).sendEmail(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void emailFailure_smsStillSent() {
        doThrow(new NotificationDeliveryException("gw down"))
                .when(email).sendEmail(anyString(), anyString(), anyString(), anyString());

        assertThatCode(() -> listener.onAccountLocked(event(true, "a@b.com", "+263771234567")))
                .doesNotThrowAnyException();
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void fc111_aLockTheGateSuppresses_sendsNothing_andOneItAllows_sendsBoth() {
        AccountLockAlertGate gate = mock(AccountLockAlertGate.class);
        listener.setLockAlertGate(gate);
        org.mockito.Mockito.when(gate.claim(1L)).thenReturn(false, true);

        listener.onAccountLocked(event(true, "a@b.com", "+263771234567"));
        verify(email, never()).sendEmail(anyString(), anyString(), anyString(), anyString());
        verify(sms, never()).sendSms(anyString(), anyString(), anyString());

        listener.onAccountLocked(event(true, "a@b.com", "+263771234567"));
        verify(email).sendEmail(eq("a@b.com"), anyString(), anyString(), anyString());
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    @Test
    void fc111_otherSecurityAlerts_areNeverGated() {
        AccountLockAlertGate gate = mock(AccountLockAlertGate.class);
        listener.setLockAlertGate(gate);

        listener.onSecurityAlert(new AccountSecurityAlertEvent(1L, "Tariro", "a@b.com", null, true,
                AccountSecurityAlertEvent.Type.PASSWORD_CHANGED));

        verify(email).sendEmail(eq("a@b.com"), anyString(), anyString(), anyString());
        org.mockito.Mockito.verifyNoInteractions(gate);
    }

    // ------------------------------------------------------------------
    // onSecurityAlert (password changed/reset, MFA on/off)
    // ------------------------------------------------------------------

    private static AccountSecurityAlertEvent alert(boolean customer, String email, String phone,
                                                   AccountSecurityAlertEvent.Type type) {
        return new AccountSecurityAlertEvent(7L, "Tariro", email, phone, customer, type);
    }

    @Test
    void passwordChanged_customer_bothChannels_innBucksBrand() {
        listener.onSecurityAlert(alert(true, "a@b.com", "+263771234567",
                AccountSecurityAlertEvent.Type.PASSWORD_CHANGED));

        verify(email).sendEmail(eq("a@b.com"), contains("InnBucks"), contains("password"),
                eq("SECURITY-PASSWORD_CHANGED-7"));
        verify(sms).sendSms(eq("+263771234567"), contains("password"), eq("SECURITY-PASSWORD_CHANGED-7"));
    }

    @Test
    void passwordReset_systemUser_usesFoundryBrand() {
        listener.onSecurityAlert(alert(false, "ops@b.com", null,
                AccountSecurityAlertEvent.Type.PASSWORD_RESET));

        verify(email).sendEmail(eq("ops@b.com"), contains("InnBucks Foundry"), contains("InnBucks Foundry"),
                eq("SECURITY-PASSWORD_RESET-7"));
        verify(sms, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void mfaEnabled_message_saysTurnedOn_andNoActionNeeded() {
        listener.onSecurityAlert(alert(true, "a@b.com", "+263771234567",
                AccountSecurityAlertEvent.Type.MFA_ENABLED));

        verify(email).sendEmail(eq("a@b.com"), anyString(), contains("turned ON"),
                eq("SECURITY-MFA_ENABLED-7"));
        verify(sms).sendSms(eq("+263771234567"), contains("no action is needed"),
                eq("SECURITY-MFA_ENABLED-7"));
    }

    @Test
    void mfaDisabled_message_saysTurnedOff_andWarns() {
        listener.onSecurityAlert(alert(true, "a@b.com", "+263771234567",
                AccountSecurityAlertEvent.Type.MFA_DISABLED));

        verify(sms).sendSms(eq("+263771234567"), contains("turned OFF"), eq("SECURITY-MFA_DISABLED-7"));
        verify(email).sendEmail(eq("a@b.com"), anyString(), contains("reset your password"),
                eq("SECURITY-MFA_DISABLED-7"));
    }

    @Test
    void passwordChangeLocked_tellsTheOwnerWhatHappened_andWhatToDo() {
        listener.onSecurityAlert(alert(false, "ops@b.com", "+263771234567",
                AccountSecurityAlertEvent.Type.PASSWORD_CHANGE_LOCKED));

        String expected = "Hi Tariro,\n\nFor your security, changing the password on your InnBucks Foundry account is "
                + "paused, because someone signed in to it entered the wrong current password too many times. "
                + "If this wasn't you, reset your password immediately and contact support.\n\n"
                + "— The InnBucks Foundry Team";
        verify(email).sendEmail(eq("ops@b.com"), contains("InnBucks Foundry"), eq(expected),
                eq("SECURITY-PASSWORD_CHANGE_LOCKED-7"));
        verify(sms).sendSms(eq("+263771234567"), eq(expected), eq("SECURITY-PASSWORD_CHANGE_LOCKED-7"));
    }

    @Test
    void securityAlert_emailFailure_smsStillSent() {
        doThrow(new NotificationDeliveryException("gw down"))
                .when(email).sendEmail(anyString(), anyString(), anyString(), anyString());

        assertThatCode(() -> listener.onSecurityAlert(alert(true, "a@b.com", "+263771234567",
                AccountSecurityAlertEvent.Type.PASSWORD_CHANGED)))
                .doesNotThrowAnyException();
        verify(sms).sendSms(eq("+263771234567"), anyString(), anyString());
    }

    // ------------------------------------------------------------------
    // onUserDeactivated (account deactivated notice)
    // ------------------------------------------------------------------

    @Test
    void deactivation_emailPrimary_brandAwareForSystemUser() {
        listener.onUserDeactivated(
                new UserDeactivatedEvent(9L, "Tariro", "a@b.com", "+263771234567", false));

        verify(email).sendEmail(eq("a@b.com"), contains("deactivated"), contains("InnBucks Foundry"),
                startsWith("ACCOUNT-DEACTIVATED-"));
        // Email succeeded → SMS fallback must not fire.
        verify(sms, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void deactivation_customer_usesInnBucksBrand_smsFallbackWhenNoEmail() {
        listener.onUserDeactivated(
                new UserDeactivatedEvent(10L, "Rudo", null, "+263772222222", true));

        verify(sms).sendSms(eq("+263772222222"), contains("InnBucks"), startsWith("ACCOUNT-DEACTIVATED-"));
        verify(email, never()).sendEmail(anyString(), anyString(), anyString(), anyString());
    }
}
