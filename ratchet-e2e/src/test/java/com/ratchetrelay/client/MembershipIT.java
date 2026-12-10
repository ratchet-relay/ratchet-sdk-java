package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.ClusterFounder;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.cluster.Nodes;
import com.ratchetrelay.client.cluster.SettingResult;
import com.ratchetrelay.client.cluster.WaitFor;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.NodeHoldsMemberListException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalCluster;
import com.ratchetrelay.test.LocalRrd;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 7b end to end: membership and setting changes against clustered {@code rrd} processes,
 * founded by {@link ClusterFounder} first.
 */
@RequiresRrd
@Timeout(180)
class MembershipIT {

    private static final Duration WAIT = Duration.ofSeconds(60);

    /** Starts {@code count} forming nodes and founds the first three. */
    private static LocalCluster founded(int count) throws Exception {
        LocalCluster cluster = LocalCluster.startForming(3);

        try {
            cluster.founder().build().found(WAIT);

            for (int i = 3; i < count; i++) {
                cluster.startNode();
            }

            return cluster;
        } catch (Exception | Error e) {
            cluster.close();
            throw e;
        }
    }

    /** A client with one seed, so every request that any node answers goes to that node. */
    private static RatchetClient clientOf(
            LocalCluster cluster, LocalRrd seed, Duration requestTimeout) {
        return RatchetClient.builder()
                .tls(cluster.clientTls())
                .node(seed.address().toString())
                .requestTimeout(requestTimeout)
                .build();
    }

    private static NodeInfo row(List<NodeInfo> nodes, NodeAddress a) {
        for (NodeInfo n : nodes) {
            if (n.address().equals(a)) {
                return n;
            }
        }

        return null;
    }

    @Test
    void addReadOnlyThenPromoteThenRemove() throws Exception {
        try (LocalCluster cluster = founded(4);
                RatchetClient client = clientOf(cluster, cluster.node(0), Duration.ofSeconds(30))) {
            Nodes nodes = client.cluster().nodes();
            NodeAddress n = cluster.node(3).address();

            NodeInfo added = nodes.addReadOnly(n);
            assertEquals(n, added.address(), cluster.logs());
            assertTrue(added.isReadOnly(), added.toString());
            assertFalse(added.isVoting(), added.toString());

            // A new node must catch up first: NOT_CAUGHT_UP is retryable, and the client does not
            // retry.
            NodeInfo promoted = null;
            long deadline = System.nanoTime() + WAIT.toNanos();

            while (promoted == null) {
                try {
                    promoted = nodes.promote(n, WAIT);
                } catch (ServerException e) {
                    if (e.errorCode() != ErrorCode.NOT_CAUGHT_UP || System.nanoTime() > deadline) {
                        throw e;
                    }

                    Thread.sleep(100);
                }
            }

            assertTrue(promoted.isVoting(), promoted.toString());
            assertFalse(promoted.isReadOnly(), promoted.toString());
            assertEquals(4, client.cluster().groups().list().get(0).voters().size());

            nodes.remove(n);
            assertEquals(null, row(nodes.list(), n), nodes.list().toString());
            assertEquals(3, nodes.list().size());

            // A removed node keeps its old list and data: taken back as is, it would never link up.
            NodeHoldsMemberListException removed =
                    assertThrows(NodeHoldsMemberListException.class, () -> nodes.add(n));
            assertEquals(n, removed.node());
            assertEquals(3, nodes.list().size());

            // Wiped, it is forming again and joins.
            cluster.node(3).wipe();
            assertEquals(n, nodes.add(n).address());
        }
    }

    @Test
    void aListedNodeThatIsFormingAgainIsRefusedWithBusyUntilItIsRemoved() throws Exception {
        try (LocalCluster cluster = founded(4);
                RatchetClient client = clientOf(cluster, cluster.node(0), Duration.ofSeconds(30))) {
            Nodes nodes = client.cluster().nodes();
            LocalRrd joiner = cluster.node(3);
            NodeAddress n = joiner.address();
            nodes.addReadOnly(n);

            // Wiped while a member, it is forming while the cluster lists it: as right after a
            // removal of its address that has not applied yet (server B14). Nothing changes.
            joiner.wipe();
            ServerException busy = assertThrows(ServerException.class, () -> nodes.add(n));
            assertEquals(ErrorCode.BUSY, busy.errorCode(), busy + "\n" + cluster.logs());
            assertTrue(busy.isRetryable());
            assertEquals(4, nodes.list().size());

            // Once the removal applied, the forming node gets the member list and joins.
            nodes.remove(n);
            assertEquals(3, nodes.list().size());
            assertEquals(n, nodes.add(n).address(), cluster.logs());
            assertEquals(4, nodes.list().size());
        }
    }

    @Test
    void addForAVoterWaitsUntilTheLeaderPromotesIt() throws Exception {
        try (LocalCluster cluster = founded(4);
                RatchetClient client = clientOf(cluster, cluster.node(1), Duration.ofSeconds(30))) {
            NodeAddress n = cluster.node(3).address();
            NodeInfo added = client.cluster().nodes().add(n, WaitFor.VOTER);
            assertTrue(added.isVoting(), added + "\n" + cluster.logs());
            assertTrue(row(client.cluster().nodes().list(), n).isVoting());

            ServerException again =
                    assertThrows(ServerException.class, () -> client.cluster().nodes().add(n));
            assertEquals(ErrorCode.MEMBER_EXISTS, again.errorCode());
        }
    }

