package com.ratchetrelay.client.cluster;

/**
 * Why a node is not {@link HealthState#OK}.
 */
public enum HealthReason {
    /** An extension that a topic enables is not loaded on the node. */
    EXTENSION_MISSING,
    /** The node stopped applying for an extension. */
    APPLY_STOPPED
}
