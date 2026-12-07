package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.cluster.Nodes;
import com.ratchetrelay.client.cluster.WaitFor;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.NodeHoldsMemberListException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.protocol.FoundFrames;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.HealthFrames;
import com.ratchetrelay.client.internal.protocol.MemberFrames;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.internal.routing.Router;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * {@link Nodes} over {@code NODE_LIST} (any node answers from its own view), {@code HEALTH} (that
 * node only, never redirected) and the membership changes. An add runs as {@code rr_cluster add-node}
 * does ({@code rrc_found_joiner}, then {@code rrc_node_add}): give the new node the member list of the
 * cluster ({@code FOUND_PREPARE} and {@code FOUND_COMMIT} to that node only), then {@code MEMBER_ADD}
 * to the leader. Every change then waits for the node list ({@link ChangeWait}).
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
        Router.Reply r =
                router.callNodeOnly(
                        node,
                        "ask " + node + " for its health",
                        FrameType.HEALTH,
                        HealthFrames::encodeRequest,
                        FrameType.HEALTH_OK);
        HealthFrames h = HealthFrames.decode(r.body());
        return NodeInfos.health(h.state(), h.reasons());
    }

    @Override
    public NodeInfo add(NodeAddress node) {
        return add(node, WaitFor.MEMBER, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo add(NodeAddress node, WaitFor waitFor) {
        return add(node, waitFor, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo add(NodeAddress node, WaitFor waitFor, Duration timeout) {
        Objects.requireNonNull(waitFor, "waitFor");
        return addNode(node, false, waitFor, timeout);
    }

    @Override
    public NodeInfo addReadOnly(NodeAddress node) {
        return addReadOnly(node, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo addReadOnly(NodeAddress node, Duration timeout) {
        return addNode(node, true, WaitFor.MEMBER, timeout);
    }

    @Override
    public NodeInfo promote(NodeAddress node) {
        return promote(node, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo promote(NodeAddress node, Duration timeout) {
        checkMember(node, timeout);
        String change = "promote node " + node;
        Router.Reply ok =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        change,
                        FrameType.MEMBER_PROMOTE,
                        id -> MemberFrames.encodeChange(id, node.host(), node.port()),
                        FrameType.MEMBER_OK);
        MemberFrames.decodeOk(ok.body());
        ChangeWait.View v =
                ChangeWait.await(
                        router,
                        ok.node(),
                        timeout,
                        change,
                        view -> {
                            NodeRow row = find(view.listing(), node);
                            return row == null
                                    ? "does not list " + node
                                    : row.voting() ? null : "does not list " + node + " as a voter";
                        });
        return NodeInfos.nodeInfo(v.node(), find(v.listing(), node));
    }

    @Override
    public void remove(NodeAddress node) {
        remove(node, ChangeWait.DEFAULT);
    }

    @Override
    public void remove(NodeAddress node, Duration timeout) {
        checkMember(node, timeout);
        String change = "remove node " + node;
        Router.Reply ok =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        change,
                        FrameType.MEMBER_REMOVE,
                        id -> MemberFrames.encodeChange(id, node.host(), node.port()),
                        FrameType.MEMBER_OK);
        MemberFrames.decodeOk(ok.body());
        ChangeWait.await(
                router,
                ok.node(),
                timeout,
                change,
                view -> find(view.listing(), node) == null ? null : "still lists " + node);
    }

    private static void checkMember(NodeAddress node, Duration timeout) {
        Objects.requireNonNull(node, "node");
        Names.memberHost(node.host());
        ChangeWait.checkTimeout(timeout);
    }

    private NodeInfo addNode(
            NodeAddress node, boolean readOnly, WaitFor waitFor, Duration timeout) {
        checkMember(node, timeout);
        String change = (readOnly ? "add read-only node " : "add node ") + node;

        // 1. The member list and the settings as one node knows them. A node it lists already needs
        // no list, but is asked whether it is forming (rrc_found_joiner).
        Router.Reply r = request(router, "list the nodes to " + change);
        NodeListing cluster = NodeListing.decode(r.body());

        if (find(cluster, node) == null) {
            giveMemberList(node, r.node(), cluster);
        } else {
            checkListed(node);
        }

        // 2. The leader adds the node. From here a refusal leaves the node with the list.
        Router.Reply ok =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        change,
                        FrameType.MEMBER_ADD,
                        id -> MemberFrames.encodeAdd(id, node.host(), node.port(), readOnly),
                        FrameType.MEMBER_OK);
        MemberFrames.decodeOk(ok.body());

        // 3. Wait until the leader lists it (and, for VOTER, until it votes).
        ChangeWait.View v =
                ChangeWait.await(
                        router,
                        ok.node(),
                        timeout,
                        change,
                        view -> {
                            NodeRow row = find(view.listing(), node);

                            if (row == null) {
                                return "does not list " + node;
                            }

                            return waitFor == WaitFor.VOTER && !row.voting()
                                    ? "does not list " + node + " as a voter"
                                    : null;
                        });
        return NodeInfos.nodeInfo(v.node(), find(v.listing(), node));
    }

    /**
     * Asks a node the cluster lists for its node list, as {@code rrc_found_joiner} does. Every node
     * lists an address until its removal applies, so a node started again as forming right after a
     * removal would get no member list. A member that answers, or a node that answers
     * {@code FOUNDED}, goes on (the leader answers {@code MEMBER_EXISTS} for a member); a forming
     * node is refused with {@code BUSY}, nothing changed; any other failure is thrown as it is.
     */
    private void checkListed(NodeAddress node) {
        ErrorCode answer;

        try {
            NodeListing.decode(
                    router.callNodeOnly(
                                    node,
                                    "ask " + node + ", which the cluster lists, for its node list",
                                    FrameType.NODE_LIST,
                                    NodeListing::encodeRequest,
                                    FrameType.NODE_LIST_OK)
                            .body());
            return;
        } catch (ServerException e) {
            answer = e.errorCode();

            if (answer != ErrorCode.FORMING && answer != ErrorCode.FOUNDED) {
                throw e;
            }
        }

        // The connection is of no more use: a forming node is not a member yet, and a founded one
        // drops it when it restarts. A member's connection stays open for other requests.
        router.disconnectNode(node);

        if (answer == ErrorCode.FORMING) {
            throw new ServerException(
                    ErrorCode.BUSY,
                    WireErrorCodes.toWire(ErrorCode.BUSY),
                    "cannot add "
                            + node
                            + ": the cluster still lists it (its removal has not applied yet) "
                            + "and it is forming; try again once the removal applied, nothing "
                            + "was changed");
        }
    }

    /**
     * Gives a forming node the member list, as {@code rrc_found_joiner} does: voters first, then the
     * other members, then the new node (not a voter), with the settings in use. A node that is not
     * forming is refused with {@link NodeHoldsMemberListException}.
     */
    private void giveMemberList(NodeAddress node, NodeAddress answered, NodeListing cluster) {
        List<NodeRow> rows = cluster.nodes();
        List<FoundFrames.Node> list = new ArrayList<>(rows.size() + 1);
        List<NodeAddress> voters = new ArrayList<>();

        for (int pass = 0; pass < 2; pass++) {
            for (NodeRow row : rows) {
                if (row.voting() == (pass == 0)) {
                    NodeAddress a = NodeInfos.nodeInfo(answered, row).address();
                    list.add(new FoundFrames.Node(a.host(), a.port()));

                    if (pass == 0) {
                        voters.add(a);
                    }
                }
            }
        }

        if (voters.size() < 2) {
            throw new IllegalStateException(
                    "cannot add "
                            + node
                            + ": the cluster has "
                            + voters.size()
                            + (voters.size() == 1 ? " voter" : " voters")
                            + ", and a node joins a cluster of 2 or more voters "
                            + "(a standalone node cannot grow); nothing was sent");
        }

        if (rows.size() >= FoundFrames.NODES_MAX) {
            throw new IllegalStateException(
                    "cannot add "
                            + node
                            + ": the cluster has "
                            + rows.size()
                            + " members, the most it can have is "
                            + FoundFrames.NODES_MAX
                            + "; nothing was sent");
        }

        list.add(new FoundFrames.Node(node.host(), node.port()));
        int voterCount = voters.size();

        try {
            FoundFrames.decodeOk(
                    router.callNodeOnly(
                                    node,
                                    "give " + node + " the member list",
                                    FrameType.FOUND_PREPARE,
                                    id ->
                                            FoundFrames.encodePrepare(
                                                    id, voterCount, cluster.settings(), list),
                                    FrameType.FOUND_OK)
                            .body());
        } catch (ServerException e) {
            if (e.errorCode() != ErrorCode.NOT_FORMING) {
                throw e;
            }

            // Strict, as rr_cluster add-node (owner, 2026-12-05): a node removed from this cluster
            // lists the
            // same members as one that saved the list in a failed add, and taking it back with its
            // old data
            // leaves a voter that never links up. A node that never got added has no data to lose.
            throw new NodeHoldsMemberListException(
                    node
                            + " is not forming: it saved a member list (from a failed "
                            + "earlier add, a removal, or another cluster). Stop it, wipe its data folder and start it again; "
                            + "nothing was changed",
                    node,
                    e);
        }

        int digest =
                FoundFrames.digest(
                        FoundFrames.encodePrepare(0, voterCount, cluster.settings(), list));
        FoundFrames.decodeOk(
                router.callNodeOnly(
                                node,
                                "make " + node + " save the member list",
                                FrameType.FOUND_COMMIT,
                                id -> FoundFrames.encodeCommit(id, digest),
                                FrameType.FOUND_OK)
                        .body());
        // The node restarts as a member about 300 ms after its commit and drops the connection.
        router.disconnectNode(node);
    }

    /** The row of an address, or {@code null}. */
    private static NodeRow find(NodeListing listing, NodeAddress node) {
        for (NodeRow r : listing.nodes()) {
            if (r.port() == node.port() && r.host().equals(node.host())) {
                return r;
            }
        }

        return null;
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
        return router.call(
                Router.Route.ANY,
                what,
                FrameType.NODE_LIST,
                NodeListing::encodeRequest,
                FrameType.NODE_LIST_OK);
    }
}
