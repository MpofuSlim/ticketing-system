package com.innbucks.eventservice.upload;

import com.innbucks.eventservice.controller.EventController;
import com.innbucks.eventservice.controller.EventSeriesController;
import com.innbucks.eventservice.dto.CreateEventRequestDTO;
import com.innbucks.eventservice.dto.EventResponseDTO;
import com.innbucks.eventservice.dto.series.SeriesChangeDTO;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import com.innbucks.eventservice.service.EventSeriesService;
import com.innbucks.eventservice.service.EventService;
import com.innbucks.eventservice.service.SeriesEditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Every banner upload, on an event or a series, waits in one line; nothing else does. */
class BannerUploadsTest {

    private static final MockMultipartFile BANNER =
            new MockMultipartFile("eventBanner", "poster.jpg", "image/jpeg", new byte[]{1, 2, 3});

    private final EventService events = mock(EventService.class);
    private final SeriesEditService series = mock(SeriesEditService.class);
    private final EventController eventController = new EventController(events);
    private final EventSeriesController seriesController =
            new EventSeriesController(mock(EventSeriesService.class), series);

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final CountDownLatch saved = new CountDownLatch(1);
    private final AtomicInteger saving = new AtomicInteger();

    @AfterEach
    void letEveryoneOut() throws InterruptedException {
        saved.countDown();
        threads.shutdown();
        assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        assertThat(UploadLine.BANNERS.length()).isZero();
    }

    private static Authentication organizer(UUID id) {
        UsernamePasswordAuthenticationToken session = new UsernamePasswordAuthenticationToken("someone@example.com",
                null, List.of(new SimpleGrantedAuthority("ROLE_EVENT_ORGANIZER")));
        session.setDetails(Map.of(AuthDetailsKeys.USER_UUID, id, AuthDetailsKeys.ORGANIZER_UUID, id));
        return session;
    }

    private <T> T slowly(T answer) throws InterruptedException {
        saving.incrementAndGet();
        assertThat(saved.await(20, TimeUnit.SECONDS)).isTrue();
        return answer;
    }

    private void inLine(int count, Runnable upload) throws InterruptedException {
        for (int i = 0; i < count; i++) {
            int before = UploadLine.BANNERS.length();
            threads.execute(upload);
            for (int n = 0; n < 2000 && UploadLine.BANNERS.length() == before; n++) {
                Thread.sleep(5);
            }
            assertThat(UploadLine.BANNERS.length()).isEqualTo(before + 1);
        }
    }

    @Test
    void bannersShareOneLine_anEventWithoutOneIsCreatedAtOnce() throws Exception {
        when(events.replaceEventBanner(any(), any(), any(), any()))
                .thenAnswer(call -> slowly(new EventResponseDTO()));
        when(series.replaceSeriesBanner(any(), anyBoolean(), any(), any()))
                .thenAnswer(call -> slowly(SeriesChangeDTO.builder().build()));
        when(events.createEvent(any(), any(), isNull())).thenReturn(new EventResponseDTO());
        Authentication first = organizer(UUID.randomUUID());
        Authentication second = organizer(UUID.randomUUID());
        Authentication third = organizer(UUID.randomUUID());

        inLine(16, () -> eventController.replaceEventBanner(UUID.randomUUID(), BANNER, first));
        assertThat(saving.get()).as("saved three at a time, each holds a database connection").isEqualTo(3);
        ApiProblemException own = catchThrowableOfType(ApiProblemException.class,
                () -> seriesController.replaceBanner(UUID.randomUUID(), BANNER, first));
        assertThat(own.getStatus()).as("a series' banner counts as well").isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        inLine(16, () -> seriesController.replaceBanner(UUID.randomUUID(), BANNER, second));
        ApiProblemException full = catchThrowableOfType(ApiProblemException.class,
                () -> eventController.createEvent(new CreateEventRequestDTO(), BANNER, third));
        assertThat(full.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(full.getErrorCode()).isEqualTo("IMAGE_BUSY");

        assertThat(eventController.createEvent(new CreateEventRequestDTO(), null, third).getStatusCode())
                .as("no banner, no waiting").isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void anEventWithABanner_isCreatedInItsTurn() {
        UUID id = UUID.randomUUID();
        when(events.createEvent(eq(id), any(), eq(BANNER))).thenAnswer(call -> {
            assertThat(UploadLine.BANNERS.length()).isEqualTo(1);
            return new EventResponseDTO();
        });
        assertThat(eventController.createEvent(new CreateEventRequestDTO(), BANNER, organizer(id)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(UploadLine.BANNERS.length()).isZero();
    }
}
