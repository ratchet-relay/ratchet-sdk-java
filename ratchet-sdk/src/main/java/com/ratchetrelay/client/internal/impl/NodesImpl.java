package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.cluster.Nodes;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.HealthFrames;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.routing.Router;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * {@link Nodes} over {@code NODE_LIST} (any node answers from its own view) and {@code HEALTH} (that
 * node only, never redirected).
 */
final class NodesImpl implements Nodes {

    private static final String LIST = "list nodes";

    private final Router router;

    NodesImpl(Router router) {
        this.router = router;
    }

    @Override
    public List<NodeInfo> list() {
        return nodes(LIST);
    }

    @Override
    public NodeHealth health(NodeAddress node) {
        Objects.requireNonNull(node, "node");
        Router.Reply r = router.callNodeOnly(node, "ask " + node + " for its health", FrameType.HEALTH,
            HealthFrames::encodeRequest, FrameType.HEALTH_OK);
        HealthFrames h = HealthFrames.decode(r.body());
        return NodeInfos.health(h.state(), h.reasons());
    }

    /** The node list as {@link ClusterHealth}. */
    ClusterHealth clusterHealth() {
        List<NodeInfo> nodes = nodes("read the cluster health");
        return Values.clusterHealth().create(worst(nodes), nodes);
    }

    /** Worst first: unhealthy, unknown (no recent report), degraded, ok; unknown for no member. */
    static HealthState worst(List<NodeInfo> nodes) {
        if (nodes.isEmpty()) {
            return HealthState.UNKNOWN;
        }
        HealthState worst = HealthState.OK;
        for (NodeInfo n : nodes) {
            HealthState s = n.health().state();
            if (rank(s) > rank(worst)) {
                worst = s;
            }
        }
        return worst;
    }

    private static int rank(HealthState s) {
        switch (s) {
            case OK:
                return 0;
            case DEGRADED:
                return 1;
            case UNKNOWN:
                return 2;
            default:
                return 3;
        }
    }

    private List<NodeInfo> nodes(String what) {
        Router.Reply r = request(router, what);
        NodeListing listing = NodeListing.decode(r.body());
        List<NodeInfo> out = new ArrayList<>(listing.nodes().size());
        for (NodeRow row : listing.nodes()) {
            out.add(NodeInfos.nodeInfo(r.node(), row));
        }
        return Collections.unmodifiableList(out);
    }

    /** A {@code NODE_LIST} to any node; its reply also carries the settings block. */
    static Router.Reply request(Router router, String what) {
        return router.call(Router.Route.ANY, what, FrameType.NODE_LIST, NodeListing::encodeRequest,
            FrameType.NODE_LIST_OK);
    }
}
