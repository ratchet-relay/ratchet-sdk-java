package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.cluster.SettingResult;
import com.ratchetrelay.client.cluster.WaitFor;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.NodeHoldsMemberListException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FoundFrames;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.MemberFrames;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SettingFrames;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Membership changes and setting changes against fake nodes: the frames each node gets, the waits
 * on the node list, and each way a change can fail. The client's only seed plays the leader; a
 * second fake server plays the node to add.
 */
@Timeout(30)
class MembershipTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);
    private static final SettingsBlock SETTINGS = new SettingsBlock(1048577, 1024, 2, 256);
    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final NodeRow N1 =
            new NodeRow(
                    1,
                    NodeRow.VOTING | NodeRow.SELF | NodeRow.LEADER,
                    NodeRow.STATE_OK,
                    7001,
                    0,
                    0,
                    "n1.example");
    private static final NodeRow N2 =
            new NodeRow(2, NodeRow.VOTING, NodeRow.STATE_OK, 7002, 0, 10, "n2.example");
    private static final NodeRow N3 =
            new NodeRow(3, NodeRow.READ_ONLY, NodeRow.STATE_OK, 7003, 0, 10, "n3.example");

    private static FakeServer fake(FakeServer.Script script) throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), script);
    }

    private static RatchetClient client(FakeServer leader) {
        TlsConfig tls =
                TlsConfig.fromPem(
                        TestTls.file("client.pem"),
                        TestTls.file("client.key"),
                        TestTls.file("nodes-ca.pem"));
        return RatchetClient.builder()
                .node(leader.address().toString())
                .tls(tls)
                .requestTimeout(Duration.ofSeconds(5))
                .build();
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    private static FakeServer.Peer.Frame expect(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return f;
    }

    private static void list(FakeServer.Peer p, SettingsBlock settings, NodeRow... rows)
            throws IOException {
        FakeServer.Peer.Frame f = expect(p, FrameType.NODE_LIST);
        p.send(
                FrameType.NODE_LIST_OK,
                new NodeListing(Protocol.requestId(f.body), settings, List.of(rows)).encode());
    }

    private static void list(FakeServer.Peer p, NodeRow... rows) throws IOException {
        list(p, SETTINGS, rows);
    }

    private static void refuse(FakeServer.Peer p, FakeServer.Peer.Frame request, ErrorCode code)
            throws IOException {
        p.send(
                FrameType.ERROR,
                new ErrorFrame(Protocol.requestId(request.body), WireErrorCodes.toWire(code))
                        .encode());
    }

    /** Reads a membership request of the given type and answers MEMBER_OK with node id 9. */
    private static MemberFrames.Request member(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = expect(p, type);
        p.send(FrameType.MEMBER_OK, MemberFrames.encodeOk(Protocol.requestId(f.body), 9));
        return MemberFrames.decodeRequest(type, f.body);
    }

    /** The row of a node at an address. */
    private static NodeRow row(NodeAddress a, int flags) {
        return new NodeRow(9, flags, NodeRow.STATE_OK, a.port(), 0, 10, a.host());
    }

    private static NodeAddress unused() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return NodeAddress.of("127.0.0.1", s.getLocalPort());
        }
    }

    /** What the node to add saw. */
    private static final class Joiner {
        final List<FoundFrames.Prepared> prepared = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> prepareDigests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> commitDigests = Collections.synchronizedList(new ArrayList<>());
    }

    /** A forming node: takes the list. */
    private static FakeServer.Script forming(Joiner seen) {
        return p -> {
            hello(p);
            FakeServer.Peer.Frame prepare = expect(p, FrameType.FOUND_PREPARE);
            seen.prepared.add(FoundFrames.decodePrepare(prepare.body));
            seen.prepareDigests.add(FoundFrames.digest(prepare.body));
            p.send(FrameType.FOUND_OK, FoundFrames.encodeOk(Protocol.requestId(prepare.body)));
            FakeServer.Peer.Frame commit = expect(p, FrameType.FOUND_COMMIT);
            seen.commitDigests.add(FoundFrames.decodeCommitDigest(commit.body));
            p.send(FrameType.FOUND_OK, FoundFrames.encodeOk(Protocol.requestId(commit.body)));
        };
    }

    // ---- add ----
    @Test
    void addGivesTheNodeTheMemberListThenAddsItAndWaits() throws Exception {
        Joiner seen = new Joiner();

        try (FakeServer joiner = fake(forming(seen))) {
            NodeAddress n = joiner.address();
            List<MemberFrames.Request> adds = Collections.synchronizedList(new ArrayList<>());

            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N3, N1, N2);
                                adds.add(member(p, FrameType.MEMBER_ADD));
                                list(p, N1, N2, N3);
                                list(p, N1, N2, N3, row(n, 0));
                                // The node this client reads from: the same node here.
                                list(p, N1, N2, N3, row(n, 0));
                            });
                    RatchetClient client = client(leader)) {
                NodeInfo added = client.cluster().nodes().add(n);

                assertEquals(n, added.address());
                assertEquals(9, added.id());
                assertFalse(added.isVoting());
                leader.done.get(5, TimeUnit.SECONDS);
                joiner.done.get(5, TimeUnit.SECONDS);
            }

            // Voters first, then the other members, then the new node, with the settings in use.
            FoundFrames.Prepared prepared = seen.prepared.get(0);
            assertEquals(2, prepared.voters());
            List<String> order = new ArrayList<>();

            for (FoundFrames.Node node : prepared.nodes()) {
                order.add(node.host() + ":" + node.port());
            }

            assertEquals(
                    List.of("n1.example:7001", "n2.example:7002", "n3.example:7003", n.toString()),
                    order);
            assertEquals(SETTINGS.minVoters(), prepared.settings().minVoters());
            assertEquals(SETTINGS.maxFrameBytes(), prepared.settings().maxFrameBytes());
            assertEquals(seen.prepareDigests.get(0), seen.commitDigests.get(0));
            assertEquals(n.host(), adds.get(0).host());
            assertEquals(n.port(), adds.get(0).port());
            assertFalse(adds.get(0).readOnly());
        }
    }

    @Test
    void addForAVoterWaitsUntilItVotes() throws Exception {
        try (FakeServer joiner = fake(forming(new Joiner()))) {
            NodeAddress n = joiner.address();

            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                                member(p, FrameType.MEMBER_ADD);
                                list(p, N1, N2, row(n, 0));
                                list(p, N1, N2, row(n, 0));
                                list(p, N1, N2, row(n, NodeRow.VOTING));
                                list(p, N1, N2, row(n, NodeRow.VOTING));
                            });
                    RatchetClient client = client(leader)) {
                assertTrue(client.cluster().nodes().add(n, WaitFor.VOTER).isVoting());
                leader.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @ClientProtocol1
    void addReadOnlySendsTheFlag() throws Exception {
        try (FakeServer joiner = fake(forming(new Joiner()))) {
            NodeAddress n = joiner.address();
            List<MemberFrames.Request> adds = Collections.synchronizedList(new ArrayList<>());

            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                                adds.add(member(p, FrameType.MEMBER_ADD));
                                list(p, N1, N2, row(n, NodeRow.READ_ONLY));
                                list(p, N1, N2, row(n, NodeRow.READ_ONLY));
                            });
                    RatchetClient client = client(leader)) {
                assertTrue(client.cluster().nodes().addReadOnly(n, WAIT).isReadOnly());
                leader.done.get(5, TimeUnit.SECONDS);
            }

            assertTrue(adds.get(0).readOnly());
        }
    }

    /** A node the cluster lists: answers NODE_LIST, or refuses it with a code. */
    private static FakeServer.Script listed(ErrorCode refusal) {
        return p -> {
            hello(p);

            if (refusal == null) {
                list(p, N1, N2);
            } else {
                refuse(p, expect(p, FrameType.NODE_LIST), refusal);
            }
        };
    }

    /** The leader: lists the node, then refuses MEMBER_ADD with MEMBER_EXISTS. */
    private static FakeServer.Script listsThenExists(NodeAddress n) {
        return p -> {
            hello(p);
            list(p, N1, N2, row(n, NodeRow.VOTING));
            refuse(p, expect(p, FrameType.MEMBER_ADD), ErrorCode.MEMBER_EXISTS);
        };
    }

    @Test
    void aListedMemberGetsNoMemberListAndTheLeaderSaysItExists() throws Exception {
        try (FakeServer node = fake(listed(null))) {
            NodeAddress n = node.address();

            try (FakeServer leader = fake(listsThenExists(n));
                    RatchetClient client = client(leader)) {
                ServerException e =
                        assertThrows(ServerException.class, () -> client.cluster().nodes().add(n));
                assertEquals(ErrorCode.MEMBER_EXISTS, e.errorCode());
                node.done.get(5, TimeUnit.SECONDS);
                leader.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @ClientProtocol1
    void aListedNodeThatAnswersFoundedGoesOnToTheLeader() throws Exception {
        assertTrue(new ServerException(ErrorCode.FOUNDED, 42, "restarting").isRetryable());

        try (FakeServer node = fake(listed(ErrorCode.FOUNDED))) {
            NodeAddress n = node.address();

            try (FakeServer leader = fake(listsThenExists(n));
                    RatchetClient client = client(leader)) {
                ServerException e =
                        assertThrows(ServerException.class, () -> client.cluster().nodes().add(n));
                assertEquals(ErrorCode.MEMBER_EXISTS, e.errorCode());
                node.done.get(5, TimeUnit.SECONDS);
                leader.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @ClientProtocol1
    void aListedNodeThatIsFormingIsRefusedWithBusyAndNothingChanges() throws Exception {
        try (FakeServer node = fake(listed(ErrorCode.FORMING))) {
            NodeAddress n = node.address();

            // The removal of n has not applied yet: the leader still lists it. No MEMBER_ADD.
            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2, row(n, NodeRow.VOTING));
                            });
                    RatchetClient client = client(leader)) {
                ServerException e =
                        assertThrows(ServerException.class, () -> client.cluster().nodes().add(n));
                assertEquals(ErrorCode.BUSY, e.errorCode());
                assertEquals(6, e.rawCode());
                assertTrue(e.isRetryable());
                assertTrue(e.getMessage().contains("still lists"), e.getMessage());
                node.done.get(5, TimeUnit.SECONDS);
                leader.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aListedNodeThatCannotBeReachedFailsTheAdd() throws Exception {
        NodeAddress n = unused();

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            list(p, N1, N2, row(n, NodeRow.VOTING));
                        });
                RatchetClient client = client(leader)) {
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> client.cluster().nodes().add(n));
            assertTrue(e.isRetryable(), e.toString());
            leader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aClusterOfOneVoterCannotGrow() throws Exception {
        NodeAddress n = unused();

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            list(p, N1, N3);
                        });
                RatchetClient client = client(leader)) {
            IllegalStateException e =
                    assertThrows(
                            IllegalStateException.class, () -> client.cluster().nodes().add(n));
            assertTrue(e.getMessage().contains("1 voter,"), e.getMessage());
            assertTrue(e.getMessage().contains("nothing was sent"), e.getMessage());
            leader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aClusterOfSixteenMembersCannotGrow() throws Exception {
        NodeAddress n = unused();
        NodeRow[] rows = new NodeRow[16];

        for (int i = 0; i < rows.length; i++) {
            rows[i] =
                    new NodeRow(
                            i + 1,
                            i < 3 ? NodeRow.VOTING : 0,
                            NodeRow.STATE_OK,
                            7001 + i,
                            0,
                            10,
                            "n.example");
        }

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            list(p, rows);
                        });
                RatchetClient client = client(leader)) {
            IllegalStateException e =
                    assertThrows(
                            IllegalStateException.class, () -> client.cluster().nodes().add(n));
            assertTrue(e.getMessage().contains("16 members"), e.getMessage());
            leader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aNodeThatIsNotFormingIsRefusedAndNothingChanges() throws Exception {
        // It saved a list: from a failed add, a removal or another cluster. Only a wipe makes it
        // formable.
        try (FakeServer joiner =
                fake(p -> {
                    hello(p);
                    refuse(p, expect(p, FrameType.FOUND_PREPARE), ErrorCode.NOT_FORMING);
                    assertThrows(IOException.class, p::read);
                })) {
            NodeAddress n = joiner.address();

            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                                assertThrows(IOException.class, p::read);
                            });
                    RatchetClient client = client(leader)) {
                NodeHoldsMemberListException e =
                        assertThrows(
                                NodeHoldsMemberListException.class,
                                () -> client.cluster().nodes().add(n));
                assertEquals(n, e.node());
                assertFalse(e.isRetryable());
                assertTrue(e.getMessage().contains("wipe its data folder"), e.getMessage());
                ServerException cause = assertInstanceOf(ServerException.class, e.getCause());
                assertEquals(ErrorCode.NOT_FORMING, cause.errorCode());
            }

            joiner.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRefusedMemberListAddsNothing() throws Exception {
        try (FakeServer joiner =
                fake(p -> {
                    hello(p);
                    refuse(p, expect(p, FrameType.FOUND_PREPARE), ErrorCode.DENIED);
                })) {
            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                            });
                    RatchetClient client = client(leader)) {
                ServerException e =
                        assertThrows(
                                ServerException.class,
                                () -> client.cluster().nodes().add(joiner.address()));
                assertEquals(ErrorCode.DENIED, e.errorCode());
                leader.done.get(5, TimeUnit.SECONDS);
                joiner.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void theWaitReadsTheAcceptingLeaderThenTheNodeThisClientReadsFrom() throws Exception {
        try (FakeServer joiner = fake(forming(new Joiner()))) {
            NodeAddress n = joiner.address();

            try (FakeServer realLeader =
                            fake(p -> {
                                hello(p);
                                member(p, FrameType.MEMBER_ADD);
                                list(p, N1, N2, row(n, 0));
                                list(p, N1, N2, row(n, 0));
                            });
                    FakeServer follower =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                                FakeServer.Peer.Frame add = expect(p, FrameType.MEMBER_ADD);
                                p.send(
                                        FrameType.REDIRECT,
                                        new Redirect(
                                                        Protocol.requestId(add.body),
                                                        3,
                                                        realLeader.address().port(),
                                                        realLeader.address().host())
                                                .encode());
                                // A follower lags behind the leader for a round.
                                list(p, N1, N2);
                                list(p, N1, N2, row(n, 0));
                            });
                    RatchetClient client = client(follower)) {
                assertEquals(n, client.cluster().nodes().add(n).address());
                realLeader.done.get(5, TimeUnit.SECONDS);
                follower.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aWaitThatTimesOutSaysTheChangeIsPending() throws Exception {
        try (FakeServer joiner = fake(forming(new Joiner()))) {
            NodeAddress n = joiner.address();

            try (FakeServer leader =
                            fake(p -> {
                                hello(p);
                                list(p, N1, N2);
                                member(p, FrameType.MEMBER_ADD);

                                try {
                                    for (; ; ) {
                                        list(p, N1, N2);
                                    }
                                } catch (IOException closed) {
                                    // The client closed the connection.
                                }
                            });
                    RatchetClient client = client(leader)) {
                ChangePendingException e =
                        assertThrows(
                                ChangePendingException.class,
                                () ->
                                        client.cluster()
                                                .nodes()
                                                .add(n, WaitFor.MEMBER, Duration.ofMillis(300)));
                assertTrue(
                        e.getMessage().contains("the leader does not list " + n), e.getMessage());
                assertTrue(e.getMessage().contains("may still finish"), e.getMessage());
            }
        }
    }

    @Test
    void badArgumentsSendNothing() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            // Nothing more is sent: the read ends when the client closes.
                            assertThrows(IOException.class, p::read);
                        });
                RatchetClient client = client(leader)) {
            NodeAddress bad = NodeAddress.of("h*st", 7443);
            NodeAddress good = NodeAddress.of("n9.example", 7443);
            assertThrows(IllegalArgumentException.class, () -> client.cluster().nodes().add(bad));
            assertThrows(
                    IllegalArgumentException.class, () -> client.cluster().nodes().promote(bad));
            assertThrows(
                    IllegalArgumentException.class, () -> client.cluster().nodes().remove(bad));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().nodes().add(good, WaitFor.MEMBER, Duration.ZERO));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().nodes().remove(good, Duration.ofSeconds(-1)));
            assertThrows(
                    NullPointerException.class, () -> client.cluster().nodes().add(good, null));
            assertThrows(NullPointerException.class, () -> client.cluster().nodes().promote(null));
            assertThrows(
                    NullPointerException.class,
                    () -> client.cluster().nodes().addReadOnly(good, null));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMinVoters(1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMinVoters(6));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMaxFrameBytes(65535));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMaxInflightAppends(1025));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMaxGroups(0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().settings().setMaxGroups(8, Duration.ZERO));
        }
    }

    // ---- promote and remove ----
    @Test
    void promoteWaitsUntilTheNodeVotes() throws Exception {
        NodeAddress n = NodeAddress.of("n3.example", 7003);
        List<MemberFrames.Request> seen = Collections.synchronizedList(new ArrayList<>());

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            seen.add(member(p, FrameType.MEMBER_PROMOTE));
                            list(p, N1, N2, N3);
                            list(
                                    p,
                                    N1,
                                    N2,
                                    new NodeRow(
                                            3,
                                            NodeRow.VOTING,
                                            NodeRow.STATE_OK,
                                            7003,
                                            0,
                                            10,
                                            "n3.example"));
                            list(
                                    p,
                                    N1,
                                    N2,
                                    new NodeRow(
                                            3,
                                            NodeRow.VOTING,
                                            NodeRow.STATE_OK,
                                            7003,
                                            0,
                                            10,
                                            "n3.example"));
                        });
                RatchetClient client = client(leader)) {
            NodeInfo promoted = client.cluster().nodes().promote(n);
            assertTrue(promoted.isVoting());
            assertFalse(promoted.isReadOnly());
            leader.done.get(5, TimeUnit.SECONDS);
        }

        assertEquals("n3.example", seen.get(0).host());
        assertEquals(7003, seen.get(0).port());
    }

    @Test
    void aNodeThatIsBehindIsNotPromoted() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            refuse(p, expect(p, FrameType.MEMBER_PROMOTE), ErrorCode.NOT_CAUGHT_UP);
                        });
                RatchetClient client = client(leader)) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    client.cluster()
                                            .nodes()
                                            .promote(NodeAddress.of("n3.example", 7003)));
            assertEquals(ErrorCode.NOT_CAUGHT_UP, e.errorCode());
            assertTrue(e.isRetryable());
        }
    }

    @Test
    void removeWaitsUntilTheNodeIsGone() throws Exception {
        List<MemberFrames.Request> seen = Collections.synchronizedList(new ArrayList<>());

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            seen.add(member(p, FrameType.MEMBER_REMOVE));
                            list(p, N1, N2, N3);
                            list(p, N1, N2);
                            list(p, N1, N2);
                        });
                RatchetClient client = client(leader)) {
            client.cluster().nodes().remove(NodeAddress.of("n3.example", 7003), WAIT);
            leader.done.get(5, TimeUnit.SECONDS);
        }

        assertEquals("n3.example", seen.get(0).host());
    }

    @Test
    void removeBelowTheVoterFloorIsRefused() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            refuse(
                                    p,
                                    expect(p, FrameType.MEMBER_REMOVE),
                                    ErrorCode.MIN_VOTERS_FLOOR);
                        });
                RatchetClient client = client(leader)) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    client.cluster()
                                            .nodes()
                                            .remove(NodeAddress.of("n2.example", 7002)));
            assertEquals(ErrorCode.MIN_VOTERS_FLOOR, e.errorCode());
            assertFalse(e.isRetryable());
        }
    }

    // ---- settings ----
    @Test
    void aSetterSendsOneSettingAndWaitsForIt() throws Exception {
        List<long[]> sets = Collections.synchronizedList(new ArrayList<>());

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.SETTING_SET);
                            sets.add(
                                    new long[] {
                                        SettingFrames.key(f.body), SettingFrames.value(f.body)
                                    });
                            p.send(
                                    FrameType.SETTING_OK,
                                    SettingFrames.encodeOk(Protocol.requestId(f.body), false));
                            list(p, new SettingsBlock(1048577, 1024, 2, 256), N1, N2);
                            list(p, new SettingsBlock(1048577, 1024, 3, 256), N1, N2);
                            list(p, new SettingsBlock(1048577, 1024, 3, 256), N1, N2);
                        });
                RatchetClient client = client(leader)) {
            SettingResult r = client.cluster().settings().setMinVoters(3);
            assertFalse(r.isRestartRequired());
            leader.done.get(5, TimeUnit.SECONDS);
        }

        assertEquals(SettingsBlock.MIN_VOTERS, sets.get(0)[0]);
        assertEquals(3L, sets.get(0)[1]);
    }

    @Test
    void maxFrameBytesNeedsARestart() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.SETTING_SET);
                            assertEquals(SettingsBlock.MAX_FRAME_BYTES, SettingFrames.key(f.body));
                            p.send(
                                    FrameType.SETTING_OK,
                                    SettingFrames.encodeOk(Protocol.requestId(f.body), true));
                            list(
                                    p,
                                    new SettingsBlock(SettingFrames.value(f.body), 1024, 2, 256),
                                    N1,
                                    N2);
                            list(
                                    p,
                                    new SettingsBlock(SettingFrames.value(f.body), 1024, 2, 256),
                                    N1,
                                    N2);
                        });
                RatchetClient client = client(leader)) {
            SettingResult r = client.cluster().settings().setMaxFrameBytes(1 << 20, WAIT);
            assertTrue(r.isRestartRequired());
            leader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void minVotersAboveTheVotersIsRefused() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            refuse(p, expect(p, FrameType.SETTING_SET), ErrorCode.MIN_VOTERS_ABOVE);
                        });
                RatchetClient client = client(leader)) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().settings().setMinVoters(5));
            assertEquals(ErrorCode.MIN_VOTERS_ABOVE, e.errorCode());
        }
    }

    @Test
    void aSettingThatDoesNotShowInTimeIsPending() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.SETTING_SET);
                            p.send(
                                    FrameType.SETTING_OK,
                                    SettingFrames.encodeOk(Protocol.requestId(f.body), false));

                            try {
                                for (; ; ) {
                                    list(p, N1, N2);
                                }
                            } catch (IOException closed) {
                                // The client closed the connection.
                            }
                        });
                RatchetClient client = client(leader)) {
            ChangePendingException e =
                    assertThrows(
                            ChangePendingException.class,
                            () ->
                                    client.cluster()
                                            .settings()
                                            .setMaxGroups(32, Duration.ofMillis(300)));
            assertTrue(e.getMessage().contains("maxGroups = 256"), e.getMessage());
        }
    }

    // ---- values ----
    @Test
    void theExceptionKeepsTheNodeThroughSerialization() throws Exception {
        NodeAddress n = NodeAddress.of("::1", 7443);
        NodeHoldsMemberListException e = new NodeHoldsMemberListException("m", n, null);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(e);
        }

        try (ObjectInputStream in =
                new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            NodeHoldsMemberListException back = (NodeHoldsMemberListException) in.readObject();
            assertEquals(n, back.node());
            assertEquals("m", back.getMessage());
        }
    }
}
