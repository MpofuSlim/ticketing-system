package com.innbucks.eventservice.service;

import com.innbucks.eventservice.cache.BannerCache;
import com.innbucks.eventservice.client.BookingGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.OrganizerNotificationGateway;
import com.innbucks.eventservice.client.SeatCategoryGateway;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.mapper.EventMapper;
import com.innbucks.eventservice.repository.EventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TIC-186: event banners come from memory and answer If-None-Match, and visibility is still read live. */
class EventBannerCacheTest {

    private static final byte[] PNG = {1, 2, 3, 4};

    private final EventRepository repo = mock(EventRepository.class);
    private final EventService service = new EventService(repo, new com.innbucks.eventservice.config.MarketTimeZone("ZW"),
            mock(EventMapper.class), mock(SeatCategoryGateway.class), mock(BookingGateway.class),
            mock(OrganizerGateway.class), mock(BookingNotificationGateway.class), mock(OrganizerNotificationGateway.class));

    private Event published(UUID id, LocalDateTime updatedAt) {
        Event event = new Event();
        event.setEventId(id);
        event.setActive(true);
        event.setRejected(false);
        event.setBannerContentType("image/png");
        event.setUpdatedAt(updatedAt);
        when(repo.findByEventIdAndDeletedFalse(id)).thenReturn(Optional.of(event));
        when(repo.findBannerImage(id)).thenReturn(Optional.of(PNG));
        return event;
    }

    @Test
    @DisplayName("the bytes are read from Postgres once per banner version, and the ETag names that version")
    void bytesAreReadOncePerVersion() {
        UUID id = UUID.randomUUID();
        Event event = published(id, LocalDateTime.of(2026, 12, 16, 10, 0));
        service.setBannerCache(new BannerCache(1_000_000));

        EventService.BannerImage first = service.getEventBanner(id, null);
        EventService.BannerImage second = service.getEventBanner(id, null);

        assertThat(first.bytes()).isEqualTo(PNG);
        assertThat(second.bytes()).isEqualTo(PNG);
        verify(repo, times(1)).findBannerImage(id);
        assertThat(first.etag()).isEqualTo(BannerCache.etag(id, EventService.bannerVersion(event)));

        // A replaced banner moves updatedAt, so the next read loads the new bytes.
        event.setUpdatedAt(LocalDateTime.of(2026, 12, 16, 11, 0));
        service.getEventBanner(id, null);
        verify(repo, times(2)).findBannerImage(id);
    }

    @Test
    @DisplayName("a matching If-None-Match is not modified, and no bytes are read")
    void aMatchingEtag_isNotModified() {
        UUID id = UUID.randomUUID();
        Event event = published(id, LocalDateTime.of(2026, 12, 16, 10, 0));
        service.setBannerCache(new BannerCache(1_000_000));
        String etag = BannerCache.etag(id, EventService.bannerVersion(event));

        EventService.BannerImage banner = service.getEventBanner(id, "W/\"other\", " + etag);

        assertThat(banner.notModified()).isTrue();
        assertThat(banner.bytes()).isNull();
        verify(repo, never()).findBannerImage(id);
    }

    @Test
    @DisplayName("an unpublished event's banner is still a 404 for a stranger, cached bytes or not")
    void anUnpublishedEvent_isStillHidden() {
        UUID id = UUID.randomUUID();
        Event event = published(id, LocalDateTime.of(2026, 12, 16, 10, 0));
        service.setBannerCache(new BannerCache(1_000_000));
        service.getEventBanner(id, null);

        event.setActive(false);

        assertThatThrownBy(() -> service.getEventBanner(id, null)).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("If-None-Match parsing: lists, weak tags and *; nonsense never matches")
    void ifNoneMatchParsing() {
        String etag = "\"b-x-1\"";
        assertThat(BannerCache.matches(etag, etag)).isTrue();
        assertThat(BannerCache.matches("W/" + etag, etag)).isTrue();
        assertThat(BannerCache.matches("\"a\", " + etag, etag)).isTrue();
        assertThat(BannerCache.matches("*", etag)).isTrue();
        assertThat(BannerCache.matches("\"b-x-2\"", etag)).isFalse();
        assertThat(BannerCache.matches(null, etag)).isFalse();
        assertThat(BannerCache.matches("x".repeat(2000), etag)).isFalse();
    }

    @Test
    @DisplayName("switched off (0 bytes), every read goes to Postgres")
    void switchedOff_readsEveryTime() {
        UUID id = UUID.randomUUID();
        published(id, LocalDateTime.of(2026, 12, 16, 10, 0));
        service.setBannerCache(new BannerCache(0));

        service.getEventBanner(id, null);
        service.getEventBanner(id, null);

        verify(repo, times(2)).findBannerImage(id);
    }
}
