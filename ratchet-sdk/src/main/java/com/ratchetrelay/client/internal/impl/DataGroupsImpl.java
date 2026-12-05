package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.DataGroups;
import com.ratchetrelay.client.cluster.HealthReason;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.GroupListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.routing.Router;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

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
        for (int attempt = 0; attempt < TopicsImpl.LIST_ATTEMPTS; attempt++) {
            List<DataGroupInfo> groups = pass();
            if (groups != null) {
                return groups;
            }
        }
        throw new ListChangedException("gave up after " + TopicsImpl.LIST_ATTEMPTS + " attempts to " + WHAT
            + ": groups came or went during each one");
    }

    /** One pass, all from one node. Null when the group count moved under it. */
    private List<DataGroupInfo> pass() {
        Router.Reply first = router.call(Router.Route.ANY, WHAT, FrameType.GROUP_LIST,
            id -> GroupListing.encodeRequest(id, 0), FrameType.GROUP_INFO);
        NodeAddress node = first.node();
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
                r = GroupListing.decode(router.callNode(node, WHAT, FrameType.GROUP_LIST,
                    id -> GroupListing.encodeRequest(id, index), FrameType.GROUP_INFO).body());
            }
            if (r.count() != count) {
                // A group came or went: the indexes moved.
                return null;
            }
            if (r.index() != i) {
                throw TopicsImpl.protocolError(node, "answered group index " + i + " with index " + r.index());
            }
            out.add(info(node, r));
        }
        return Collections.unmodifiableList(out);
    }

    private static DataGroupInfo info(NodeAddress node, GroupListing r) {
        if (r.name().isEmpty()) {
            throw TopicsImpl.protocolError(node, "sent group index " + r.index() + " with no name");
        }
        List<NodeInfo> members = new ArrayList<>(r.members().size());
        NodeInfo leader = null;
        for (NodeRow row : r.members()) {
            NodeInfo m = nodeInfo(node, row);
            members.add(m);
            if (r.leader() != 0 && row.id() == r.leader()) {
                leader = m;
            }
        }
        int flags = r.flags();
        return Values.dataGroupInfo().create(r.name(), leader, Collections.unmodifiableList(members), r.topicCount(),
            r.txlogBytes(), r.zone().isEmpty() ? null : r.zone(), r.tags(), (flags & GroupListing.CLUSTER) != 0,
            (flags & GroupListing.DEFAULT) != 0, (flags & GroupListing.DEGRADED) != 0,
            (flags & GroupListing.HOSTED) != 0);
    }

    /** A member row of {@code NODE_LIST_OK} or {@code GROUP_INFO}. Its leader bit is not read. */
    static NodeInfo nodeInfo(NodeAddress node, NodeRow row) {
        NodeAddress address;
        try {
            address = NodeAddress.of(row.host(), row.port());
        } catch (IllegalArgumentException e) {
            throw TopicsImpl.protocolError(node, "sent node " + row.id() + " at " + row.host() + ":" + row.port()
                + ": " + e.getMessage());
        }
        Duration age = row.ageMs() == NodeRow.AGE_NONE ? null : Duration.ofMillis(row.ageMs());
        return Values.nodeInfo().create(row.id(), address, row.voting(), row.readOnly(), row.self(),
            health(row.state(), row.reasons()), age);
    }

    static NodeHealth health(int state, long reasons) {
        HealthState s;
        switch (state) {
            case NodeRow.STATE_OK:
                s = HealthState.OK;
                break;
            case NodeRow.STATE_DEGRADED:
                s = HealthState.DEGRADED;
                break;
            case NodeRow.STATE_UNHEALTHY:
                s = HealthState.UNHEALTHY;
                break;
            default:
                s = HealthState.UNKNOWN;
                break;
        }
        EnumSet<HealthReason> known = EnumSet.noneOf(HealthReason.class);
        if ((reasons & NodeRow.REASON_EXTENSION_MISSING) != 0) {
            known.add(HealthReason.EXTENSION_MISSING);
        }
        if ((reasons & NodeRow.REASON_APPLY_STOPPED) != 0) {
            known.add(HealthReason.APPLY_STOPPED);
        }
        Set<HealthReason> out = Collections.unmodifiableSet(known);
        return Values.nodeHealth().create(s, out,
            reasons & ~(NodeRow.REASON_EXTENSION_MISSING | NodeRow.REASON_APPLY_STOPPED));
    }
}
