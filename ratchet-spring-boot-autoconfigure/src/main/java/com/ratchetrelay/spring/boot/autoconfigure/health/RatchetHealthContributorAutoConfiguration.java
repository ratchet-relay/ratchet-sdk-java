package com.ratchetrelay.spring.boot.autoconfigure.health;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.spring.boot.autoconfigure.RatchetAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;

/**
 * The {@code ratchet} health indicator, when Spring Boot's health support is on the class path and
 * {@code management.health.ratchet.enabled} is not {@code false}.
 */
@AutoConfiguration(after = RatchetAutoConfiguration.class)
@ConditionalOnClass({ RatchetClient.class, HealthIndicator.class })
@ConditionalOnBean(RatchetClient.class)
@ConditionalOnEnabledHealthIndicator("ratchet")
public final class RatchetHealthContributorAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "ratchetHealthIndicator")
    RatchetHealthIndicator ratchetHealthIndicator(RatchetClient client) {
        return new RatchetHealthIndicator(client);
    }
}
