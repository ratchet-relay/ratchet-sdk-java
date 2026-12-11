package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.DataGroups;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalCluster;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 8 end to end: {@code groups().transferLeader} against clustered {@code rrd} processes.
 */
@RequiresRrd
@Timeout(180)
class LeaderTransferIT {

    private static final System.Logger LOG = System.getLogger(LeaderTransferIT.class.getName());

    private static final Duration WAIT = Duration.ofSeconds(60);

    /**
     * Four nodes, three of them founded, for the tests that do not move the cluster lead: each
     * founding costs seconds. The fourth node stays outside until {@link #refusals} adds it.
     */
    private static LocalCluster shared;

    @BeforeAll
    static void startShared() throws Exception {
        shared = founded(4);
    }

    @AfterAll
    static void stopShared() throws Exception {
        if (shared != null) {
            shared.close();
        }
    }

    /**
     * Founds three nodes, waits until both groups have a leader, then starts the rest (not added).
     */
    private static LocalCluster founded(int count) throws Exception {
        LocalCluster cluster = LocalCluster.startForming(3);

        try {
            long start = System.nanoTime();
            cluster.founder().build().found(WAIT);
            long founded = System.nanoTime();
            awaitLeaders(cluster);
            // Evidence for the server: how long founding and the first elections take.
            LOG.log(
                    System.Logger.Level.INFO,
                    "founded in {0,number,#} ms; cluster and default led {1,number,#} ms later",
                    (founded - start) / 1_000_000,
                    (System.nanoTime() - founded) / 1_000_000);

            for (int i = 3; i < count; i++) {
                cluster.startNode();
            }

            return cluster;
        } catch (Exception | Error e) {
            cluster.close();
            throw e;
        }
    }

    /**
     * Waits for a leader of the cluster group and of the default data group. A new topic goes to
     * the default group, so without its leader a create waits out the server's 10 s pending limit
     * and gets BUSY. A group that elects none fails here, with the logs.
     */
    private static void awaitLeaders(LocalCluster cluster) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        String last = "";

