package com.innbucks.bookingservice.seating;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.innbucks.bookingservice.cache.ReadCacheConfig;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.Test;
import org.springframework.cache.caffeine.CaffeineCacheManager;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatingMapReaderTest {

    private final SeatingMapClient client = mock(SeatingMapClient.class);
    private final SeatingMapReader reader = new SeatingMapReader(client, cacheManager());

    private static CaffeineCacheManager cacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.registerCustomCache(ReadCacheConfig.SEATING_MAPS, Caffeine.newBuilder().maximumSize(10).build());
        return manager;
    }

    private static ApiResult<ApprovedLayoutDTO> answer(UUID versionId, String status) {
        return ApiResult.ok("Version retrieved", ApprovedLayoutDTO.builder()
                .versionId(versionId).status(status).schemaVersion(1).content(SeatingMaps.content()).build());
    }

    private static FeignException.NotFound notFound() {
        Request request = Request.create(Request.HttpMethod.GET, "/seating-layouts/approved/x", Map.of(), null,
                StandardCharsets.UTF_8, null);
        return new FeignException.NotFound("Not Found", request, null, Map.of());
    }

    @Test
    void anApprovedMap_isReadOnce_andKept() {
        when(client.approved(SeatingMaps.VERSION)).thenReturn(answer(SeatingMaps.VERSION, "APPROVED"));

        SeatingMap first = reader.approved(SeatingMaps.VERSION);
        SeatingMap second = reader.approved(SeatingMaps.VERSION);

        assertThat(first).isSameAs(second);
        assertThat(first.section("N1").sellableSeatKeys()).hasSize(13);
        verify(client, times(1)).approved(SeatingMaps.VERSION);
    }

    @Test
    void unknownOrNotApproved_is400_andIsNeverKept() {
        UUID unknown = UUID.randomUUID();
        when(client.approved(unknown)).thenThrow(new RuntimeException("no fallback", notFound()));
        assertThatThrownBy(() -> reader.approved(unknown)).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingMapReader.NOT_APPROVED));

        UUID draft = UUID.randomUUID();
        when(client.approved(draft)).thenReturn(answer(draft, "DRAFT"));
        assertThatThrownBy(() -> reader.approved(draft)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> reader.approved(draft)).isInstanceOf(ApiProblemException.class);
        verify(client, times(2)).approved(draft);

        UUID other = UUID.randomUUID();
        when(client.approved(other)).thenReturn(answer(UUID.randomUUID(), "APPROVED"));
        assertThatThrownBy(() -> reader.approved(other)).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void anOutage_is503_neverNotApproved() {
        UUID id = UUID.randomUUID();
        when(client.approved(id)).thenThrow(new IllegalStateException("connection refused"));
        assertThatThrownBy(() -> reader.approved(id)).isInstanceOf(DependencyUnavailableException.class)
                .hasMessage("We couldn't read the seating map just now. Try again.");

        UUID empty = UUID.randomUUID();
        when(client.approved(empty)).thenReturn(ApiResult.ok("x", null));
        assertThatThrownBy(() -> reader.approved(empty)).isInstanceOf(DependencyUnavailableException.class);
    }
}
