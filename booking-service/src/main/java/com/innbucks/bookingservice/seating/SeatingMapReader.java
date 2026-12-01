package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.cache.ReadCacheConfig;
import com.innbucks.bookingservice.cache.ReadThroughCache;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

/**
 * Reads an approved seating map from event-service and keeps it (TIC-6).
 *
 * <p>An approved version never changes (event-service's V28/V29 triggers), so
 * a cached map is always right; the cache's TTL only bounds memory. Only a
 * real approved map is kept: a refusal or a failure is never cached.
 *
 * <p>A remote call, so it is never made with a transaction open (CLAUDE.md
 * "No remote call while a transaction is open"): read the map first, then
 * hand it to {@link SeatingPlanService}.
 */
@Component
@Slf4j
public class SeatingMapReader {

    public static final String NOT_APPROVED = "LAYOUT_NOT_APPROVED";

    private final SeatingMapClient client;
    private final ReadThroughCache cache;

    public SeatingMapReader(SeatingMapClient client,
                            @Qualifier(ReadCacheConfig.READ_CACHE_MANAGER) CacheManager cacheManager) {
        this.client = client;
        this.cache = ReadThroughCache.of(cacheManager, ReadCacheConfig.SEATING_MAPS);
    }

    /**
     * The approved map. 400 {@value #NOT_APPROVED} when the version is unknown
     * or not approved; 503 when event-service could not be asked.
     */
    public SeatingMap approved(UUID versionId) {
        if (versionId == null) {
            throw notApproved();
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A seating map is read before the transaction opens, never inside it");
        }
        Cache.ValueWrapper hit = cache.lookup(versionId);
        if (hit != null && hit.get() instanceof SeatingMap map) {
            return map;
        }
        ApprovedLayoutDTO version;
        try {
            ApiResult<ApprovedLayoutDTO> answer = client.approved(versionId);
            version = answer == null ? null : answer.getData();
        } catch (RuntimeException e) {
            if (notFound(e)) {
                throw notApproved();
            }
            log.warn("Seating map read failed versionId={} cause={}", versionId, e.getClass().getSimpleName());
            throw unavailable();
        }
        if (version == null || version.getContent() == null) {
            throw unavailable();
        }
        if (!"APPROVED".equals(version.getStatus()) || !versionId.equals(version.getVersionId())) {
            throw notApproved();
        }
        SeatingMap map;
        try {
            map = SeatingMap.of(versionId, version.getContent());
        } catch (SeatingMap.UnreadableMapException e) {
            log.warn("Seating map can't be sold on by this build versionId={}: {}", versionId, e.getMessage());
            throw new ApiProblemException(HttpStatus.CONFLICT, "LAYOUT_NOT_SUPPORTED",
                    "This seating layout uses something tickets can't be sold on yet.");
        }
        cache.put(versionId, map);
        return map;
    }

    private static boolean notFound(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof FeignException.NotFound) {
                return true;
            }
        }
        return false;
    }

    private static ApiProblemException notApproved() {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, NOT_APPROVED,
                "That seating layout version doesn't exist or isn't approved.");
    }

    private static DependencyUnavailableException unavailable() {
        return new DependencyUnavailableException("We couldn't read the seating map just now. Try again.");
    }
}
