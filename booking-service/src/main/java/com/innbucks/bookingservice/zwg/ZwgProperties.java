package com.innbucks.bookingservice.zwg;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Selling tickets in ZWG (TIC-180), {@code app.booking.zwg.*}.
 *
 * <ul>
 *   <li>{@code enabled} ({@code BOOKINGS_ZWG_ENABLED}, default true since the
 *       reports, cash-up, sales-agent figures and invoices are split by
 *       currency): off, a booking asking for ZWG is 409
 *       {@code CURRENCY_NOT_OFFERED} before anything is read or held, and the
 *       quote offers USD only. On, an event still sells in ZWG only when its
 *       {@code zwgPricing} is set.</li>
 *   <li>The official rate is read from InnRewards' loyalty-service
 *       ({@code rateBaseUrl}, resolved through the discovery map) with this
 *       client's own timeouts, and a good answer is kept for
 *       {@code rateCacheTtl} (never more than 60 seconds; a failure or a "no
 *       rate" is never kept).</li>
 * </ul>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.booking.zwg")
public class ZwgProperties {

    private boolean enabled = true;
    private String rateBaseUrl = "http://loyalty-service";
    /** Through Spring Cloud LoadBalancer (the discovery map); off only for a plain address. */
    private boolean rateLoadBalanced = true;
    private int rateConnectTimeoutMs = 2000;
    private int rateReadTimeoutMs = 3000;
    private Duration rateCacheTtl = Duration.ofSeconds(30);

    /** The cache lifetime actually used: never negative, never above 60 seconds. */
    public Duration effectiveRateCacheTtl() {
        Duration ttl = rateCacheTtl == null ? Duration.ZERO : rateCacheTtl;
        if (ttl.isNegative()) {
            return Duration.ZERO;
        }
        return ttl.compareTo(Duration.ofSeconds(60)) > 0 ? Duration.ofSeconds(60) : ttl;
    }
}
