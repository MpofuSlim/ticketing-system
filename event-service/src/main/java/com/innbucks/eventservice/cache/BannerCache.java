package com.innbucks.eventservice.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Event banner bytes kept in memory (TIC-186), so {@code GET /events/{id}/banner}
 * does not read up to 10 MB from Postgres on every request.
 *
 * <p>The key is the event AND its banner version (the {@code ?v=} the
 * {@code bannerUrl} carries: {@code updatedAt} in milliseconds). A replaced
 * banner moves the version, so a stale entry is never served; it just ages
 * out. Only bytes are cached: whether the caller may see the banner (published,
 * or its owner) is read live on every request, before this is asked.
 *
 * <p>Bounded by the bytes it holds ({@code events.banner-cache.max-bytes},
 * 64 MiB; 0 switches it off), so it fits beside the 563 MiB heap. A banner
 * larger than a quarter of that is never cached.
 */
@Component
public class BannerCache {

    private final Cache<Key, byte[]> cache;
    private final long maxEntryBytes;

    public BannerCache(@Value("${events.banner-cache.max-bytes:67108864}") long maxBytes) {
        this.maxEntryBytes = maxBytes / 4;
        this.cache = maxBytes <= 0 ? null : Caffeine.newBuilder()
                .maximumWeight(maxBytes)
                .weigher((Key k, byte[] v) -> v.length + 64)
                .expireAfterAccess(Duration.ofHours(1))
                .build();
    }

    record Key(UUID eventId, long version) {}

    /** The bytes for this event and version, loading them when not held. Null when there are none. */
    public byte[] get(UUID eventId, long version, Supplier<byte[]> load) {
        if (cache == null) {
            return load.get();
        }
        Key key = new Key(eventId, version);
        byte[] held = cache.getIfPresent(key);
        if (held != null) {
            return held;
        }
        byte[] loaded = load.get();
        if (loaded != null && loaded.length > 0 && loaded.length <= maxEntryBytes) {
            cache.put(key, loaded);
        }
        return loaded;
    }

    /** The banner's ETag: its event and version, never the bytes. */
    public static String etag(UUID eventId, long version) {
        return "\"b-" + eventId + "-" + version + "\"";
    }

    /** Whether an {@code If-None-Match} header names this ETag (a list, a weak tag, or {@code *}). */
    public static boolean matches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || ifNoneMatch.length() > 1024) {
            return false;
        }
        for (String part : ifNoneMatch.split(",")) {
            String tag = part.strip();
            if (tag.startsWith("W/")) {
                tag = tag.substring(2);
            }
            if (tag.equals("*") || tag.equals(etag)) {
                return true;
            }
        }
        return false;
    }
}
