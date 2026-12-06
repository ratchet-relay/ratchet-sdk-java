package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.List;
import java.util.Objects;

/**
 * The health of every member, as one node saw it when it answered, and the worst of them.
 */
public final class ClusterHealth {

    static {
        Values.registerClusterHealth(ClusterHealth::new);
    }

    private final HealthState worstState;
    private final List<NodeInfo> nodes;

    private ClusterHealth(HealthState worstState, List<NodeInfo> nodes) {
        this.worstState = worstState;
        this.nodes = nodes;
    }

    /**
     * The worst state of any member, from best to worst: {@link HealthState#OK},
     * {@link HealthState#DEGRADED}, {@link HealthState#UNKNOWN} (no recent report: worse than a node
     * that reports a known problem), {@link HealthState#UNHEALTHY}. {@link HealthState#UNKNOWN} when
     * the node listed no member.
     *
     * @return the worst state
     */
    public HealthState worstState() {
        return worstState;
    }

    /**
     * The members, in the order the server sent them.
     *
     * @return the members, unmodifiable
     */
    public List<NodeInfo> nodes() {
        return nodes;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ClusterHealth)) {
            return false;
        }

        ClusterHealth other = (ClusterHealth) o;
        return worstState == other.worstState && nodes.equals(other.nodes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(worstState, nodes);
    }

    @Override
    public String toString() {
        return "ClusterHealth{worstState=" + worstState + ", nodes=" + nodes + "}";
    }
}
