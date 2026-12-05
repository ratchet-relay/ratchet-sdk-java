package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.cluster.Cluster;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.DataGroups;
import com.ratchetrelay.client.internal.routing.Router;

import java.util.List;

/**
 * {@link Cluster}: the cluster calls of one client.
 */
final class ClusterImpl implements Cluster {

    private final DataGroups groups;

    ClusterImpl(Router router) {
        this.groups = new DataGroupsImpl(router);
    }

    @Override
    public DataGroups groups() {
        return groups;
    }

    @Override
    public List<DataGroupInfo> listGroups() {
        return groups.list();
    }
}
