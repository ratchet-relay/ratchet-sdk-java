package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.LeaderTransferFailedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.GroupListing;
import com.ratchetrelay.client.internal.protocol.LeaderFrames;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@code groups().transferLeader} against fake nodes: the request, the wait on the node that started
 * the transfer, a lost race, refusals, and the transfer flag of the group list.
 */
@Timeout(30)
class LeaderTransferTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L);

    private static final NodeRow N1 =
            new NodeRow(
                    1, NodeRow.VOTING | NodeRow.SELF, NodeRow.STATE_OK, 7001, 0, 0, "n1.example");
    private static final NodeRow N2 =
            new NodeRow(2, NodeRow.VOTING, NodeRow.STATE_OK, 7002, 0, 10, "n2.example");
    private static final NodeRow N3 =
            new NodeRow(3, NodeRow.VOTING, NodeRow.STATE_OK, 7003, 0, 10, "n3.example");

    private static FakeServer fake(FakeServer.Script script) throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), script);
    }

    private static RatchetClient client(FakeServer seed) {
        TlsConfig tls =
                TlsConfig.fromPem(
                        TestTls.file("client.pem"),
                        TestTls.file("client.key"),
                        TestTls.file("nodes-ca.pem"));
        return RatchetClient.builder()
                .node(seed.address().toString())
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

    private static void refuse(FakeServer.Peer p, FakeServer.Peer.Frame request, ErrorCode code)
            throws IOException {
        p.send(
                FrameType.ERROR,
                new ErrorFrame(Protocol.requestId(request.body), WireErrorCodes.toWire(code))
                        .encode());
    }

    /** Reads a LEADER_TRANSFER, keeps its body, and answers that it started towards {@code target}. */
    private static void started(FakeServer.Peer p, int target, List<byte[]> seen)
            throws IOException {
        FakeServer.Peer.Frame f = expect(p, FrameType.LEADER_TRANSFER);
        seen.add(f.body);
        p.send(
                FrameType.LEADER_TRANSFER_OK,
                LeaderFrames.encodeOk(Protocol.requestId(f.body), target, 7));
    }

    /** Answers a GROUP_LIST of the given index from a list of three groups: cluster, default, g1. */
    private static void group(FakeServer.Peer p, long index, int leader, int flags)
            throws IOException {
        FakeServer.Peer.Frame f = expect(p, FrameType.GROUP_LIST);
        assertEquals(
                index,
                ByteBuffer.wrap(f.body).order(ByteOrder.LITTLE_ENDIAN).getInt(4) & 0xFFFFFFFFL);
        String name = index == 0 ? "cluster" : index == 1 ? "default" : "g1";
        int kind = index == 0 ? GroupListing.CLUSTER : index == 1 ? GroupListing.DEFAULT : 0;
        p.send(
                FrameType.GROUP_INFO,
                new GroupListing(
                                Protocol.requestId(f.body),
                                3,
                                index,
                                40,
                                leader,
                                0,
                                0,
                                kind | flags,
                                name,
                                "",
                                Collections.<String>emptyList(),
                                List.of(N1, N2, N3))
                        .encode());
    }

    private static final int HOSTED = GroupListing.HOSTED;
    private static final int RUNNING = GroupListing.HOSTED | GroupListing.TRANSFER;

    @Test
    void movesTheLeadToTheNamedVoterAndWaitsUntilItLeads() throws Exception {
        List<byte[]> seen = Collections.synchronizedList(new ArrayList<>());

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            started(p, 2, seen);
                            group(p, 0, 1, RUNNING);
                            group(p, 0, 1, RUNNING);
                            group(p, 0, 2, HOSTED);
                            // The node this client reads from: the same node here.
                            group(p, 0, 2, HOSTED);
                        });
                RatchetClient client = client(leader)) {
            NodeInfo now =
                    client.cluster()
                            .groups()
                            .transferLeader("cluster", NodeAddress.of("n2.example", 7002));
            assertEquals(NodeAddress.of("n2.example", 7002), now.address());
            leader.done.get(5, TimeUnit.SECONDS);
        }

        assertEquals("cluster", LeaderFrames.group(seen.get(0)));
        assertEquals("n2.example", LeaderFrames.host(seen.get(0)));
        assertEquals(7002, LeaderFrames.port(seen.get(0)));
    }

    @Test
    void theLeaderPicksWhenNoVoterIsNamedAndTheGroupIsFoundByName() throws Exception {
        List<byte[]> seen = Collections.synchronizedList(new ArrayList<>());

        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            started(p, 3, seen);
                            group(p, 0, 1, HOSTED);
                            group(p, 1, 1, HOSTED);
                            group(p, 2, 1, RUNNING);
                            // Found at index 2: read there again.
                            group(p, 2, 3, HOSTED);
                            // The node this client reads from searches by name.
                            group(p, 0, 1, HOSTED);
                            group(p, 0, 1, HOSTED);
                            group(p, 1, 1, HOSTED);
                            group(p, 2, 3, HOSTED);
                        });
                RatchetClient client = client(leader)) {
            NodeInfo now = client.cluster().groups().transferLeader("g1", Duration.ofSeconds(10));
            assertEquals(3, now.id());
            leader.done.get(5, TimeUnit.SECONDS);
        }

        assertEquals("g1", LeaderFrames.group(seen.get(0)));
        assertEquals("", LeaderFrames.host(seen.get(0)));
        assertEquals(0, LeaderFrames.port(seen.get(0)));
    }

    @Test
    void aTransferThatEndsWithAnotherLeaderFails() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            started(p, 2, new ArrayList<>());
                            group(p, 0, 1, RUNNING);
                            // The transfer timed out on the server: the old leader kept the lead.
                            group(p, 0, 1, HOSTED);
                        });
                RatchetClient client = client(leader)) {
            LeaderTransferFailedException e =
                    assertThrows(
                            LeaderTransferFailedException.class,
                            () ->
                                    client.cluster()
                                            .groups()
                                            .transferLeader(
                                                    "cluster", NodeAddress.of("n2.example", 7002)));
            assertTrue(e.isRetryable());
            assertEquals("cluster", e.group());
            assertEquals(NodeAddress.of("n1.example", 7001), e.leader().orElseThrow().address());
            assertTrue(e.getMessage().contains("ask again"), e.getMessage());
        }
    }

    @Test
    void theWaitReadsTheNodeThatStartedTheTransferAfterARedirect() throws Exception {
        try (FakeServer realLeader =
                        fake(p -> {
                            hello(p);
                            started(p, 2, new ArrayList<>());
                            group(p, 0, 1, RUNNING);
                            // Each round reads the starting node again, then the follower.
                            group(p, 0, 2, HOSTED);
                            group(p, 0, 2, HOSTED);
                            group(p, 0, 2, HOSTED);
                        });
                FakeServer follower =
                        fake(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.LEADER_TRANSFER);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(
                                                    Protocol.requestId(f.body),
                                                    4,
                                                    realLeader.address().port(),
                                                    realLeader.address().host())
                                            .encode());
                            // This client reads from the follower: it lags two rounds behind.
                            group(p, 0, 1, HOSTED);
                            group(p, 0, 1, HOSTED);
                            group(p, 0, 2, HOSTED);
                        });
                RatchetClient client = client(follower)) {
            assertEquals(
                    2,
                    client.cluster()
                            .groups()
                            .transferLeader("cluster", NodeAddress.of("n2.example", 7002))
                            .id());
            follower.done.get(5, TimeUnit.SECONDS);
            realLeader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aReadNodeThatDoesNotHostTheGroupIsNotWaitedFor() throws Exception {
        try (FakeServer realLeader =
                        fake(p -> {
                            hello(p);
                            started(p, 2, new ArrayList<>());
                            group(p, 0, 2, HOSTED);
                        });
                FakeServer follower =
                        fake(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = expect(p, FrameType.LEADER_TRANSFER);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(
                                                    Protocol.requestId(f.body),
                                                    4,
                                                    realLeader.address().port(),
                                                    realLeader.address().host())
                                            .encode());
                            group(p, 0, 0, 0);
                        });
                RatchetClient client = client(follower)) {
            assertEquals(
                    2,
                    client.cluster()
                            .groups()
                            .transferLeader("cluster", NodeAddress.of("n2.example", 7002))
                            .id());
            follower.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void refusalsAreServerExceptions() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            refuse(p, expect(p, FrameType.LEADER_TRANSFER), ErrorCode.NO_CANDIDATE);
                            refuse(p, expect(p, FrameType.LEADER_TRANSFER), ErrorCode.NOT_VOTER);
                            refuse(p, expect(p, FrameType.LEADER_TRANSFER), ErrorCode.BUSY);
                            refuse(p, expect(p, FrameType.LEADER_TRANSFER), ErrorCode.NOT_FOUND);
                        });
                RatchetClient client = client(leader)) {
            ServerException none =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().groups().transferLeader("cluster"));
            assertEquals(ErrorCode.NO_CANDIDATE, none.errorCode());
            assertFalse(none.isRetryable());
            ServerException learner =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    client.cluster()
                                            .groups()
                                            .transferLeader(
                                                    "cluster", NodeAddress.of("n4.example", 7004)));
            assertEquals(ErrorCode.NOT_VOTER, learner.errorCode());
            assertFalse(learner.isRetryable());
            ServerException busy =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().groups().transferLeader("cluster"));
            assertTrue(busy.isRetryable());
            ServerException missing =
                    assertThrows(
                            ServerException.class,
                            () -> client.cluster().groups().transferLeader("nope"));
            assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());
        }
    }

    @Test
    void aTransferThatKeepsRunningIsPending() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            started(p, 2, new ArrayList<>());

                            try {
                                for (; ; ) {
                                    group(p, 0, 1, RUNNING);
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
                                            .groups()
                                            .transferLeader("cluster", Duration.ofMillis(300)));
            assertTrue(e.getMessage().contains("the transfer still runs"), e.getMessage());
        }
    }

    @Test
    void badArgumentsSendNothing() throws Exception {
        try (FakeServer leader =
                        fake(p -> {
                            hello(p);
                            assertThrows(IOException.class, p::read);
                        });
                RatchetClient client = client(leader)) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().groups().transferLeader("bad name"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().groups().transferLeader(""));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            client.cluster()
                                    .groups()
                                    .transferLeader("cluster", NodeAddress.of("h*st", 1)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.cluster().groups().transferLeader("cluster", Duration.ZERO));
            assertThrows(
                    NullPointerException.class,
                    () -> client.cluster().groups().transferLeader(null));
            assertThrows(
                    NullPointerException.class,
                    () -> client.cluster().groups().transferLeader("cluster", (NodeAddress) null));
        }
    }

    @Test
    void theGroupListShowsARunningTransfer() throws Exception {
        try (FakeServer node =
                        fake(p -> {
                            hello(p);
                            group(p, 0, 1, RUNNING);
                            group(p, 1, 1, HOSTED);
                            group(p, 2, 1, HOSTED);
                        });
                RatchetClient client = client(node)) {
            List<DataGroupInfo> groups = client.cluster().listGroups();
            assertTrue(groups.get(0).isLeaderTransferRunning());
            assertFalse(groups.get(1).isLeaderTransferRunning());
            assertTrue(groups.get(0).toString().contains("leaderTransferRunning=true"));
        }
    }
}
