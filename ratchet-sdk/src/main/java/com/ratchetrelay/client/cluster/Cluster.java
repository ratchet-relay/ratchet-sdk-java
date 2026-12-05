package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;

import java.util.List;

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
     * Lists the members: the same as {@code nodes().list()}.
     *
     * @return the members, unmodifiable
     * @see Nodes#list()
     */
    List<NodeInfo> listNodes();

    /**
     * The health of every member and the worst of them, from one node list: each node as the
     * answering node last heard from it. Any node answers.
     *
     * @return the health
     * @throws com.ratchetrelay.client.exception.ServerException {@code DENIED} without {@code monitor}
     *                                                           or {@code admin} on {@code *}
     */
    ClusterHealth health();

    /**
     * Asks one node for its own live health: the same as {@code nodes().health(node)}.
     *
     * @param node the node, as it advertises itself
     * @return its health
     * @see Nodes#health(NodeAddress)
     */
    NodeHealth health(NodeAddress node);

    /**
     * Lists the data groups: the same as {@code groups().list()}.
     *
     * @return the groups, unmodifiable
     * @see DataGroups#list()
     */
    List<DataGroupInfo> listGroups();

    /**
     * Reads the cluster-wide settings: the same as {@code settings().get()}.
     *
     * @return the settings
     * @see Settings#get()
     */
    ClusterSettings getSettings();
}
