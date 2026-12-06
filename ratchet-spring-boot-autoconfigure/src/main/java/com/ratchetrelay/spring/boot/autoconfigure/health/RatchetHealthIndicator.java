package com.ratchetrelay.spring.boot.autoconfigure.health;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.HealthReason;
import com.ratchetrelay.client.cluster.NodeInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Health of the application's link to Ratchet: {@code UP} when the cluster answers its node list,
 * {@code DOWN} when it cannot be asked. The details carry the cluster's worst node state and each
 * node's state; a server node that is not healthy leaves the application {@code UP}, so that it is
 * not restarted for a server problem.
 *
 * <p>The node list needs {@code monitor} (or {@code admin}) on {@code *}.
 */
public class RatchetHealthIndicator extends AbstractHealthIndicator {

    private final RatchetClient client;

    /**
     * An indicator for the given client.
     *
     * @param client the client
     */
    public RatchetHealthIndicator(RatchetClient client) {
        super("Ratchet health check failed");
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        ClusterHealth health = client.cluster().health();
        List<Map<String, Object>> nodes = new ArrayList<>();

        for (NodeInfo node : health.nodes()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("address", node.address().toString());
            details.put("state", node.health().state().name());
            List<String> reasons = new ArrayList<>();

            for (HealthReason reason : node.health().reasons()) {
                reasons.add(reason.name());
            }

            details.put("reasons", reasons);
            details.put("voting", node.isVoting());
            details.put("readOnly", node.isReadOnly());
            nodes.add(details);
        }

        builder.up()
                .withDetail("worstState", health.worstState().name())
                .withDetail("nodes", nodes);
    }
}
