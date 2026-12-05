package com.ratchetrelay.client.cluster;

/**
 * The health of a node, from its last report.
 */
public enum HealthState {
    /** The node serves everything it should. */
    OK,
    /** The node serves, with a problem: see {@link NodeHealth#reasons()}. */
    DEGRADED,
    /** The node does not serve. */
    UNHEALTHY,
    /** The answering node has no recent report from that node. */
    UNKNOWN
}
