package com.ratchetrelay.client.cluster;

/**
 * How far {@link Nodes#add(com.ratchetrelay.client.NodeAddress, WaitFor)} waits after the leader
 * accepted a new node.
 */
public enum WaitFor {
    /** Until the leader lists the node as a member. It may not vote yet. */
    MEMBER,
    /**
     * Until the leader lists the node as a voter. The leader promotes a new node by itself once it
     * has caught up with the log, so this can take as long as the catch-up.
     */
    VOTER
}
