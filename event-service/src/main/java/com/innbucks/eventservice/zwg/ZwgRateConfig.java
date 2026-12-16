package com.innbucks.eventservice.zwg;

import com.innbucks.eventservice.config.CorrelationIdPropagatingInterceptor;
import com.innbucks.eventservice.config.PooledHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/**
 * The InnRewards rate client for the ZiG "from" price (TIC-181): on the
 * module's ONE pooled transport ({@link PooledHttpClient}) with its own short
 * timeouts (1 s connect, 2 s read: a page never waits long for a display
 * figure), reaching {@code http://loyalty-service} through the static
 * discovery map. CLAUDE.md, "Outbound HTTP clients are pooled".
 */
@Configuration
public class ZwgRateConfig {

    /** The longest a rate is kept: the same cap booking-service applies. */
    static final Duration MAX_CACHE_TTL = Duration.ofSeconds(60);

    @Bean("loyaltyRateRestClient")
    public RestClient loyaltyRateRestClient(
            @Value("${events.zwg.rate-base-url:http://loyalty-service}") String baseUrl,
            @Value("${events.zwg.rate-connect-timeout-ms:1000}") int connectTimeoutMs,
            @Value("${events.zwg.rate-read-timeout-ms:2000}") int readTimeoutMs,
            @Value("${events.zwg.rate-load-balanced:true}") boolean loadBalanced,
            PooledHttpClient pooledHttpClient,
            ObjectProvider<LoadBalancerClient> loadBalancer) {
        return restClient(baseUrl, connectTimeoutMs, readTimeoutMs, pooledHttpClient,
                loadBalanced && loadBalancer != null ? loadBalancer.getIfAvailable() : null);
    }

    static RestClient restClient(String baseUrl, int connectTimeoutMs, int readTimeoutMs,
                                 PooledHttpClient pooledHttpClient, LoadBalancerClient loadBalancer) {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(pooledHttpClient.requestFactory(connectTimeoutMs, readTimeoutMs))
                .requestInterceptor(new CorrelationIdPropagatingInterceptor());
        if (loadBalancer != null) {
            builder.requestInterceptor(new LoadBalancerInterceptor(loadBalancer));
        }
        return builder.build();
    }

    @Bean
    public LoyaltyExchangeRateClient loyaltyExchangeRateClient(
            @Qualifier("loyaltyRateRestClient") RestClient loyaltyRateRestClient,
            @Value("${events.zwg.rate-cache-ttl:PT30S}") Duration cacheTtl,
            @Value("${innbucks.internal-api-token:}") String internalToken) {
        return new LoyaltyExchangeRateClient(loyaltyRateRestClient, internalToken, effectiveTtl(cacheTtl),
                Clock.systemUTC());
    }

    /** Never negative, never above {@link #MAX_CACHE_TTL}. */
    static Duration effectiveTtl(Duration ttl) {
        if (ttl == null || ttl.isNegative()) {
            return Duration.ZERO;
        }
        return ttl.compareTo(MAX_CACHE_TTL) > 0 ? MAX_CACHE_TTL : ttl;
    }
}
