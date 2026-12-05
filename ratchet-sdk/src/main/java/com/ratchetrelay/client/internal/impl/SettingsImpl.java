package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.Settings;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.routing.Router;

/**
 * {@link Settings}: read from the settings block of {@code NODE_LIST_OK}, as
 * {@code rrc_cluster_settings} does.
 */
final class SettingsImpl implements Settings {

    private final Router router;

    SettingsImpl(Router router) {
        this.router = router;
    }

    @Override
    public ClusterSettings get() {
        SettingsBlock s = NodeListing.decode(NodesImpl.request(router, "read the cluster settings").body()).settings();
        return Values.clusterSettings().create(s.maxFrameBytes(), s.maxInflightAppends(), s.minVoters(),
            s.maxGroups());
    }
}
