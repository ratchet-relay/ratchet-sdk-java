package com.ratchetrelay.client.cluster;

/**
 * Why a node is not {@link HealthState#OK}.
 */
public enum HealthReason {
    /** An extension that a topic enables is not loaded on the node. */
    EXTENSION_MISSING,
    /** The node stopped applying for an extension. */
    APPLY_STOPPED,
    /**
     * A data group that lists the node as a member is not open on it: its copy is closed, lost or
     * held out. {@link DataGroupInfo#membersNotOpen()} names the group.
     */
    GROUP_NOT_OPEN,
    /**
     * The node lost its copy of the cluster group and holds it out. The node is
     * {@link HealthState#UNHEALTHY} and answers every request but a health check with
     * {@link com.ratchetrelay.client.exception.ErrorCode#NO_LEADER}. Repair it: drop the node, empty
     * its data folder and add it again.
     */
    CLUSTER_HELD_OUT
}
