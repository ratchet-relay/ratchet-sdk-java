package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalCluster;
import com.ratchetrelay.test.LocalRrd;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 7c end to end: {@link com.ratchetrelay.client.cluster.ClusterFounder} against clustered
 * {@code rrd} processes that start forming.
 */
@RequiresRrd
@Timeout(120)
class FounderIT {

    private static final Duration WAIT = Duration.ofSeconds(60);

    @Test
    void foundsVotersAndALearnerWithTheGivenSettings() throws Exception {
        try (LocalCluster cluster = LocalCluster.startForming(4)) {
            ClusterSettings settings = ClusterSettings.builder().minVoters(2).maxGroups(32).build();
            List<NodeInfo> members = cluster.founder().settings(settings).build().found(WAIT);

            assertEquals(4, members.size(), members.toString());
            Set<NodeAddress> addresses = new HashSet<>();
            int voters = 0;

            for (NodeInfo m : members) {
                addresses.add(m.address());

                if (m.isVoting()) {
                    voters++;
                    assertFalse(m.isReadOnly(), m.toString());
                } else {
                    // Nodes after the voters are saved read-only (rr_cluster start-cluster does the
                    // same).
                    assertTrue(m.isReadOnly(), m.toString());
                    assertEquals(cluster.node(3).address(), m.address());
                }

                assertTrue(m.health().state() != HealthState.UNKNOWN, m.toString());
            }

            assertEquals(3, voters);

            for (LocalRrd n : cluster.nodes()) {
                assertTrue(addresses.contains(n.address()), n.address() + " in " + members);
            }

            try (RatchetClient client = cluster.client()) {
                assertEquals(settings, client.cluster().settings().get());
                assertEquals(4, client.cluster().nodes().list().size());
                DataGroupInfo c = client.cluster().groups().list().get(0);
                assertTrue(c.isClusterGroup());
                assertTrue(c.leader().isPresent(), c.toString());
                assertEquals(3, c.voters().size(), c.toString());
            }
        }
    }

    @Test
    void aRefusalAbortsEveryNode() throws Exception {
        try (LocalCluster cluster =
                LocalCluster.startForming(
                        3, LocalRrd.settings("cluster", "prepare_hold_timeout", "1s"))) {
            int port2 = cluster.node(2).address().port();
            // Node 2 is listed as localhost: its certificate says 127.0.0.1, so it is not in the
            // list.
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    com.ratchetrelay.client.cluster.ClusterFounder.builder()
                                            .tls(cluster.clientTls())
                                            .node(cluster.node(0).address().toString())
                                            .node(cluster.node(1).address().toString())
                                            .node("localhost:" + port2)
                                            .build()
                                            .found(WAIT));
            assertEquals(ErrorCode.SELF_NOT_IN_LIST, e.errorCode(), e.getMessage());

            // Nodes 0 and 1 held the list; aborted, they never drop it at the hold timeout.
            Thread.sleep(2500);

            for (int i = 0; i < 2; i++) {
                String log = cluster.node(i).log();
                assertTrue(log.contains("holding a member list"), log);
                assertFalse(log.contains("the member list was dropped"), log);
            }

            // Every node is still forming: the right list founds the cluster.
            assertEquals(3, cluster.founder().build().found(WAIT).size(), cluster.logs());
        }
    }

    @Test
    void anUnreachableNodeChangesNothing() throws Exception {
        int dead;

        try (ServerSocket s = new ServerSocket(0)) {
            dead = s.getLocalPort();
        }

        try (LocalCluster cluster = LocalCluster.startForming(2)) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class,
                            () -> cluster.founder().node("127.0.0.1:" + dead).build().found(WAIT));
            assertTrue(e.getMessage().contains(Integer.toString(dead)), e.getMessage());

            for (LocalRrd n : cluster.nodes()) {
                assertFalse(n.log().contains("holding a member list"), n.log());
            }
        }
    }
}
