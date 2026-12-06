package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.internal.impl.Values;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * A member node as one node saw it when it answered. It has no leader flag: a leader belongs to a
 * group, see {@link DataGroupInfo#leader()}.
 */
public final class NodeInfo {

    static {
        Values.registerNodeInfo(NodeInfo::new);
    }

    private final int id;
    private final NodeAddress address;
    private final boolean voting;
    private final boolean readOnly;
    private final boolean answeringNode;
    private final NodeHealth health;
    private final Duration healthReportAge;

    private NodeInfo(
            int id,
            NodeAddress address,
            boolean voting,
            boolean readOnly,
            boolean answeringNode,
            NodeHealth health,
            Duration healthReportAge) {
        this.id = id;
        this.address = address;
        this.voting = voting;
        this.readOnly = readOnly;
        this.answeringNode = answeringNode;
        this.health = health;
        this.healthReportAge = healthReportAge;
    }

    /**
     * The node id, which the cluster derives from the address.
     *
     * @return the id
     */
    public int id() {
        return id;
    }

    /**
     * The address the node advertises.
     *
     * @return the address
     */
    public NodeAddress address() {
        return address;
    }

    /**
     * Whether the node votes.
     *
     * @return true for a voter, false for a learner
     */
    public boolean isVoting() {
        return voting;
    }

    /**
     * Whether the node is read-only: a learner that is never promoted by itself.
     *
     * @return true when read-only
     */
    public boolean isReadOnly() {
        return readOnly;
    }

    /**
     * Whether this is the node that answered the request.
     *
     * @return true for the answering node
     */
    public boolean isAnsweringNode() {
        return answeringNode;
    }

    /**
     * The health from the node's last report. The answering node gives its own live state.
     *
     * @return the health
     */
    public NodeHealth health() {
        return health;
    }

    /**
     * How old the health report was when the node answered.
     *
     * @return the age, zero for the answering node; empty when there is no report
     */
    public Optional<Duration> healthReportAge() {
        return Optional.ofNullable(healthReportAge);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof NodeInfo)) {
            return false;
        }

        NodeInfo other = (NodeInfo) o;
        return id == other.id
                && voting == other.voting
                && readOnly == other.readOnly
                && answeringNode == other.answeringNode
                && address.equals(other.address)
                && health.equals(other.health)
                && Objects.equals(healthReportAge, other.healthReportAge);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, address, voting, readOnly, answeringNode, health, healthReportAge);
    }

    @Override
    public String toString() {
        return "NodeInfo{id="
                + id
                + ", address="
                + address
                + ", voting="
                + voting
                + ", readOnly="
                + readOnly
                + ", answeringNode="
                + answeringNode
                + ", health="
                + health
                + ", healthReportAge="
                + healthReportAge
                + "}";
    }
}
