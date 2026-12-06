package com.ratchetrelay.spring.boot.autoconfigure.health;

import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Health of the {@code @RatchetListener} containers: {@code DOWN} while a container is stopped on an
 * error or an ended subscription (its id, the reason and the cause in the details), else {@code UP}. A
 * container stopped by hand, or not started, counts as healthy.
 */
public class RatchetListenersHealthIndicator extends AbstractHealthIndicator {

    private final RatchetListenerEndpointRegistry registry;

    /**
     * An indicator for the containers of a registry.
     *
     * @param registry the registry
     */
    public RatchetListenersHealthIndicator(RatchetListenerEndpointRegistry registry) {
        super("Ratchet listeners health check failed");
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        Map<String, Object> stopped = new LinkedHashMap<>();
        int running = 0;
        int total = 0;

        for (RatchetListenerContainer container : registry.getListenerContainers()) {
            total++;

            if (container.isRunning()) {
                running++;
            }

            Optional<Throwable> cause = container.getStopCause();

            if (cause.isPresent()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put(
                        "reason",
                        cause.get() instanceof SubscriptionEndedException
                                ? "SUBSCRIPTION_ENDED"
                                : "ERROR");
                details.put(
                        "cause",
                        cause.get().getClass().getName() + ": " + cause.get().getMessage());
                stopped.put(container.getListenerId(), details);
            }
        }

        builder.withDetail("listeners", total).withDetail("running", running);

        if (stopped.isEmpty()) {
            builder.up();
        } else {
            builder.down().withDetail("stopped", stopped);
        }
    }
}