        try (RatchetClient client = clientOf(cluster, cluster.node(0))) {
            for (; ; ) {
                boolean clusterLed = false;
                boolean defaultLed = false;

                try {
                    List<DataGroupInfo> groups = client.cluster().groups().list();
                    last = groups.toString();

                    for (DataGroupInfo g : groups) {
                        if (g.leader().isPresent()) {
                            clusterLed |= g.name().equals("cluster");
                            defaultLed |= g.name().equals("default");
                        }
                    }
                } catch (RatchetException e) {
                    if (!e.isRetryable()) {
                        throw e;
                    }

                    last = e.toString();
                }

                if (clusterLed && defaultLed) {
                    return;
                }

                if (System.nanoTime() > deadline) {
                    throw new AssertionError(
                            "the cluster and default groups do not both have a leader "
                                    + WAIT
                                    + " after founding: "
                                    + last
                                    + "\n"
                                    + cluster.logs());
                }

                Thread.sleep(200);
            }
        }
    }

    private static RatchetClient clientOf(LocalCluster cluster, LocalRrd seed) {
        return RatchetClient.builder()
                .tls(cluster.clientTls())
                .node(seed.address().toString())
                .requestTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Retries what is retryable: right after founding a voter may have no ok health report yet
     * ({@code NOT_CAUGHT_UP}), and an election can win over a transfer. Also retries
     * {@code NO_CANDIDATE}, which the SDK does not call retryable: when the leader picks the target
     * itself, it answers so while no other voter has an ok report and every committed entry, which
     * is the case for a moment after a write or an election.
     */
    private static <T> T retrying(Supplier<T> call) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();

        for (; ; ) {
            try {
                return call.get();
            } catch (RatchetException e) {
                boolean passes =
                        e.isRetryable()
                                || (e instanceof ServerException
                                        && ((ServerException) e).errorCode()
                                                == ErrorCode.NO_CANDIDATE);

                if (!passes || System.nanoTime() > deadline) {
                    throw e;
                }

                Thread.sleep(200);
            }
        }
    }

    private static DataGroupInfo group(RatchetClient client, String name) {
        for (DataGroupInfo g : client.cluster().groups().list()) {
            if (g.name().equals(name)) {
                return g;
            }
        }

        throw new AssertionError("no group " + name);
    }

    private static NodeInfo leaderOf(RatchetClient client, String name)
            throws InterruptedException {
        return retrying(() ->
                group(client, name)
                        .leader()
                        .orElseThrow(() ->
                                new ServerException(
                                        ErrorCode.NO_LEADER, 4, "no leader of " + name + " yet")));
    }

    @Test
    void movesTheClusterLeadToANamedVoterThenLetsTheLeaderPick() throws Exception {
        try (LocalCluster cluster = founded(3);
                RatchetClient client = clientOf(cluster, cluster.node(0))) {
            DataGroups groups = client.cluster().groups();
            NodeAddress before = leaderOf(client, "cluster").address();
            NodeAddress to = null;

            for (LocalRrd n : cluster.nodes()) {
                if (!n.address().equals(before)) {
                    to = n.address();
                }
            }

            NodeAddress target = to;

            NodeInfo now = retrying(() -> groups.transferLeader("cluster", target, WAIT));
            assertEquals(target, now.address(), cluster.logs());
            DataGroupInfo g = group(client, "cluster");
            assertEquals(target, g.leader().orElseThrow().address(), g.toString());
            assertFalse(g.isLeaderTransferRunning(), g.toString());

            // A voter that already leads: no error, nothing moves.
            assertEquals(target, groups.transferLeader("cluster", target).address());

            NodeInfo picked = retrying(() -> groups.transferLeader("cluster"));
            assertNotEquals(target, picked.address(), cluster.logs());
            assertEquals(picked.address(), leaderOf(client, "cluster").address());

            // Topic changes go to the new leader. Not retried: a BUSY here is the server's 10 s
            // pending limit running out, worth the logs.
            assertDoesNotThrow(
                    () ->
                            client.admin()
                                    .topics()
                                    .create("sdk-transfer-it.after", TopicOptions.defaults()),
                    cluster::logs);
        }
    }

    @Test
    void everyNodeAnswersTheListsAskedOfIt() throws Exception {
        LocalCluster cluster = shared;

        try (RatchetClient client = clientOf(cluster, cluster.node(0))) {
            List<NodeInfo> nodes = client.cluster().nodes().list();
            // The three founders at least: another test may have added the fourth node.
            assertTrue(nodes.size() >= 3, nodes.toString());

            for (NodeInfo node : nodes) {
                // Leader or not: the node asked answers, and says so in the cluster group's rows.
                // Retried: a node that another test just added answers FOUNDED until it restarts.
                List<DataGroupInfo> groups =
                        retrying(() -> client.cluster().groups().list(node.address()));
                DataGroupInfo clusterGroup = groups.get(0);
                assertTrue(clusterGroup.isHostedByAnsweringNode(), cluster::logs);
                NodeInfo answering =
                        clusterGroup.members().stream()
                                .filter(NodeInfo::isAnsweringNode)
                                .findFirst()
                                .orElseThrow();
                assertEquals(node.address(), answering.address(), cluster::logs);
                assertDoesNotThrow(
                        () -> retrying(() -> client.admin().topics().list(node.address())),
                        cluster::logs);
            }
        }
    }

    @Test
    void movesTheLeadOfTheDefaultGroup() throws Exception {
        LocalCluster cluster = shared;

        try (RatchetClient client = clientOf(cluster, cluster.node(1))) {
            NodeAddress before = leaderOf(client, "default").address();
            NodeInfo picked =
                    retrying(() -> client.cluster().groups().transferLeader("default", WAIT));
            assertNotEquals(before, picked.address(), cluster.logs());
        }
    }

    @Test
    void refusals() throws Exception {
        LocalCluster cluster = shared;

        try (RatchetClient client = clientOf(cluster, cluster.node(0))) {
            DataGroups groups = client.cluster().groups();
            NodeAddress learner = cluster.node(3).address();
            client.cluster().nodes().addReadOnly(learner);

            ServerException notVoter =
                    assertThrows(
                            ServerException.class, () -> groups.transferLeader("cluster", learner));
            assertEquals(ErrorCode.NOT_VOTER, notVoter.errorCode(), notVoter.getMessage());
            assertFalse(notVoter.isRetryable());

            ServerException stranger =
                    assertThrows(
                            ServerException.class,
                            () -> groups.transferLeader("cluster", NodeAddress.of("127.0.0.1", 1)));
            assertEquals(ErrorCode.NOT_MEMBER, stranger.errorCode(), stranger.getMessage());

            ServerException missing =
                    assertThrows(ServerException.class, () -> groups.transferLeader("no-such"));
            assertEquals(ErrorCode.NOT_FOUND, missing.errorCode(), missing.getMessage());
        }
    }
}
