package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.DataGroups;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.LeaderTransferFailedException;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.GroupListing;
import com.ratchetrelay.client.internal.protocol.LeaderFrames;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.routing.Router;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;

/**
 * {@link DataGroups} over {@code GROUP_LIST}. A list is read one group per request, all from one
 * node; a pass whose group count moves under it starts again, at most
 * {@link TopicsImpl#LIST_ATTEMPTS} times (as {@code rrc_group_list} does), then
 * {@link ListChangedException}.
 */
final class DataGroupsImpl implements DataGroups {

    private static final String WHAT = "list data groups";

    private final Router router;

    DataGroupsImpl(Router router) {
        this.router = router;
    }

    @Override
    public List<DataGroupInfo> list() {
        return read(null);
    }

    @Override
    public List<DataGroupInfo> list(NodeAddress node) {
        return read(Objects.requireNonNull(node, "node"));
    }

    /** Reads the list, again when it moved during a pass: from {@code only} alone, or any node. */
    private List<DataGroupInfo> read(NodeAddress only) {
        for (int attempt = 0; attempt < TopicsImpl.LIST_ATTEMPTS; attempt++) {
            List<DataGroupInfo> groups = pass(only);

            if (groups != null) {
                return groups;
            }
        }

        throw new ListChangedException(
                "gave up after "
                        + TopicsImpl.LIST_ATTEMPTS
                        + " attempts to "
                        + WHAT
                        + ": groups came or went during each one");
    }

    /** One pass, all from one node. Null when the group count moved under it. */
    private List<DataGroupInfo> pass(NodeAddress only) {
        Router.Reply first = ask(only, only != null, 0);
        // A node asked by the address it advertises is asked by it again: the router maps it.
        NodeAddress node = only != null ? only : first.node();
        GroupListing r = GroupListing.decode(first.body());
        long count = r.count();

        // The cluster group and the default group always exist.
        if (count < 2 || count > GroupListing.COUNT_MAX) {
            throw TopicsImpl.protocolError(node, "sent a group count of " + count);
        }

        List<DataGroupInfo> out = new ArrayList<>((int) count);

        for (long i = 0; i < count; i++) {
            if (i > 0) {
                long index = i;
                r = GroupListing.decode(ask(node, only != null, index).body());
            }

            if (r.count() != count) {
                // A group came or went: the indexes moved.
                return null;
            }

            if (r.index() != i) {
                throw TopicsImpl.protocolError(
                        node, "answered group index " + i + " with index " + r.index());
            }

            out.add(info(node, r));
        }

        return Collections.unmodifiableList(out);
    }

