package com.innbucks.bookingservice.queue;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * How many the on-sale queue holds and for how long, {@code app.booking.queue.*}.
 *
 * <p>A place costs about 700 bytes of the cell's one Redis, which refuses every
 * service's writes once it is full, so the queue has a size: {@code maxPlaces}
 * is the most of that Redis it may take, over every event together.
 *
 * @param passTtl        how long a buyer whose turn came has to book
 * @param turnTtl        how long a place is kept, at least, once its turn came;
 *                       then it makes room for somebody else
 * @param keepAfterClose how long an event's line is kept once the event is not
 *                       on sale any more, in case that is put right
 * @param keyTtl         the longest a key outlives the last thing that needed
 *                       it, whatever else goes wrong
 * @param maxWaiting     the most buyers waiting in one event's line
 * @param maxPlaces      the most places in Redis, of every event together,
 *                       those whose turn came included
 */
@ConfigurationProperties(prefix = "app.booking.queue")
public record QueueProperties(@DefaultValue("PT10M") Duration passTtl,
                              @DefaultValue("PT30M") Duration turnTtl,
                              @DefaultValue("PT1H") Duration keepAfterClose,
                              @DefaultValue("P7D") Duration keyTtl,
                              @DefaultValue("100000") int maxWaiting,
                              @DefaultValue("150000") int maxPlaces) {

    /** A waiting buyer asks at least once a minute: with less than this their turn could pass unseen. */
    private static final Duration SHORTEST_TURN = Duration.ofMinutes(5);

    public QueueProperties {
        require(passTtl.isPositive(), "pass-ttl must be more than nothing");
        require(turnTtl.compareTo(SHORTEST_TURN) >= 0, "turn-ttl must be at least 5 minutes");
        require(!keepAfterClose.isNegative(), "keep-after-close can't be negative");
        require(keyTtl.compareTo(keepAfterClose) > 0 && keyTtl.compareTo(turnTtl.multipliedBy(2)) > 0,
                "key-ttl must be longer than keep-after-close and twice turn-ttl");
        require(maxWaiting > 0 && maxPlaces >= maxWaiting, "max-waiting must be at least 1 and max-places no less");
    }

    private static void require(boolean ok, String problem) {
        if (!ok) {
            throw new IllegalArgumentException("app.booking.queue." + problem);
        }
    }
}
