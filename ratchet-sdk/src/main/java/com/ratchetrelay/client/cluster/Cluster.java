package com.ratchetrelay.client.cluster;

/**
 * The cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}.
 */
public interface Cluster {

    /**
     * The member nodes.
     *
     * @return the node calls
     */
    Nodes nodes();

    /**
     * The data groups.
     *
     * @return the group calls
     */
    DataGroups groups();

    /**
     * The cluster-wide settings.
     *
     * @return the setting calls
     */
    Settings settings();

    /**
     * The health of every member and the worst of them, from one node list: each node as the
     * answering node last heard from it. Any node answers.
     *
     * @return the health
     * @throws com.ratchetrelay.client.exception.ServerException {@code DENIED} without {@code monitor}
     *                                                           or {@code admin} on {@code *}
     */
    ClusterHealth health();
}
