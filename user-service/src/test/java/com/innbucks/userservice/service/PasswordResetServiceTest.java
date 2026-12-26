package com.innbucks.userservice.service;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.RefreshTokenRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.TokenVersionPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PasswordResetServiceTest {

    private OtpService otpService;
    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private RefreshTokenRepository refreshTokenRepository;
    private AuditService auditService;
    private org.springframework.context.ApplicationEventPublisher eventPublisher;
    private TokenVersionPublisher tokenVersionPublisher;
    private com.innbucks.userservice.repository.RoleRepository roleRepository;
    private PasswordResetService service;

    private static final String PHONE = "+263771234567";
    private static final String EMAIL = "user@example.com";

    @BeforeEach
    void setUp() {
        otpService = mock(OtpService.class);
        userRepository = mock(UserRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);
        refreshTokenRepository = mock(RefreshTokenRepository.class);
        auditService = mock(AuditService.class);
        eventPublisher = mock(org.springframework.context.ApplicationEventPublisher.class);
        tokenVersionPublisher = mock(TokenVersionPublisher.class);
        // Staff-role classification for the phone-reset refusal reads role rows.
        roleRepository = mock(com.innbucks.userservice.repository.RoleRepository.class);
        com.innbucks.userservice.testsupport.BuiltInRoleRows.stub(roleRepository);
        service = new PasswordResetService(otpService, userRepository, passwordEncoder,
                refreshTokenRepository, auditService, eventPublisher,
                new com.innbucks.userservice.testsupport.InMemoryTokenVersionBumper(tokenVersionPublisher),
                new RoleGrantGuard(userRepository, roleRepository), org.mockito.Mockito.mock(com.innbucks.userservice.service.StaffEligibility.class),
                org.mockito.Mockito.mock(com.innbucks.userservice.security.SupportPortalAgents.class));
    }

    // ---- requestReset --------------------------------------------------------

    @Test
    void requestReset_byPhone_knownUser_sendsPhoneOtp() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(new User()));
        service.requestReset(PHONE, null);
        verify(otpService).sendPasswordResetOtpToPhone(PHONE);
        verify(otpService, never()).sendPasswordResetOtpToEmail(any());
    }

    @Test
    void requestReset_byEmail_knownUser_sendsEmailOtp() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(new User()));
        service.requestReset(null, EMAIL);
        verify(otpService).sendPasswordResetOtpToEmail(EMAIL);
        verify(otpService, never()).sendPasswordResetOtpToPhone(any());
    }

    @Test
    void requestReset_emailWinsWhenBothSupplied() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(new User()));
        service.requestReset(PHONE, EMAIL);
        verify(otpService).sendPasswordResetOtpToEmail(EMAIL);
        verify(otpService, never()).sendPasswordResetOtpToPhone(any());
    }

    @Test
    void requestReset_unknownIdentifier_sendsNothing_butSpendsItsQuota() {
        // 2026-12-17, bot-abuse batch 5: the same quota a real send spends, so
        // the 4th request is the same 429 whether or not the account exists.
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());
        service.requestReset(PHONE, null);
        verify(otpService).countPasswordResetRequest(PHONE, true);
        verify(otpService, never()).sendPasswordResetOtpToPhone(any());
        verify(otpService, never()).sendPasswordResetOtpToEmail(any());
    }

    @Test
    void requestReset_anUnknownEmail_spendsTheEmailsQuota_notAPhones() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());
        service.requestReset(null, EMAIL);
        verify(otpService).countPasswordResetRequest(EMAIL, false);
    }

    @Test
    void requestReset_anUnparseablePhone_isCountedUnderItsTrimmedValue() {
        service.requestReset("  not-a-number ", null);
        verify(otpService).countPasswordResetRequest("not-a-number", true);
    }

    @Test
    void requestReset_anIdentifierLongerThanAnyAccountCanHold_writesNothing() {
        String huge = "a".repeat(250) + "@x.example";
        service.requestReset(null, huge);
        verifyNoInteractions(otpService);
        verify(userRepository, never()).findByEmail(any());
    }

    @Test
    void requestReset_deactivatedAccount_isSilentNoOp() {
        // A reset set while the account is off would be live the moment it was
        // reactivated — a password planted for later. Same 200 as an unknown
        // identifier, so the account's state is not revealed.
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(
                User.builder().id(7L).email(EMAIL).approved(true).active(false).build()));
        service.requestReset(null, EMAIL);
        verify(otpService).countPasswordResetRequest(EMAIL, false);
        verify(otpService, never()).sendPasswordResetOtpToEmail(any());
    }

    @Test
    void requestReset_registrationPendingApproval_isUnchanged() {
        // Inactive but never approved is not "deactivated": the flow is as before.
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(
                User.builder().id(8L).phoneNumber(PHONE).approved(false).active(false).build()));
        service.requestReset(PHONE, null);
        verify(otpService).sendPasswordResetOtpToPhone(PHONE);
    }

    @Test
    void requestReset_neitherProvided_throws() {
        assertThatThrownBy(() -> service.requestReset(null, "  "))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessageContaining("Provide a phone number or email");
    }

    // ---- resetPassword -------------------------------------------------------

    @Test
    void resetPassword_passwordsMismatch_throws_andNeverConsumesOtp() {
        assertThatThrownBy(() -> service.resetPassword(PHONE, null, "123456",
                "newpass12", "different34", AuditContext.none()))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessage("Passwords do not match");
        verifyNoInteractions(otpService);
        verify(userRepository, never()).save(any());
    }

    @Test
    void resetPassword_badOtp_throws_andDoesNotChangePassword() {
        when(otpService.verifyPasswordResetOtp(PHONE, "000000")).thenReturn(false);

        assertThatThrownBy(() -> service.resetPassword(PHONE, null, "000000",
                "newpass12", "newpass12", AuditContext.none()))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessage("Invalid or expired code");
        verify(userRepository, never()).save(any());
        verify(refreshTokenRepository, never()).revokeAllForUser(any(), any());
    }

    @Test
    void resetPassword_deactivatedAccount_isTheWrongCodeAnswer_andChangesNothing() {
        // Closes the race where a code sent just as the account was deactivated
        // survives the deactivation's code sweep: refused before the code is
        // looked at, with the same message as a wrong code.
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(
                User.builder().id(9L).phoneNumber(PHONE).approved(true).active(false).build()));
        when(otpService.verifyPasswordResetOtp(PHONE, "123456")).thenReturn(true);

        assertThatThrownBy(() -> service.resetPassword(PHONE, null, "123456",
                "newpass12", "newpass12", AuditContext.none()))
                .isInstanceOf(AuthService.PasswordChangeException.class)
                .hasMessage("Invalid or expired code");
        verify(otpService, never()).verifyPasswordResetOtp(any(), any());
        verify(userRepository, never()).save(any());
        verify(refreshTokenRepository, never()).revokeAllForUser(any(), any());
        verifyNoInteractions(tokenVersionPublisher, auditService, eventPublisher);
    }

    @Test
    void resetPassword_phonePath_success_setsPassword_revokes_bumps_unlocks() {
        UUID uuid = UUID.randomUUID();
        User user = User.builder()
                .id(5L).userUuid(uuid).phoneNumber(PHONE).password("old-hash")
                .tokenVersion(2L).failedLoginAttempts(4)
                .lockedUntil(Instant.now().plusSeconds(600))
                .build();
        when(otpService.verifyPasswordResetOtp(PHONE, "123456")).thenReturn(true);
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(userRepository.lockById(5L)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(passwordEncoder.encode("newpass12")).thenReturn("new-hash");

        service.resetPassword(PHONE, null, "123456", "newpass12", "newpass12", AuditContext.none());

        assertThat(user.getPassword()).isEqualTo("new-hash");
        assertThat(user.getTokenVersion()).isEqualTo(3L);
        assertThat(user.getFailedLoginAttempts()).isZero();
        assertThat(user.getLockedUntil()).isNull();
        verify(refreshTokenRepository).revokeAllForUser(eq(5L), any());
        verify(auditService).recordSuccess(eq(AuditEventType.AUTH_PASSWORD_RESET),
                any(), any(), any(), any(), any(), any());
        // A07 / CWE-613: the bumped version is mirrored to the shared Redis under
        // the SAME userUuid the JWT carries, so downstream honours the reset.
        verify(tokenVersionPublisher).publishAfterCommit(uuid, 3L);
    }

    @Test
    void resetPassword_emailPath_success_resolvesUserByEmail() {
        User user = User.builder().id(8L).email(EMAIL).password("old").tokenVersion(0L).build();
        when(otpService.verifyPasswordResetOtp(EMAIL, "123456")).thenReturn(true);
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(userRepository.lockById(8L)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(passwordEncoder.encode("newpass12")).thenReturn("new-hash");

        service.resetPassword(null, EMAIL, "123456", "newpass12", "newpass12", AuditContext.none());

        assertThat(user.getPassword()).isEqualTo("new-hash");
        verify(otpService).verifyPasswordResetOtp(EMAIL, "123456");   // OTP keyed by email
        verify(refreshTokenRepository).revokeAllForUser(eq(8L), any());
    }

    /** The account a right code is about to reset; {@code locked} is what its row says once locked. */
    private void aRightCodeFor(User read, User locked) {
        when(otpService.verifyPasswordResetOtp(EMAIL, "123456")).thenReturn(true);
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(read));
        when(userRepository.lockById(read.getId())).thenReturn(Optional.of(locked));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(passwordEncoder.encode("newpass12")).thenReturn("new-hash");
    }

    private void reset() {
        service.resetPassword(null, EMAIL, "123456", "newpass12", "newpass12", AuditContext.none());
    }

    @Test
    void resetPassword_forgetsEveryRememberedDevice() {
        // A remembered device skips the second factor for 30 days, so whoever took
        // the account over before the reset would still have walked in with the
        // password alone. change-password has always cleared it.
        DeviceTrustService trust = mock(DeviceTrustService.class);
        service.setDeviceTrustService(trust);
        User user = User.builder().id(8L).email(EMAIL).password("old").build();
        aRightCodeFor(user, user);

        reset();

        verify(trust).clearTrustForUser(8L);
    }

    @Test
    void resetPassword_asksTheSameQuestionsAgain_onTheLockedRow() {
        // The code check and the hash run between the first look and the change: an
        // account switched off meanwhile must not get a password waiting for the
        // day it is switched back on, and a code proves only the address it went to.
        User read = User.builder().id(8L).email(EMAIL).password("old").approved(true).active(true).build();
        for (User now : java.util.List.of(
                User.builder().id(8L).email(EMAIL).password("old").approved(true).active(false).build(),
                User.builder().id(8L).email("someone-else@example.com").password("old").approved(true).active(true).build())) {
            aRightCodeFor(read, now);

            assertThatThrownBy(this::reset)
                    .isInstanceOf(AuthService.PasswordChangeException.class)
                    .hasMessage("Invalid or expired code");

            assertThat(now.getPassword()).isEqualTo("old");
        }
        verify(userRepository, never()).save(any());
        verify(refreshTokenRepository, never()).revokeAllForUser(any(), any());
        verifyNoInteractions(tokenVersionPublisher, auditService, eventPublisher);
    }

    @Test
    void resetPassword_checksTheCodeAndHashes_withNoTransactionOpen() {
        // The code check commits in a transaction of its own. Inside one of ours it
        // took a second pooled connection while this request held the first, and an
        // anonymous burst of these could leave every request holding one and waiting
        // for another.
        service.setTransactionManager(new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object tx, org.springframework.transaction.TransactionDefinition d) { }
            @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus s) { }
            @Override protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus s) { }
        });
        User user = User.builder().id(8L).email(EMAIL).password("old").build();
        aRightCodeFor(user, user);
        java.util.List<Boolean> open = new java.util.ArrayList<>();
        when(otpService.verifyPasswordResetOtp(EMAIL, "123456")).thenAnswer(inv -> {
            open.add(inTransaction());
            return true;
        });
        when(passwordEncoder.encode("newpass12")).thenAnswer(inv -> {
            open.add(inTransaction());
            return "new-hash";
        });
        when(userRepository.lockById(8L)).thenAnswer(inv -> {
            assertThat(inTransaction()).as("the account is locked inside the write transaction").isTrue();
            return Optional.of(user);
        });

        reset();

        assertThat(open).containsExactly(false, false);
        assertThat(user.getPassword()).isEqualTo("new-hash");
    }

    private static boolean inTransaction() {
        return org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive();
    }
}
