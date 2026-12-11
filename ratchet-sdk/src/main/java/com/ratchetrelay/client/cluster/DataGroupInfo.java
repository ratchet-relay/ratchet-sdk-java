package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.internal.impl.Values;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A data group as one node saw it when it answered. Leader, members and {@link #txlogBytes()} are
 * known only when that node hosts the group ({@link #isHostedByAnsweringNode()}); otherwise the
 * leader is empty, the member lists are empty and the txlog bytes are 0.
 */
public final class DataGroupInfo {

    static {
        Values.registerDataGroupInfo(DataGroupInfo::new);
    }

    private final String name;
    private final NodeInfo leader;
    private final List<NodeInfo> members;
    private final List<NodeInfo> voters;
    private final List<NodeInfo> learners;
    private final List<NodeInfo> membersNotOpen;
    private final long topicCount;
    private final long txlogBytes;
    private final String zoneFilter;
    private final List<String> tagFilters;
    private final boolean clusterGroup;
    private final boolean defaultGroup;
    private final boolean degraded;
    private final boolean hosted;
    private final boolean leaderTransferRunning;

    private DataGroupInfo(
            String name,
            NodeInfo leader,
            List<NodeInfo> members,
            List<NodeInfo> membersNotOpen,
            long topicCount,
            long txlogBytes,
            String zoneFilter,
            List<String> tagFilters,
            boolean clusterGroup,
            boolean defaultGroup,
            boolean degraded,
            boolean hosted,
            boolean leaderTransferRunning) {
        List<NodeInfo> v = new ArrayList<>();
        List<NodeInfo> l = new ArrayList<>();

        for (NodeInfo m : members) {
            (m.isVoting() ? v : l).add(m);
        }

        this.name = name;
        this.leader = leader;
        this.members = members;
        this.voters = Collections.unmodifiableList(v);
        this.learners = Collections.unmodifiableList(l);
        this.membersNotOpen = membersNotOpen;
        this.topicCount = topicCount;
        this.txlogBytes = txlogBytes;
        this.zoneFilter = zoneFilter;
        this.tagFilters = tagFilters;
        this.clusterGroup = clusterGroup;
        this.defaultGroup = defaultGroup;
        this.degraded = degraded;
        this.hosted = hosted;
        this.leaderTransferRunning = leaderTransferRunning;
    }

    /**
     * The name. The cluster group is {@code cluster}, a name no other group can take.
     *
     * @return the group name
     */
    public String name() {
        return name;
    }

    /**
     * The leader of the group.
     *
     * @return its member row; empty when no leader is known or the answering node does not host the
     *     group
     */
    public Optional<NodeInfo> leader() {
        return Optional.ofNullable(leader);
    }

    /**
     * Every member, voters and learners, in the order the server sent them.
     *
     * @return the members, unmodifiable; empty when the answering node does not host the group
     */
    public List<NodeInfo> members() {
        return members;
    }

    /**
     * The members that vote.
     *
     * @return the voters, unmodifiable
     */
    public List<NodeInfo> voters() {
        return voters;
    }

    /**
     * The members that do not vote.
     *
     * @return the learners, unmodifiable
     */
    public List<NodeInfo> learners() {
        return learners;
    }

    /**
     * The members that reported this group as not open on them: the node's copy of the group is
     * closed, lost or held out, so the node does not serve the group. Such a member also has
     * {@link HealthReason#GROUP_NOT_OPEN} in its health, as it has in every group and in the node
     * list; only this list says which group it is. A node that has the group not open and answers
     * itself does not host the group, so it lists no members: ask another member.
     *
     * @return those members, in the order of {@link #members()}, unmodifiable; empty when every
     *     member has the group open or the answering node does not host the group
     */
    public List<NodeInfo> membersNotOpen() {
        return membersNotOpen;
    }

    /**
     * The topics in the group.
     *
     * @return the count; 0 for the cluster group, which holds no topic
     */
    public long topicCount() {
        return topicCount;
    }

    /**
     * The size of the group's transaction log on the answering node: its files times
     * {@code txlog_file_bytes}, so an upper bound.
     *
     * @return the size in bytes; 0 when the answering node does not host the group
     */
    public long txlogBytes() {
        return txlogBytes;
    }

    /**
     * The zone that the group's nodes must be in.
     *
     * @return the zone; empty for none (always, until the server places groups)
     */
    public Optional<String> zoneFilter() {
        return Optional.ofNullable(zoneFilter);
    }

    /**
     * The tags that the group's nodes must have.
     *
     * @return the tags, unmodifiable; empty for none (always, until the server places groups)
     */
    public List<String> tagFilters() {
        return tagFilters;
    }

    /**
     * Whether this is the cluster group, which holds the cluster's metadata.
     *
     * @return true for the cluster group
     */
    public boolean isClusterGroup() {
        return clusterGroup;
    }

    /**
     * Whether this is the default group, which takes topics made without a group.
     *
     * @return true for the default group
     */
    public boolean isDefaultGroup() {
        return defaultGroup;
    }

    /**
     * Whether the group is degraded: a voter is unhealthy, has no recent report or reported the
     * group as not open ({@link #membersNotOpen()}), or no leader is known. Set when the answering
     * node hosts the group, and also when it does not host the group but is a voter of it: the
     * group is then not open on the answering node.
     *
     * @return true when degraded
     */
    public boolean isDegraded() {
        return degraded;
    }

    /**
     * Whether the answering node runs this group. Leader, members and txlog bytes are known only then.
     *
     * @return true when it does
     */
    public boolean isHostedByAnsweringNode() {
        return hosted;
    }

    /**
     * Whether a leader transfer of this group runs ({@link DataGroups#transferLeader(String)}). While
     * it runs the group takes no publish, at most one election timeout. Only the node that leads the
     * group knows it: when another node answered, this is {@code false}.
     *
     * @return true when the answering node leads the group and moves the lead to another voter
     */
    public boolean isLeaderTransferRunning() {
        return leaderTransferRunning;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof DataGroupInfo)) {
            return false;
        }

        DataGroupInfo other = (DataGroupInfo) o;
        return topicCount == other.topicCount
                && txlogBytes == other.txlogBytes
                && clusterGroup == other.clusterGroup
                && defaultGroup == other.defaultGroup
                && degraded == other.degraded
                && hosted == other.hosted
                && leaderTransferRunning == other.leaderTransferRunning
                && name.equals(other.name)
                && Objects.equals(leader, other.leader)
                && members.equals(other.members)
                && membersNotOpen.equals(other.membersNotOpen)
                && Objects.equals(zoneFilter, other.zoneFilter)
                && tagFilters.equals(other.tagFilters);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                name,
                leader,
                members,
                membersNotOpen,
                topicCount,
                txlogBytes,
                zoneFilter,
                tagFilters,
                clusterGroup,
                defaultGroup,
                degraded,
                hosted,
                leaderTransferRunning);
    }

    @Override
    public String toString() {
        return "DataGroupInfo{name="
                + name
                + ", leader="
                + (leader == null ? null : leader.address())
                + ", members="
                + members
                + ", membersNotOpen="
                + addresses(membersNotOpen)
                + ", topicCount="
                + topicCount
                + ", txlogBytes="
                + txlogBytes
                + ", zoneFilter="
                + zoneFilter
                + ", tagFilters="
                + tagFilters
                + ", clusterGroup="
                + clusterGroup
                + ", defaultGroup="
                + defaultGroup
                + ", degraded="
                + degraded
                + ", hosted="
                + hosted
                + ", leaderTransferRunning="
                + leaderTransferRunning
                + "}";
    }

    private static List<NodeAddress> addresses(List<NodeInfo> nodes) {
        List<NodeAddress> out = new ArrayList<>(nodes.size());

        for (NodeInfo n : nodes) {
            out.add(n.address());
        }

        return out;
    }
}
