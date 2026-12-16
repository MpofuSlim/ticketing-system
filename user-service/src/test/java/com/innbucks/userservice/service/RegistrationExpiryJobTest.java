package com.innbucks.userservice.service;

import com.innbucks.userservice.exception.RegistrationRejectionException;
import com.innbucks.userservice.repository.UserRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** TIC-186: registrations nobody approved within 30 days are rejected through the ordinary path. */
class RegistrationExpiryJobTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RegistrationRejectionService rejections = mock(RegistrationRejectionService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private RegistrationExpiryJob job(boolean enabled) {
        return new RegistrationExpiryJob(users, rejections, enabled, Duration.ofDays(30), 100, meters);
    }

    @Test
    @DisplayName("each old registration is rejected with the 30-day reason, as the expiry job")
    void oldRegistrations_areRejected() {
        when(users.findUnapprovedRegistrationsBefore(any(), any(Pageable.class))).thenReturn(List.of(4L, 5L));
        LocalDateTime before = LocalDateTime.now(ZoneOffset.UTC).minusDays(30);

        job(true).expire();

        verify(users).findUnapprovedRegistrationsBefore(
                org.mockito.ArgumentMatchers.argThat(cutoff -> !cutoff.isBefore(before.minusMinutes(1))
                        && !cutoff.isAfter(before.plusMinutes(1))),
                eq(org.springframework.data.domain.PageRequest.of(0, 100)));
        verify(rejections).reject(4L, "It was not approved within 30 days.", RegistrationExpiryJob.ACTOR,
                AuditContext.none());
        verify(rejections).reject(5L, "It was not approved within 30 days.", RegistrationExpiryJob.ACTOR,
                AuditContext.none());
        assertThat(meters.counter("user.registration.expired", "outcome", "deleted").count()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("a refused one is left for a person and the rest still run")
    void aRefusedRegistration_isKept_andTheRunGoesOn() {
        when(users.findUnapprovedRegistrationsBefore(any(), any(Pageable.class))).thenReturn(List.of(4L, 5L));
        doThrow(RegistrationRejectionException.checkUnavailable())
                .when(rejections).reject(eq(4L), any(), any(), any());

        job(true).expire();

        verify(rejections).reject(eq(5L), any(), any(), any());
        assertThat(meters.counter("user.registration.expired", "outcome", "kept").count()).isEqualTo(1.0);
        assertThat(meters.counter("user.registration.expired", "outcome", "deleted").count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("switched off, it reads and deletes nothing")
    void disabled_doesNothing() {
        job(false).expire();

        verifyNoInteractions(users, rejections);
    }

    @Test
    @DisplayName("an expiry under 7 days refuses to start the service")
    void aShortExpiry_failsTheBoot() {
        assertThatThrownBy(() -> new RegistrationExpiryJob(users, rejections, true, Duration.ofDays(1), 100, meters))
                .isInstanceOf(IllegalStateException.class);
    }
}
