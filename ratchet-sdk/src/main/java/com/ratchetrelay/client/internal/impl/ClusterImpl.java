package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.cluster.Cluster;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.DataGroups;
import com.ratchetrelay.client.cluster.Nodes;
import com.ratchetrelay.client.cluster.Settings;
import com.ratchetrelay.client.internal.routing.Router;

/**
 * {@link Cluster}: the cluster calls of one client.
 */
final class ClusterImpl implements Cluster {

    private final NodesImpl nodes;
    private final DataGroups groups;
    private final Settings settings;

    ClusterImpl(Router router) {
        this.nodes = new NodesImpl(router);
        this.groups = new DataGroupsImpl(router);
        this.settings = new SettingsImpl(router);
    }

    @Override
    public Nodes nodes() {
        return nodes;
    }

    @Override
    public DataGroups groups() {
        return groups;
    }

    @Override
    public Settings settings() {
        return settings;
    }

    @Override
    public ClusterHealth health() {
        return nodes.clusterHealth();
    }
}
