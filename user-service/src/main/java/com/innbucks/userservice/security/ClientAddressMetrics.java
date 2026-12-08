package com.innbucks.userservice.security;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Binds {@link ClientAddress}'s fallback counters to the service's registry at boot (FC-86). */
@Component
public class ClientAddressMetrics {

    public ClientAddressMetrics(ObjectProvider<MeterRegistry> registry) {
        ClientAddress.bindMetrics(registry.getIfAvailable());
    }
}
