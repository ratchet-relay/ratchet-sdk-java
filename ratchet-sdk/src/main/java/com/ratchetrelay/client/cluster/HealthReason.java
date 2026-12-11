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
    GROUP_NOT_OPEN
}
