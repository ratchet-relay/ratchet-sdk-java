package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.HealthReason;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.GroupListing;
import com.ratchetrelay.client.internal.protocol.HealthFrames;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@code cluster()} against fake servers: the values of the group list, lists that move while they
 * are read, the node list, cluster health and settings, the health of one node, and replies the SDK
 * refuses.
 */
@Timeout(30)
class ClusterTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);

    private static final NodeRow N1 =
            new NodeRow(
                    5, NodeRow.VOTING | NodeRow.SELF, NodeRow.STATE_OK, 7443, 0, 0, "n1.example");
    private static final NodeRow N2 =
            new NodeRow(
                    6,
                    NodeRow.VOTING | NodeRow.LEADER,
                    NodeRow.STATE_DEGRADED,
                    7444,
                    NodeRow.REASON_APPLY_STOPPED | 0x40,
                    1500,
                    "n2.example");
    private static final NodeRow N3 =
            new NodeRow(
                    7, NodeRow.READ_ONLY, NodeRow.STATE_UNKNOWN, 7445, 0, NodeRow.AGE_NONE, "::1");

    private static FakeServer server(FakeServer.Script script) throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), script);
    }

    private static RatchetClient.Builder builder(FakeServer server) {
        TlsConfig tls =
                TlsConfig.fromPem(
                        TestTls.file("client.pem"),
                        TestTls.file("client.key"),
                        TestTls.file("nodes-ca.pem"));
        return RatchetClient.builder().node(server.address().toString()).tls(tls);
    }

    private static RatchetClient client(FakeServer server) {
        return builder(server).build();
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    /** Reads a GROUP_LIST, checks its index, and returns its request id. */
    private static int expect(FakeServer.Peer p, long index) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(FrameType.GROUP_LIST), FrameType.name(f.type));
        assertEquals(index, GroupListing.decodeRequestIndex(f.body));
        return Protocol.requestId(f.body);
    }

    private static byte[] cluster(int id, long count) {
        return new GroupListing(
                        id,
                        count,
                        0,
                        40,
                        5,
                        0,
                        1 << 20,
                        GroupListing.CLUSTER | GroupListing.HOSTED,
                        "cluster",
                        "",
                        Collections.<String>emptyList(),
                        List.of(N1))
                .encode();
    }

    private static byte[] defaults(int id, long count) {
        return new GroupListing(
                        id,
                        count,
                        1,
                        40,
                        0,
                        3,
                        0,
                        GroupListing.DEFAULT,
                        "default",
                        "",
                        Collections.<String>emptyList(),
                        Collections.<NodeRow>emptyList())
                .encode();
    }

    private static byte[] g1(int id, long count, long index) {
        return new GroupListing(
                        id,
                        count,
                        index,
                        40,
                        6,
                        2,
                        64L << 20,
                        GroupListing.DEGRADED | GroupListing.HOSTED,
                        "g1",
                        "us-east",
                        List.of("ssd", "big"),
                        List.of(N1, N2, N3))
                .encode();
    }

    @Test
    void listReadsEachGroup() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                            p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 3));
                            p.send(FrameType.GROUP_INFO, g1(expect(p, 2), 3, 2));
                        });
                RatchetClient client = client(server)) {
            List<DataGroupInfo> groups = client.cluster().groups().list();
            assertEquals(3, groups.size());
            assertThrows(UnsupportedOperationException.class, () -> groups.remove(0));

            DataGroupInfo c = groups.get(0);
            assertEquals("cluster", c.name());
            assertTrue(c.isClusterGroup());
            assertFalse(c.isDefaultGroup());
            assertTrue(c.isHostedByAnsweringNode());
            assertFalse(c.isDegraded());
            assertEquals(0L, c.topicCount());
            assertEquals(1L << 20, c.txlogBytes());
            assertEquals(NodeAddress.of("n1.example", 7443), c.leader().orElseThrow().address());

            DataGroupInfo d = groups.get(1);
            assertEquals("default", d.name());
            assertTrue(d.isDefaultGroup());
            assertFalse(d.isClusterGroup());
            assertFalse(d.isHostedByAnsweringNode());
            assertEquals(Optional.empty(), d.leader());
            assertTrue(d.members().isEmpty());
            assertTrue(d.voters().isEmpty());
            assertTrue(d.learners().isEmpty());
            assertEquals(3L, d.topicCount());
            assertEquals(0L, d.txlogBytes());
            assertEquals(Optional.empty(), d.zoneFilter());
            assertTrue(d.tagFilters().isEmpty());

            DataGroupInfo g = groups.get(2);
            assertEquals("g1", g.name());
            assertTrue(g.isDegraded());
            assertTrue(g.isHostedByAnsweringNode());
            assertEquals(2L, g.topicCount());
            assertEquals(64L << 20, g.txlogBytes());
            assertEquals(Optional.of("us-east"), g.zoneFilter());
            assertEquals(List.of("ssd", "big"), g.tagFilters());
            assertEquals(3, g.members().size());
            assertEquals(2, g.voters().size());
            assertEquals(1, g.learners().size());

            NodeInfo leader = g.leader().orElseThrow();
            assertEquals(6, leader.id());
            assertEquals(g.members().get(1), leader);
            assertEquals(NodeAddress.of("n2.example", 7444), leader.address());
            assertTrue(leader.isVoting());
            assertFalse(leader.isAnsweringNode());
            assertEquals(HealthState.DEGRADED, leader.health().state());
            assertEquals(EnumSet.of(HealthReason.APPLY_STOPPED), leader.health().reasons());
            assertEquals(0x40L, leader.health().unknownReasonBits());
            assertEquals(Optional.of(Duration.ofMillis(1500)), leader.healthReportAge());

            NodeInfo self = g.voters().get(0);
            assertEquals(5, self.id());
            assertTrue(self.isAnsweringNode());
            assertEquals(HealthState.OK, self.health().state());
            assertTrue(self.health().reasons().isEmpty());
            assertEquals(Optional.of(Duration.ZERO), self.healthReportAge());

            NodeInfo learner = g.learners().get(0);
            assertEquals(7, learner.id());
            assertFalse(learner.isVoting());
            assertTrue(learner.isReadOnly());
            assertEquals(NodeAddress.of("::1", 7445), learner.address());
            assertEquals(HealthState.UNKNOWN, learner.health().state());
            assertEquals(Optional.empty(), learner.healthReportAge());

            // Values: the same group read twice is equal; another is not.
            assertEquals(g, g);
            assertEquals(g.members().get(0), c.members().get(0));
            assertNotEquals(c, g);
            assertTrue(g.toString().contains("g1"));
        }
    }

    @Test
    void aListThatMovesIsReadAgain() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            // Pass 1: three groups, then four: a group came in between.
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                            p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 4));
                            // Pass 2: steady.
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                            p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 3));
                            p.send(FrameType.GROUP_INFO, g1(expect(p, 2), 3, 2));
                        });
                RatchetClient client = client(server)) {
            assertEquals(3, client.cluster().groups().list().size());
        }
    }

    @Test
    void aListThatKeepsMovingGivesUp() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);

                            for (int pass = 0; pass < 5; pass++) {
                                p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 2));
                                p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 3));
                            }
                        });
                RatchetClient client = client(server)) {
            ListChangedException e =
                    assertThrows(
                            ListChangedException.class, () -> client.cluster().groups().list());
            assertTrue(e.isRetryable());
        }
    }

    @Test
    void aLeaderThatIsNotAMemberIsUnknown() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.GROUP_INFO,
                                    new GroupListing(
                                                    expect(p, 0),
                                                    2,
                                                    0,
                                                    1,
                                                    99,
                                                    0,
                                                    0,
                                                    GroupListing.CLUSTER | GroupListing.HOSTED,
                                                    "cluster",
                                                    "",
                                                    Collections.<String>emptyList(),
                                                    List.of(N1))
                                            .encode());
                            p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 2));
                        });
                RatchetClient client = client(server)) {
            DataGroupInfo c = client.cluster().groups().list().get(0);
            assertEquals(Optional.empty(), c.leader());
            assertEquals(1, c.members().size());
        }
    }

    @Test
    void membersThatReportedAGroupNotOpenAreListed() throws Exception {
        NodeRow closed =
                new NodeRow(
                        6,
                        NodeRow.VOTING | NodeRow.GROUP_NOT_OPEN,
                        NodeRow.STATE_DEGRADED,
                        7444,
                        NodeRow.REASON_GROUP_NOT_OPEN | 0x40,
                        1500,
                        "n2.example");
        // The same node in a group it has open: the reason stays, the row flag is not set.
        NodeRow open =
                new NodeRow(
                        6,
                        NodeRow.VOTING,
                        NodeRow.STATE_DEGRADED,
                        7444,
                        NodeRow.REASON_GROUP_NOT_OPEN | 0x40,
                        1500,
                        "n2.example");

        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.GROUP_INFO,
                                    new GroupListing(
                                                    expect(p, 0),
                                                    3,
                                                    0,
                                                    1,
                                                    5,
                                                    0,
                                                    0,
                                                    GroupListing.CLUSTER | GroupListing.HOSTED,
                                                    "cluster",
                                                    "",
                                                    Collections.<String>emptyList(),
                                                    List.of(N1, open))
                                            .encode());
                            p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 3));
                            p.send(
                                    FrameType.GROUP_INFO,
                                    new GroupListing(
                                                    expect(p, 2),
                                                    3,
                                                    2,
                                                    1,
                                                    5,
                                                    0,
                                                    0,
                                                    GroupListing.DEGRADED | GroupListing.HOSTED,
                                                    "g1",
                                                    "",
                                                    Collections.<String>emptyList(),
                                                    List.of(N1, closed, N3))
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            List<DataGroupInfo> groups = client.cluster().groups().list();
            DataGroupInfo c = groups.get(0);
            DataGroupInfo g = groups.get(2);

            assertTrue(c.membersNotOpen().isEmpty());
            assertTrue(groups.get(1).membersNotOpen().isEmpty());
            assertEquals(List.of(g.members().get(1)), g.membersNotOpen());
            assertTrue(g.isDegraded());
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> g.membersNotOpen().add(g.members().get(0)));
            assertTrue(g.toString().contains("membersNotOpen=[n2.example:7444]"), g.toString());

            // The reason is on the node in every group; only the list names the group.
            NodeHealth health = g.membersNotOpen().get(0).health();
            assertEquals(EnumSet.of(HealthReason.GROUP_NOT_OPEN), health.reasons());
            assertEquals(0x40L, health.unknownReasonBits());
            assertEquals(health, c.members().get(1).health());
        }
    }

    @Test
    void deniedIsTheServerRefusal() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.ERROR,
                                    new ErrorFrame(
                                                    expect(p, 0),
                                                    WireErrorCodes.toWire(ErrorCode.DENIED))
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            ServerException e =
                    assertThrows(ServerException.class, () -> client.cluster().groups().list());
            assertEquals(ErrorCode.DENIED, e.errorCode());
        }
    }

    @Test
    void aCountBelowTwoIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 1));
                        });
                RatchetClient client = client(server)) {
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> client.cluster().groups().list());
            assertTrue(e.getMessage().contains("group count of 1"), e.getMessage());
        }
    }

    @Test
    void aCountAboveTheLimitIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 258));
                        });
                RatchetClient client = client(server)) {
            assertThrows(ConnectionException.class, () -> client.cluster().groups().list());
        }
    }

    @Test
    void anotherIndexIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                            p.send(FrameType.GROUP_INFO, g1(expect(p, 1), 3, 2));
                        });
                RatchetClient client = client(server)) {
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> client.cluster().groups().list());
            assertTrue(e.getMessage().contains("index 1 with index 2"), e.getMessage());
        }
    }

    @Test
    void aGroupWithNoNameIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 2));
                            // An index past the end while the count says it is in range.
                            p.send(
                                    FrameType.GROUP_INFO,
                                    new GroupListing(
                                                    expect(p, 1),
                                                    2,
                                                    1,
                                                    1,
                                                    0,
                                                    0,
                                                    0,
                                                    0,
                                                    "",
                                                    "",
                                                    Collections.<String>emptyList(),
                                                    Collections.<NodeRow>emptyList())
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            assertThrows(ConnectionException.class, () -> client.cluster().groups().list());
        }
    }

    @Test
    void aMemberWithPortZeroIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.GROUP_INFO,
                                    new GroupListing(
                                                    expect(p, 0),
                                                    2,
                                                    0,
                                                    1,
                                                    0,
                                                    0,
                                                    0,
                                                    GroupListing.CLUSTER,
                                                    "cluster",
                                                    "",
                                                    Collections.<String>emptyList(),
                                                    List.of(
                                                            new NodeRow(
                                                                    5,
                                                                    NodeRow.VOTING,
                                                                    NodeRow.STATE_OK,
                                                                    0,
                                                                    0,
                                                                    0,
                                                                    "n1")))
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> client.cluster().groups().list());
            assertTrue(e.getMessage().contains("port must be 1 to 65535"), e.getMessage());
        }
    }

    private static final SettingsBlock SETTINGS = new SettingsBlock(1048577, 1024, 5, 256);

    /** Reads a request of the given type and returns its request id. */
    private static int expectType(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return Protocol.requestId(f.body);
    }

    private static byte[] nodes(int id, NodeRow... rows) {
        return new NodeListing(id, SETTINGS, List.of(rows)).encode();
    }

    private static NodeRow row(int id, int state) {
        return new NodeRow(
                id,
                NodeRow.VOTING,
                state,
                7000 + id,
                0,
                state == NodeRow.STATE_UNKNOWN ? NodeRow.AGE_NONE : 10,
                "n" + id + ".example");
    }

    @Test
    void listNodesReadsEveryRowInServerOrder() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(expectType(p, FrameType.NODE_LIST), N2, N1, N3));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(expectType(p, FrameType.NODE_LIST), N1));
                        });
                RatchetClient client = client(server)) {
            List<NodeInfo> nodes = client.cluster().nodes().list();
            assertEquals(3, nodes.size());
            assertThrows(UnsupportedOperationException.class, () -> nodes.remove(0));

            NodeInfo b = nodes.get(0);
            assertEquals(6, b.id());
            assertEquals(NodeAddress.of("n2.example", 7444), b.address());
            assertTrue(b.isVoting());
            assertFalse(b.isAnsweringNode());
            assertFalse(b.isReadOnly());
            assertEquals(HealthState.DEGRADED, b.health().state());
            assertEquals(EnumSet.of(HealthReason.APPLY_STOPPED), b.health().reasons());
            assertEquals(0x40L, b.health().unknownReasonBits());
            assertEquals(Optional.of(Duration.ofMillis(1500)), b.healthReportAge());

            NodeInfo a = nodes.get(1);
            assertEquals(5, a.id());
            assertTrue(a.isAnsweringNode());
            assertEquals(HealthState.OK, a.health().state());
            assertEquals(Optional.of(Duration.ZERO), a.healthReportAge());

            NodeInfo c = nodes.get(2);
            assertEquals(NodeAddress.of("::1", 7445), c.address());
            assertFalse(c.isVoting());
            assertTrue(c.isReadOnly());
            assertEquals(HealthState.UNKNOWN, c.health().state());
            assertEquals(Optional.empty(), c.healthReportAge());

            assertEquals(List.of(a), client.cluster().nodes().list());
        }
    }

    @Test
    void healthTakesTheWorstState() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(
                                            expectType(p, FrameType.NODE_LIST),
                                            row(1, NodeRow.STATE_OK),
                                            row(2, NodeRow.STATE_OK)));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(
                                            expectType(p, FrameType.NODE_LIST),
                                            row(1, NodeRow.STATE_OK),
                                            row(2, NodeRow.STATE_DEGRADED)));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(
                                            expectType(p, FrameType.NODE_LIST),
                                            row(1, NodeRow.STATE_UNKNOWN),
                                            row(2, NodeRow.STATE_DEGRADED),
                                            row(3, NodeRow.STATE_OK)));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(
                                            expectType(p, FrameType.NODE_LIST),
                                            row(1, NodeRow.STATE_DEGRADED),
                                            row(2, NodeRow.STATE_UNHEALTHY),
                                            row(3, NodeRow.STATE_UNKNOWN)));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(expectType(p, FrameType.NODE_LIST)));
                        });
                RatchetClient client = client(server)) {
            ClusterHealth ok = client.cluster().health();
            assertEquals(HealthState.OK, ok.worstState());
            assertEquals(2, ok.nodes().size());
            assertThrows(UnsupportedOperationException.class, () -> ok.nodes().clear());
            assertEquals(HealthState.DEGRADED, client.cluster().health().worstState());
            // No report is worse than a known problem.
            ClusterHealth unknown = client.cluster().health();
            assertEquals(HealthState.UNKNOWN, unknown.worstState());
            assertEquals(3, unknown.nodes().get(2).id());
            assertEquals(HealthState.UNHEALTHY, client.cluster().health().worstState());
            ClusterHealth none = client.cluster().health();
            assertEquals(HealthState.UNKNOWN, none.worstState());
            assertTrue(none.nodes().isEmpty());
        }
    }

    @Test
    void settingsComeFromTheNodeList() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(expectType(p, FrameType.NODE_LIST), N1));
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(expectType(p, FrameType.NODE_LIST)));
                        });
                RatchetClient client = client(server)) {
            ClusterSettings s = client.cluster().settings().get();
            assertEquals(1048577L, s.maxFrameBytes());
            assertEquals(1024, s.maxInflightAppends());
            assertEquals(5, s.minVoters());
            assertEquals(256, s.maxGroups());
            assertEquals(s, client.cluster().settings().get());
            assertNotEquals(ClusterSettings.defaults(), s);
        }
    }

    @Test
    void defaultSettingsAreTheServerDefaults() {
        ClusterSettings d = ClusterSettings.defaults();
        assertEquals(262144L, d.maxFrameBytes());
        assertEquals(4, d.maxInflightAppends());
        assertEquals(3, d.minVoters());
        assertEquals(16, d.maxGroups());
    }

    @Test
    void deniedNodeListIsTheServerRefusal() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.ERROR,
                                    new ErrorFrame(
                                                    expectType(p, FrameType.NODE_LIST),
                                                    WireErrorCodes.toWire(ErrorCode.DENIED))
                                            .encode());
                        });
                RatchetClient client = client(server)) {
            ServerException e =
                    assertThrows(ServerException.class, () -> client.cluster().health());
            assertEquals(ErrorCode.DENIED, e.errorCode());
        }
    }

    @Test
    void aNodeWithPortZeroIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.NODE_LIST_OK,
                                    nodes(
                                            expectType(p, FrameType.NODE_LIST),
                                            new NodeRow(
                                                    5,
                                                    NodeRow.VOTING,
                                                    NodeRow.STATE_OK,
                                                    0,
                                                    0,
                                                    0,
                                                    "n1")));
                        });
                RatchetClient client = client(server)) {
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> client.cluster().nodes().list());
            assertTrue(e.getMessage().contains("port must be 1 to 65535"), e.getMessage());
        }
    }

    /** Runs {@code check} with a client on {@code primary} that maps n2.example:7444 to {@code node}. */
    private interface Check {
        void run(RatchetClient client) throws Exception;
    }

    private static void withNode(FakeServer.Script node, Check check) throws Exception {
        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer other = server(node);
                FakeServer primary =
                        server(p -> {
                            hello(p);
                            // Nothing comes here: HEALTH goes to the node it names.
                            primaryDone.await();
                        });
                RatchetClient client =
                        builder(primary)
                                .addressResolver(a ->
                                        a.equals(NodeAddress.of("n2.example", 7444))
                                                ? other.address()
                                                : a)
                                .build()) {
            try {
                check.run(client);
                other.done.get(5, TimeUnit.SECONDS);
            } finally {
                primaryDone.countDown();
            }
        }
    }

    @Test
    void aGroupListOfANodeAsksThatNodeThroughTheResolver() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    // Pass 1: the count moves. Pass 2 is asked of the same node.
                    p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                    p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 2));
                    p.send(FrameType.GROUP_INFO, cluster(expect(p, 0), 3));
                    p.send(FrameType.GROUP_INFO, defaults(expect(p, 1), 3));
                    p.send(FrameType.GROUP_INFO, g1(expect(p, 2), 3, 2));
                },
                client -> {
                    List<DataGroupInfo> groups =
                            client.cluster().groups().list(NodeAddress.of("n2.example", 7444));
                    assertEquals(3, groups.size());
                    assertEquals("g1", groups.get(2).name());
                    assertTrue(groups.get(2).isHostedByAnsweringNode());
                    assertFalse(groups.get(1).isHostedByAnsweringNode());
                    assertThrows(
                            NullPointerException.class, () -> client.cluster().groups().list(null));
                });
    }

    @Test
    void aBusyGroupListOfANodeIsNotAskedOfAnotherNode() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.ERROR,
                            new ErrorFrame(expect(p, 0), WireErrorCodes.toWire(ErrorCode.BUSY))
                                    .encode());
                },
                client -> {
                    ServerException e =
                            assertThrows(
                                    ServerException.class,
                                    () ->
                                            client.cluster()
                                                    .groups()
                                                    .list(NodeAddress.of("n2.example", 7444)));
                    assertEquals(ErrorCode.BUSY, e.errorCode());
                    assertTrue(e.isRetryable());
                });
    }

    @Test
    void aRedirectedGroupListOfANodeIsAProtocolError() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.REDIRECT,
                            new Redirect(expect(p, 0), 0, 7445, "n3.example").encode());
                },
                client -> {
                    ConnectionException e =
                            assertThrows(
                                    ConnectionException.class,
                                    () ->
                                            client.cluster()
                                                    .groups()
                                                    .list(NodeAddress.of("n2.example", 7444)));
                    assertTrue(e.getMessage().contains("redirected"), e.getMessage());
                });
    }

    @Test
    void healthOfANodeAsksThatNodeThroughTheResolver() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.HEALTH_OK,
                            new HealthFrames(
                                            expectType(p, FrameType.HEALTH),
                                            NodeRow.STATE_UNHEALTHY,
                                            NodeRow.REASON_EXTENSION_MISSING
                                                    | NodeRow.REASON_GROUP_NOT_OPEN
                                                    | NodeRow.REASON_CLUSTER_HELD_OUT
                                                    | NodeRow.REASON_LOG_FULL
                                                    | 0x100)
                                    .encode());
                    p.send(
                            FrameType.HEALTH_OK,
                            new HealthFrames(expectType(p, FrameType.HEALTH), NodeRow.STATE_OK, 0)
                                    .encode());
                },
                client -> {
                    NodeHealth h =
                            client.cluster().nodes().health(NodeAddress.of("n2.example", 7444));
                    assertEquals(HealthState.UNHEALTHY, h.state());
                    assertEquals(
                            EnumSet.of(
                                    HealthReason.EXTENSION_MISSING,
                                    HealthReason.GROUP_NOT_OPEN,
                                    HealthReason.CLUSTER_HELD_OUT,
                                    HealthReason.LOG_FULL),
                            h.reasons());
                    assertEquals(0x100L, h.unknownReasonBits());
                    NodeHealth ok =
                            client.cluster().nodes().health(NodeAddress.of("n2.example", 7444));
                    assertEquals(HealthState.OK, ok.state());
                    assertTrue(ok.reasons().isEmpty());
                });
    }

    @Test
    void aBusyNodeThrowsARetryableServerException() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.ERROR,
                            new ErrorFrame(
                                            expectType(p, FrameType.HEALTH),
                                            WireErrorCodes.toWire(ErrorCode.BUSY))
                                    .encode());
                },
                client -> {
                    ServerException e =
                            assertThrows(
                                    ServerException.class,
                                    () ->
                                            client.cluster()
                                                    .nodes()
                                                    .health(NodeAddress.of("n2.example", 7444)));
                    assertEquals(ErrorCode.BUSY, e.errorCode());
                    assertTrue(e.isRetryable());
                });
    }

    @Test
    void aRedirectedHealthIsAProtocolError() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.REDIRECT,
                            new Redirect(expectType(p, FrameType.HEALTH), 0, 7445, "n3.example")
                                    .encode());
                },
                client -> {
                    ConnectionException e =
                            assertThrows(
                                    ConnectionException.class,
                                    () ->
                                            client.cluster()
                                                    .nodes()
                                                    .health(NodeAddress.of("n2.example", 7444)));
                    assertTrue(e.getMessage().contains("redirected"), e.getMessage());
                });
    }

    @Test
    void anUnreachableNodeIsAConnectionException() throws Exception {
        int port;

        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }

        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer primary =
                        server(p -> {
                            hello(p);
                            primaryDone.await();
                        });
                RatchetClient client =
                        builder(primary).connectTimeout(Duration.ofSeconds(2)).build()) {
            try {
                ConnectionException e =
                        assertThrows(
                                ConnectionException.class,
                                () ->
                                        client.cluster()
                                                .nodes()
                                                .health(NodeAddress.of("127.0.0.1", port)));
                assertTrue(e.isRetryable());
            } finally {
                primaryDone.countDown();
            }
        }
    }
}