    @Test
    void settingsChangeAndShow() throws Exception {
        try (LocalCluster cluster = founded(3);
                RatchetClient client = clientOf(cluster, cluster.node(2), Duration.ofSeconds(30))) {
            SettingResult min = client.cluster().settings().setMinVoters(2);
            assertFalse(min.isRestartRequired());
            SettingResult frame = client.cluster().settings().setMaxFrameBytes(1 << 20, WAIT);
            assertTrue(frame.isRestartRequired());
            SettingResult groups = client.cluster().settings().setMaxGroups(32);
            assertFalse(groups.isRestartRequired());
            SettingResult appends = client.cluster().settings().setMaxInflightAppends(8);
            assertFalse(appends.isRestartRequired());

            ClusterSettings now = client.cluster().settings().get();
            assertEquals(
                    ClusterSettings.builder()
                            .minVoters(2)
                            .maxFrameBytes(1 << 20)
                            .maxGroups(32)
                            .maxInflightAppends(8)
                            .build(),
                    now);

            ServerException above =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().settings().setMinVoters(4));
            assertEquals(ErrorCode.MIN_VOTERS_ABOVE, above.errorCode());
        }
    }

    @Test
    void removeRefusesTheFloorAndTheLeader() throws Exception {
        try (LocalCluster cluster = founded(3);
                RatchetClient client = clientOf(cluster, cluster.node(0), Duration.ofSeconds(30))) {
            NodeAddress leader =
                    client.cluster().groups().list().get(0).leader().orElseThrow().address();
            NodeAddress follower = null;

            for (LocalRrd n : cluster.nodes()) {
                if (!n.address().equals(leader)) {
                    follower = n.address();
                }
            }

            NodeAddress f = follower;

            // 3 voters, min_voters 3: no voter may go.
            ServerException floor =
                    assertThrows(ServerException.class, () -> client.cluster().nodes().remove(f));
            assertEquals(ErrorCode.MIN_VOTERS_FLOOR, floor.errorCode());
            assertFalse(floor.isRetryable());

            client.cluster().settings().setMinVoters(2);
            ServerException self =
                    assertThrows(
                            ServerException.class, () -> client.cluster().nodes().remove(leader));
            assertEquals(ErrorCode.MEMBER_IS_LEADER, self.errorCode());
            assertTrue(self.isRetryable());

            ServerException none =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().nodes().promote(NodeAddress.of("127.0.0.1", 1)));
            assertEquals(ErrorCode.NOT_MEMBER, none.errorCode());
        }
    }

    @Test
    void aStandaloneNodeCannotGrow() throws Exception {
        int port;

        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }

        try (LocalRrd server = LocalRrd.start();
                RatchetClient client =
                        RatchetClient.builder()
                                .tls(server.clientTls())
                                .node(server.address().toString())
                                .build()) {
            IllegalStateException e =
                    assertThrows(
                            IllegalStateException.class,
                            () -> client.cluster().nodes().add(NodeAddress.of("127.0.0.1", port)));
            assertTrue(e.getMessage().contains("standalone"), e.getMessage());
        }
    }

    @Test
    void anAddWhoseLastStepFailedNeedsAWipeThenWorks() throws Exception {
        try (LocalCluster cluster = founded(4)) {
            LocalRrd joiner = cluster.node(3);
            NodeAddress leader;

            try (RatchetClient c = clientOf(cluster, cluster.node(0), Duration.ofSeconds(30))) {
                leader = c.cluster().groups().list().get(0).leader().orElseThrow().address();
            }

            LocalRrd follower = null;
            List<LocalRrd> stopped = new ArrayList<>();

            for (int i = 0; i < 3; i++) {
                LocalRrd n = cluster.node(i);

                if (follower == null && !n.address().equals(leader)) {
                    follower = n;
                } else {
                    stopped.add(n);
                }
            }

            // Only one voter of three is left: the joiner gets the list, but no leader adds it.
            for (LocalRrd n : stopped) {
                n.stop();
            }

            try (RatchetClient c = clientOf(cluster, follower, Duration.ofSeconds(3))) {
                RatchetException first =
                        assertThrows(
                                RatchetException.class,
                                () ->
                                        c.cluster()
                                                .nodes()
                                                .add(
                                                        joiner.address(),
                                                        WaitFor.MEMBER,
                                                        Duration.ofSeconds(3)));
                assertFalse(first instanceof NodeHoldsMemberListException, first.toString());
            }

            assertTrue(joiner.log().contains("member list"), joiner.log());

            for (LocalRrd n : stopped) {
                n.restart();
            }

            try (RatchetClient c = clientOf(cluster, follower, Duration.ofSeconds(10))) {
                // Wait for a working leader: a setting change to the value in use goes through it.
                long until = System.nanoTime() + WAIT.toNanos();

                for (; ; ) {
                    try {
                        c.cluster().settings().setMinVoters(3);
                        break;
                    } catch (RatchetException e) {
                        if (!e.isRetryable() || System.nanoTime() > until) {
                            throw new AssertionError(e + "\n" + cluster.logs(), e);
                        }

                        Thread.sleep(200);
                    }
                }

                // The node saved the list: it is not forming, and the client cannot tell it from a
                // removed one.
                NodeHoldsMemberListException held =
                        assertThrows(
                                NodeHoldsMemberListException.class,
                                () -> c.cluster().nodes().add(joiner.address()));
                assertEquals(joiner.address(), held.node());
                assertEquals(3, c.cluster().nodes().list().size());

                joiner.wipe();
                NodeInfo added = c.cluster().nodes().add(joiner.address(), WaitFor.VOTER);
                assertTrue(added.isVoting(), added + "\n" + joiner.log());
                assertEquals(4, c.cluster().nodes().list().size());
            }
        }
    }
}
