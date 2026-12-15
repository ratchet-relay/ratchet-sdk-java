package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.ClusterFounder;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.FoundingIncompleteException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FoundFrames;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@link ClusterFounder} against fake nodes: the builder rules, the frames each node gets, and each
 * way a founding can fail. Scripts read the nodes from an array filled after the fake servers start,
 * so a node list can name every node by its port.
 */
@Timeout(30)
class FounderTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);
    private static final Duration WAIT = Duration.ofSeconds(10);

    private static FakeServer node(FakeServer.Script first, FakeServer.Script... more)
            throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), first, more);
    }

    private static TlsConfig tls() {
        return TlsConfig.fromPem(
                TestTls.file("client.pem"),
                TestTls.file("client.key"),
                TestTls.file("nodes-ca.pem"));
    }

    private static ClusterFounder.Builder founder(FakeServer... nodes) {
        ClusterFounder.Builder b = ClusterFounder.builder().tls(tls());

        for (FakeServer n : nodes) {
            b.node(n.address().toString());
        }

        return b;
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

    private static void ok(FakeServer.Peer p, FakeServer.Peer.Frame request) throws IOException {
        p.send(FrameType.FOUND_OK, FoundFrames.encodeOk(Protocol.requestId(request.body)));
    }

    private static void refuse(FakeServer.Peer p, FakeServer.Peer.Frame request, ErrorCode code)
            throws IOException {
        p.send(
                FrameType.ERROR,
                new ErrorFrame(Protocol.requestId(request.body), WireErrorCodes.toWire(code))
                        .encode());
    }

    /** What a fake node saw: the prepare list, the digest of its prepare body, the digest of the commit. */
    private static final class Seen {
        final List<FoundFrames.Prepared> prepared = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> prepareDigests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> commitDigests = Collections.synchronizedList(new ArrayList<>());
    }

    /** Prepare and commit accepted. */
    private static FakeServer.Script accepts(Seen seen) {
        return p -> {
            hello(p);
            FakeServer.Peer.Frame prepare = expect(p, FrameType.FOUND_PREPARE);
            seen.prepared.add(FoundFrames.decodePrepare(prepare.body));
            seen.prepareDigests.add(FoundFrames.digest(prepare.body));
            ok(p, prepare);
            FakeServer.Peer.Frame commit = expect(p, FrameType.FOUND_COMMIT);
            seen.commitDigests.add(FoundFrames.decodeCommitDigest(commit.body));
            ok(p, commit);
        };
    }

    /** Prepare accepted, then an abort. */
    private static FakeServer.Script preparesThenAborts() {
        return p -> {
            hello(p);
            ok(p, expect(p, FrameType.FOUND_PREPARE));
            ok(p, expect(p, FrameType.FOUND_ABORT));
        };
    }

    /** The leader's own row once it applied the founding list. */
    private static final int LEADER_FOUNDED =
            NodeRow.VOTING | NodeRow.LEADER | NodeRow.SELF | NodeRow.FOUNDED;

    /** The leader's own row before it applied the founding list. */
    private static final int LEADER_NOT_FOUNDED = NodeRow.VOTING | NodeRow.LEADER | NodeRow.SELF;

    /** A row for a node of the list, named as the founder names it. */
    private static NodeRow row(FakeServer n, int flags, int state) {
        int port = n.address().port();
        return new NodeRow(
                port,
                flags,
                state,
                port,
                0,
                state == NodeRow.STATE_UNKNOWN ? NodeRow.AGE_NONE : 0,
                "127.0.0.1");
    }

    /** One connection that answers a NODE_LIST with the rows {@code rows} gives when it runs. */
    private static FakeServer.Script lists(RowSource rows) {
        return p -> {
            hello(p);
            FakeServer.Peer.Frame f = expect(p, FrameType.NODE_LIST);
            p.send(
                    FrameType.NODE_LIST_OK,
                    new NodeListing(
                                    Protocol.requestId(f.body),
                                    new SettingsBlock(262144, 4, 3, 16),
                                    rows.rows())
                            .encode());
        };
    }

    @FunctionalInterface
    private interface RowSource {
        List<NodeRow> rows();
    }

    private static FakeServer.Script[] times(int count, FakeServer.Script script) {
        FakeServer.Script[] out = new FakeServer.Script[count];
        Arrays.fill(out, script);
        return out;
    }

    @Test
    void foundsEveryNodeThenWaitsForTheLeader() throws Exception {
        Seen seen = new Seen();
        FakeServer[] n = new FakeServer[3];
        RowSource leaderView =
                () ->
                        List.of(
                                row(n[0], LEADER_FOUNDED, NodeRow.STATE_OK),
                                row(n[1], NodeRow.VOTING, NodeRow.STATE_OK),
                                row(n[2], NodeRow.READ_ONLY, NodeRow.STATE_DEGRADED));

        try (FakeServer a = node(accepts(seen), lists(leaderView));
                FakeServer b = node(accepts(seen));
                FakeServer c = node(accepts(seen))) {
            n[0] = a;
            n[1] = b;
            n[2] = c;
            ClusterSettings settings = ClusterSettings.builder().maxGroups(64).minVoters(2).build();
            // Three nodes, voters 3: the default.
            List<NodeInfo> members = founder(a, b, c).settings(settings).build().found(WAIT);

            assertEquals(3, members.size());
            assertTrue(members.get(0).isAnsweringNode());
            assertEquals(a.address(), members.get(0).address());
            assertEquals(HealthState.DEGRADED, members.get(2).health().state());
            assertTrue(members.get(2).isReadOnly());

            assertEquals(3, seen.prepared.size());

            for (FoundFrames.Prepared p : seen.prepared) {
                assertEquals(3, p.voters());
                assertEquals(64, p.settings().maxGroups());
                assertEquals(2, p.settings().minVoters());
                List<String> listed = new ArrayList<>();

                for (FoundFrames.Node x : p.nodes()) {
                    listed.add("127.0.0.1:" + x.port());
                }

                assertEquals(
                        List.of(
                                a.address().toString(),
                                b.address().toString(),
                                c.address().toString()),
                        listed);
            }

            // Every node gets the same list, so the same digest, and commits with it.
            int digest = seen.prepareDigests.get(0);

            for (int d : seen.prepareDigests) {
                assertEquals(digest, d);
            }

            assertEquals(List.of(digest, digest, digest), seen.commitDigests);

            for (FakeServer x : n) {
                x.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aRefusedPrepareAbortsEveryNode() throws Exception {
        try (FakeServer a = node(preparesThenAborts());
                FakeServer b = node(preparesThenAborts());
                FakeServer c =
                        node(p -> {
                            hello(p);
                            refuse(
                                    p,
                                    expect(p, FrameType.FOUND_PREPARE),
                                    ErrorCode.SELF_NOT_IN_LIST);
                            // An abort to a node that refused is harmless; rr_cluster sends it too.
                            ok(p, expect(p, FrameType.FOUND_ABORT));
                        })) {
            ServerException e =
                    assertThrows(ServerException.class, () -> founder(a, b, c).build().found(WAIT));
            assertEquals(ErrorCode.SELF_NOT_IN_LIST, e.errorCode());

            for (FakeServer x : new FakeServer[] {a, b, c}) {
                x.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aFailedFirstCommitAbortsTheRest() throws Exception {
        FakeServer.Script prepareCommitRefusedAbort =
                p -> {
                    hello(p);
                    ok(p, expect(p, FrameType.FOUND_PREPARE));
                    refuse(p, expect(p, FrameType.FOUND_COMMIT), ErrorCode.FOUND_MISMATCH);
                    ok(p, expect(p, FrameType.FOUND_ABORT));
                };

        try (FakeServer a = node(prepareCommitRefusedAbort);
                FakeServer b = node(preparesThenAborts());
                FakeServer c = node(preparesThenAborts())) {
            ServerException e =
                    assertThrows(ServerException.class, () -> founder(a, b, c).build().found(WAIT));
            assertEquals(ErrorCode.FOUND_MISMATCH, e.errorCode());

            for (FakeServer x : new FakeServer[] {a, b, c}) {
                x.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aFailureAfterACommitListsTheCommittedNodes() throws Exception {
        Seen seen = new Seen();

        try (FakeServer a = node(accepts(seen));
                FakeServer b =
                        node(p -> {
                            hello(p);
                            ok(p, expect(p, FrameType.FOUND_PREPARE));
                            refuse(p, expect(p, FrameType.FOUND_COMMIT), ErrorCode.INTERNAL);
                        });
                FakeServer c = node(accepts(seen))) {
            FoundingIncompleteException e =
                    assertThrows(
                            FoundingIncompleteException.class,
                            () -> founder(a, b, c).build().found(WAIT));
            // The commits go on after a failure: c committed too.
            assertEquals(List.of(a.address(), c.address()), e.committedNodes());
            assertFalse(e.isRetryable());
            ServerException cause = assertInstanceOf(ServerException.class, e.getCause());
            assertEquals(ErrorCode.INTERNAL, cause.errorCode());
            assertTrue(e.getMessage().contains("wipe"), e.getMessage());

            for (FakeServer x : new FakeServer[] {a, b, c}) {
                x.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @ClientProtocol1
    void theWaitGoesOnUntilTheLeaderAppliedTheFoundingList() throws Exception {
        Seen seen = new Seen();
        FakeServer[] n = new FakeServer[3];
        AtomicInteger reads = new AtomicInteger();
        // Every node listed with a report from the first read: only the flag is missing.
        RowSource view =
                () ->
                        List.of(
                                row(
                                        n[0],
                                        reads.incrementAndGet() < 3
                                                ? LEADER_NOT_FOUNDED
                                                : LEADER_FOUNDED,
                                        NodeRow.STATE_OK),
                                row(n[1], NodeRow.VOTING, NodeRow.STATE_OK),
                                row(n[2], NodeRow.VOTING, NodeRow.STATE_OK));

        try (FakeServer a = node(accepts(seen), times(3, lists(view)));
                FakeServer b = node(accepts(seen));
                FakeServer c = node(accepts(seen))) {
            n[0] = a;
            n[1] = b;
            n[2] = c;
            List<NodeInfo> members = founder(a, b, c).build().found(WAIT);

            assertEquals(3, members.size());
            assertEquals(3, reads.get());
            a.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @ClientProtocol1
    void aLeaderThatDidNotApplyTheFoundingListAtTheEndIsAPendingChange() throws Exception {
        Seen seen = new Seen();
        FakeServer[] n = new FakeServer[3];
        RowSource notFounded =
                () ->
                        List.of(
                                row(n[0], LEADER_NOT_FOUNDED, NodeRow.STATE_OK),
                                row(n[1], NodeRow.VOTING, NodeRow.STATE_OK),
                                row(n[2], NodeRow.VOTING, NodeRow.STATE_OK));

        try (FakeServer a = node(accepts(seen), times(40, lists(notFounded)));
                FakeServer b = node(accepts(seen));
                FakeServer c = node(accepts(seen))) {
            n[0] = a;
            n[1] = b;
            n[2] = c;
            ChangePendingException e =
                    assertThrows(
                            ChangePendingException.class,
                            () -> founder(a, b, c).build().found(Duration.ofMillis(1500)));
            assertTrue(
                    e.getMessage().contains("the leader has not applied the founding member list"),
                    e.getMessage());
            assertFalse(e.getMessage().contains("health report"), e.getMessage());
            assertFalse(e.isRetryable());
        }
    }

    @Test
    void aNodeWithNoReportAtTheEndIsAPendingChange() throws Exception {
        Seen seen = new Seen();
        FakeServer[] n = new FakeServer[3];
        RowSource noReport =
                () ->
                        List.of(
                                row(n[0], LEADER_FOUNDED, NodeRow.STATE_OK),
                                row(n[1], NodeRow.VOTING, NodeRow.STATE_OK),
                                row(n[2], NodeRow.VOTING, NodeRow.STATE_UNKNOWN));
        FakeServer.Script[] leaderReads = times(40, lists(noReport));

        try (FakeServer a = node(accepts(seen), leaderReads);
                FakeServer b = node(accepts(seen));
                FakeServer c = node(accepts(seen))) {
            n[0] = a;
            n[1] = b;
            n[2] = c;
            ChangePendingException e =
                    assertThrows(
                            ChangePendingException.class,
                            () -> founder(a, b, c).build().found(Duration.ofMillis(1500)));
            assertTrue(
                    e.getMessage().contains("no health report of [" + c.address() + "]"),
                    e.getMessage());
            assertFalse(e.isRetryable());
        }
    }

    @Test
    void aRedirectIsNotFollowed() throws Exception {
        try (FakeServer a =
                        node(
                                p -> {
                                    hello(p);
                                    FakeServer.Peer.Frame f = expect(p, FrameType.FOUND_PREPARE);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(
                                                            Protocol.requestId(f.body),
                                                            1,
                                                            7443,
                                                            "elsewhere")
                                                    .encode());
                                },
                                p -> {
                                    // The redirect closed the first connection: the abort comes on
                                    // a new one.
                                    hello(p);
                                    ok(p, expect(p, FrameType.FOUND_ABORT));
                                });
                FakeServer b = node(preparesThenAborts());
                FakeServer c = node(preparesThenAborts())) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> founder(a, b, c).build().found(WAIT));
            assertTrue(e.getMessage().contains("redirected"), e.getMessage());

            for (FakeServer x : new FakeServer[] {a, b, c}) {
                x.done.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void theBuilderChecksTheList() {
        assertThrows(
                IllegalStateException.class,
                () -> ClusterFounder.builder().node("a:1").node("b:1").node("c:1").build());
        ClusterFounder.Builder two = ClusterFounder.builder().tls(tls()).node("a:1").node("b:1");
        assertThrows(IllegalStateException.class, two::build);
        ClusterFounder.Builder many = ClusterFounder.builder().tls(tls());

        for (int i = 1; i <= 17; i++) {
            many.node("n:" + i);
        }

        assertThrows(IllegalStateException.class, many::build);
        assertThrows(
                IllegalArgumentException.class,
                () -> ClusterFounder.builder().node("a:1").node("a:1"));
        assertThrows(IllegalArgumentException.class, () -> ClusterFounder.builder().node("h*st:1"));
        assertThrows(IllegalArgumentException.class, () -> ClusterFounder.builder().voters(4));
        ClusterFounder.Builder four =
                ClusterFounder.builder()
                        .tls(tls())
                        .node("a:1")
                        .node("b:1")
                        .node("c:1")
                        .node("d:1")
                        .voters(5);
        assertThrows(IllegalStateException.class, four::build);
        ClusterFounder.Builder floor =
                ClusterFounder.builder()
                        .tls(tls())
                        .node("a:1")
                        .node("b:1")
                        .node("c:1")
                        .settings(ClusterSettings.builder().minVoters(4).build());
        assertThrows(IllegalStateException.class, floor::build);
        ClusterFounder ok =
                ClusterFounder.builder().tls(tls()).node("a:1").node("b:1").node("[::1]:2").build();
        assertThrows(IllegalArgumentException.class, () -> ok.found(Duration.ZERO));
    }

    @Test
    void settingsCheckTheServerRanges() {
        ClusterSettings d = ClusterSettings.defaults();
        assertEquals(d, ClusterSettings.builder().build());
        ClusterSettings s =
                d.toBuilder()
                        .maxFrameBytes(65536)
                        .maxInflightAppends(1024)
                        .minVoters(5)
                        .maxGroups(1)
                        .build();
        assertEquals(65536L, s.maxFrameBytes());
        assertEquals(1024, s.maxInflightAppends());
        assertEquals(5, s.minVoters());
        assertEquals(1, s.maxGroups());
        assertEquals(s, s.toBuilder().build());
        ClusterSettings.Builder b = ClusterSettings.builder();
        assertThrows(IllegalArgumentException.class, () -> b.maxFrameBytes(65535));
        assertThrows(IllegalArgumentException.class, () -> b.maxFrameBytes(8388609));
        assertThrows(IllegalArgumentException.class, () -> b.maxInflightAppends(0));
        assertThrows(IllegalArgumentException.class, () -> b.maxInflightAppends(1025));
        assertThrows(IllegalArgumentException.class, () -> b.minVoters(1));
        assertThrows(IllegalArgumentException.class, () -> b.minVoters(6));
        assertThrows(IllegalArgumentException.class, () -> b.maxGroups(0));
        assertThrows(IllegalArgumentException.class, () -> b.maxGroups(257));
        // A refused value leaves the builder as it was.
        assertEquals(d, b.build());
    }
}
