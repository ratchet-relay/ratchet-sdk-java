package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.cluster.HealthReason;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * Member rows and health states of the wire as {@link NodeInfo} and {@link NodeHealth}, for the node
 * list, the group list and {@code HEALTH}.
 */
final class NodeInfos {

    private NodeInfos() {}

    /** A member row of {@code NODE_LIST_OK} or {@code GROUP_INFO}. Its leader bit is not read. */
    static NodeInfo nodeInfo(NodeAddress node, NodeRow row) {
        NodeAddress address;

        try {
            address = NodeAddress.of(row.host(), row.port());
        } catch (IllegalArgumentException e) {
            throw TopicsImpl.protocolError(
                    node,
                    "sent node "
                            + row.id()
                            + " at "
                            + row.host()
                            + ":"
                            + row.port()
                            + ": "
                            + e.getMessage());
        }

        Duration age = row.ageMs() == NodeRow.AGE_NONE ? null : Duration.ofMillis(row.ageMs());
        return Values.nodeInfo()
                .create(
                        row.id(),
                        address,
                        row.voting(),
                        row.readOnly(),
                        row.self(),
                        health(row.state(), row.reasons()),
                        age);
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

        if ((reasons & NodeRow.REASON_GROUP_NOT_OPEN) != 0) {
            known.add(HealthReason.GROUP_NOT_OPEN);
        }

        if ((reasons & NodeRow.REASON_CLUSTER_HELD_OUT) != 0) {
            known.add(HealthReason.CLUSTER_HELD_OUT);
        }

        if ((reasons & NodeRow.REASON_LOG_FULL) != 0) {
            known.add(HealthReason.LOG_FULL);
        }

        Set<HealthReason> out = Collections.unmodifiableSet(known);
        return Values.nodeHealth()
                .create(
                        s,
                        out,
                        reasons
                                & ~(NodeRow.REASON_EXTENSION_MISSING
                                        | NodeRow.REASON_APPLY_STOPPED
                                        | NodeRow.REASON_GROUP_NOT_OPEN
                                        | NodeRow.REASON_CLUSTER_HELD_OUT
                                        | NodeRow.REASON_LOG_FULL));
    }
}
