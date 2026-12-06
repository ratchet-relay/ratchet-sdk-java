package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Objects;
import java.util.Set;

/**
 * The health of a node, from its last report.
 */
public final class NodeHealth {

    static {
        Values.registerNodeHealth(NodeHealth::new);
    }

    private final HealthState state;
    private final Set<HealthReason> reasons;
    private final long unknownReasonBits;

    private NodeHealth(HealthState state, Set<HealthReason> reasons, long unknownReasonBits) {
        this.state = state;
        this.reasons = reasons;
        this.unknownReasonBits = unknownReasonBits;
    }

    /**
     * The state.
     *
     * @return the state; {@link HealthState#UNKNOWN} when the answering node has no recent report
     */
    public HealthState state() {
        return state;
    }

    /**
     * Why the node is not {@link HealthState#OK}, as far as this SDK knows the reasons.
     *
     * @return the reasons, unmodifiable; empty when it is OK
     */
    public Set<HealthReason> reasons() {
        return reasons;
    }

    /**
     * Reason bits that a newer server sent and this SDK does not know.
     *
     * @return the bits, 0 for none
     */
    public long unknownReasonBits() {
        return unknownReasonBits;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof NodeHealth)) {
            return false;
        }

        NodeHealth other = (NodeHealth) o;
        return state == other.state
                && unknownReasonBits == other.unknownReasonBits
                && reasons.equals(other.reasons);
    }

    @Override
    public int hashCode() {
        return Objects.hash(state, reasons, unknownReasonBits);
    }

    @Override
    public String toString() {
        return "NodeHealth{state="
                + state
                + ", reasons="
                + reasons
                + ", unknownReasonBits="
                + unknownReasonBits
                + "}";
    }
}
