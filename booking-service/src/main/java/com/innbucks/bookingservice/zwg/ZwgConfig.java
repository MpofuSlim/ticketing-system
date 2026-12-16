package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.config.CorrelationIdPropagatingInterceptor;
import com.innbucks.bookingservice.config.PooledHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;

/**
 * Wiring for selling in ZWG (TIC-180): the InnRewards rate client rides the
 * module's ONE pooled transport ({@link PooledHttpClient}) with its own 2 s /
 * 3 s timeouts, and reaches {@code http://loyalty-service} through the static
 * discovery map (Spring Cloud LoadBalancer). CLAUDE.md, "Outbound HTTP
 * clients are pooled".
 */
@Configuration
@EnableConfigurationProperties(ZwgProperties.class)
public class ZwgConfig {

    @Bean("loyaltyRateRestClient")
    public RestClient loyaltyRateRestClient(ZwgProperties properties, PooledHttpClient pooledHttpClient,
                                            ObjectProvider<LoadBalancerClient> loadBalancer) {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(properties.getRateBaseUrl())
                .requestFactory(pooledHttpClient.requestFactory(
                        properties.getRateConnectTimeoutMs(), properties.getRateReadTimeoutMs()))
                .requestInterceptor(new CorrelationIdPropagatingInterceptor());
        LoadBalancerClient lb = loadBalancer == null ? null : loadBalancer.getIfAvailable();
        if (properties.isRateLoadBalanced() && lb != null) {
            builder.requestInterceptor(new LoadBalancerInterceptor(lb));
        }
        return builder.build();
    }

    @Bean
    public LoyaltyExchangeRateClient loyaltyExchangeRateClient(
            @Qualifier("loyaltyRateRestClient") RestClient loyaltyRateRestClient,
            ZwgProperties properties,
            @Value("${innbucks.internal-api-token:}") String internalToken) {
        return new LoyaltyExchangeRateClient(loyaltyRateRestClient, internalToken,
                properties.effectiveRateCacheTtl(), Clock.systemUTC());
    }
}