    @Override
    public NodeInfo transferLeader(String group) {
        return transferLeader(group, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo transferLeader(String group, Duration timeout) {
        return transfer(group, null, timeout);
    }

    @Override
    public NodeInfo transferLeader(String group, NodeAddress to) {
        return transferLeader(group, to, ChangeWait.DEFAULT);
    }

    @Override
    public NodeInfo transferLeader(String group, NodeAddress to, Duration timeout) {
        Objects.requireNonNull(to, "to");
        return transfer(group, to, timeout);
    }

    /**
     * {@code LEADER_TRANSFER} to the group's leader (any node redirects), then the wait of
     * {@code rrc_group_wait_leader}: read the group from the node that started the transfer until
     * the target leads, or no transfer runs and a leader is known.
     */
    private NodeInfo transfer(String group, NodeAddress to, Duration timeout) {
        Objects.requireNonNull(group, "group");
        Names.topicName("group name", group);

        if (to != null) {
            Names.memberHost(to.host());
        }

        ChangeWait.checkTimeout(timeout);
        String change =
                "move the leader of group '" + group + "'" + (to == null ? "" : " to " + to);
        // Not Route.CLUSTER_LEADER: a data group has its own leader, which must not become the
        // cluster leader hint.
        Router.Reply r =
                router.call(
                        Router.Route.ANY,
                        change,
                        FrameType.LEADER_TRANSFER,
                        id ->
                                LeaderFrames.encodeTransfer(
                                        id,
                                        group,
                                        to == null ? null : to.host(),
                                        to == null ? 0 : to.port()),
                        FrameType.LEADER_TRANSFER_OK);
        int target = LeaderFrames.decodeOk(r.body()).target();
        return awaitLeader(r.node(), group, target, timeout, change);
    }

    private NodeInfo awaitLeader(
            NodeAddress starter, String group, int target, Duration timeout, String change) {
        long deadline = System.nanoTime() + timeout.toNanos();
        long[] index = {-1};

        for (; ; ) {
            String missing;
            GroupListing g = null;

            try {
                g = find(starter, group, index);
                missing = g == null ? "the node that started it does not list the group" : null;
            } catch (RatchetException e) {
                missing = "the node that started it gave no group (last: " + e.getMessage() + ")";
            }

            if (g != null) {
                boolean running = (g.flags() & GroupListing.TRANSFER) != 0;

                if (g.leader() == target || (g.leader() != 0 && !running)) {
                    NodeInfo leader = info(starter, g).leader().orElse(null);

                    if (g.leader() != target) {
                        throw new LeaderTransferFailedException(
                                "the transfer ("
                                        + change
                                        + ") ended with node "
                                        + (leader == null
                                                ? Integer.toString(g.leader())
                                                : leader.address().toString())
                                        + " leading, not node id "
                                        + target
                                        + ": another voter won, or the transfer timed out; "
                                        + "ask again",
                                group,
                                leader);
                    }

                    missing =
                            leader == null
                                    ? "the node that started it lists no row for the new leader"
                                    : readNodeMissing(group, target);

                    if (missing == null) {
                        return leader;
                    }
                } else {
                    missing = running ? "the transfer still runs" : "no leader is known";
                }
            }

            long left = deadline - System.nanoTime();

            if (left <= 0) {
                throw new ChangePendingException(
                        "the leader accepted the change ("
                                + change
                                + "), but after "
                                + timeout
                                + " "
                                + missing
                                + "; it may still finish: list the groups");
            }

            try {
                Thread.sleep(Math.min(ChangeWait.POLL_MILLIS, Math.max(1, left / 1_000_000)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ChangePendingException(
                        "interrupted while waiting for the change ("
                                + change
                                + "): "
                                + missing
                                + "; it may still finish: list the groups");
            }
        }
    }

    /**
     * What the node this client reads from still lacks: {@code null} when it shows the target leading,
     * does not host the group (it knows no leader), or gives no answer.
     */
    private String readNodeMissing(String group, int target) {
        try {
            Router.Reply first =
                    router.call(
                            Router.Route.ANY,
                            WHAT,
                            FrameType.GROUP_LIST,
                            id -> GroupListing.encodeRequest(id, 0),
                            FrameType.GROUP_INFO);
            GroupListing g = GroupListing.decode(first.body());

            if (!g.name().equals(group)) {
                g = find(first.node(), group, new long[] {-1});
            }

            if (g == null || (g.flags() & GroupListing.HOSTED) == 0 || g.leader() == target) {
                return null;
            }

            return "node "
                    + first.node()
                    + ", which this client reads from, does not show node id "
                    + target
                    + " leading";
        } catch (RatchetException e) {
            return null;
        }
    }

    /**
     * The group of that name on one node, or {@code null} when it lists none. {@code index[0]} is the
     * index where it was found last (-1 for none): read first, and searched again when the name moved.
     */
    private GroupListing find(NodeAddress node, String group, long[] index) {
        if (index[0] >= 0) {
            GroupListing g = read(node, index[0]);

            if (g.name().equals(group)) {
                return g;
            }
        }

        GroupListing g = read(node, 0);
        long count = g.count();

        for (long i = 0; i < count; i++) {
            if (i > 0) {
                g = read(node, i);
            }

            if (g.name().equals(group)) {
                index[0] = i;
                return g;
            }
        }

        index[0] = -1;
        return null;
    }

    private GroupListing read(NodeAddress node, long index) {
        return GroupListing.decode(
                router.callNode(
                                node,
                                WHAT,
                                FrameType.GROUP_LIST,
                                id -> GroupListing.encodeRequest(id, index),
                                FrameType.GROUP_INFO)
                        .body());
    }

    /** One {@code GROUP_LIST}: to any node for no node, else to that node, alone when {@code only}. */
    private Router.Reply ask(NodeAddress node, boolean only, long index) {
        IntFunction<byte[]> body = id -> GroupListing.encodeRequest(id, index);

        if (node == null) {
            return router.call(
                    Router.Route.ANY, WHAT, FrameType.GROUP_LIST, body, FrameType.GROUP_INFO);
        }

        String what = only ? WHAT + " on " + node : WHAT;

        if (only) {
            return router.callNodeOnly(
                    node, what, FrameType.GROUP_LIST, body, FrameType.GROUP_INFO);
        }

        return router.callNode(node, what, FrameType.GROUP_LIST, body, FrameType.GROUP_INFO);
    }

    private static DataGroupInfo info(NodeAddress node, GroupListing r) {
        if (r.name().isEmpty()) {
            throw TopicsImpl.protocolError(node, "sent group index " + r.index() + " with no name");
        }

        List<NodeInfo> members = new ArrayList<>(r.members().size());
        List<NodeInfo> notOpen = new ArrayList<>();
        NodeInfo leader = null;

        for (NodeRow row : r.members()) {
            NodeInfo m = NodeInfos.nodeInfo(node, row);
            members.add(m);

            if (row.groupNotOpen()) {
                notOpen.add(m);
            }

            if (r.leader() != 0 && row.id() == r.leader()) {
                leader = m;
            }
        }

        int flags = r.flags();
        return Values.dataGroupInfo()
                .create(
                        r.name(),
                        leader,
                        Collections.unmodifiableList(members),
                        Collections.unmodifiableList(notOpen),
                        r.topicCount(),
                        r.txlogBytes(),
                        r.zone().isEmpty() ? null : r.zone(),
                        r.tags(),
                        (flags & GroupListing.CLUSTER) != 0,
                        (flags & GroupListing.DEFAULT) != 0,
                        (flags & GroupListing.DEGRADED) != 0,
                        (flags & GroupListing.HOSTED) != 0,
                        (flags & GroupListing.TRANSFER) != 0);
    }
}
