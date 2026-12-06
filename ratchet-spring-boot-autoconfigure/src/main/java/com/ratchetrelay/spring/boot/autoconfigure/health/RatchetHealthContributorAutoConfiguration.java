package com.ratchetrelay.spring.boot.autoconfigure.health;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.spring.boot.autoconfigure.RatchetAutoConfiguration;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;

/**
 * The {@code ratchet} and {@code ratchetListeners} health indicators, when Spring Boot's health
 * support is on the class path and {@code management.health.ratchet.enabled} is not {@code false}.
 * Neither joins the liveness group by default.
 */
@AutoConfiguration(after = RatchetAutoConfiguration.class)
@ConditionalOnClass({RatchetClient.class, HealthIndicator.class})
@ConditionalOnBean(RatchetClient.class)
@ConditionalOnEnabledHealthIndicator("ratchet")
public final class RatchetHealthContributorAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "ratchetHealthIndicator")
    RatchetHealthIndicator ratchetHealthIndicator(RatchetClient client) {
        return new RatchetHealthIndicator(client);
    }

    @Bean
    @ConditionalOnBean(RatchetListenerEndpointRegistry.class)
    @ConditionalOnMissingBean(name = "ratchetListenersHealthIndicator")
    RatchetListenersHealthIndicator ratchetListenersHealthIndicator(
            RatchetListenerEndpointRegistry registry) {
        return new RatchetListenersHealthIndicator(registry);
    }
}
