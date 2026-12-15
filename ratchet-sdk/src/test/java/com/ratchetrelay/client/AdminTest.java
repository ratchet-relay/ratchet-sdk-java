package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.AclRule;
import com.ratchetrelay.client.admin.AclTable;
import com.ratchetrelay.client.admin.DeleteImpact;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.CreatedButNotReadException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.StaleVersionException;
import com.ratchetrelay.client.internal.impl.TestValues;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.AclFrames;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.TopicCreate;
import com.ratchetrelay.client.internal.protocol.TopicDrop;
import com.ratchetrelay.client.internal.protocol.TopicListing;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Admin calls and the request layer against fake servers: replies, errors, redirects, timeouts,
 * lost connections and lists that move while they are read.
 */
@Timeout(30)
class AdminTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);

    private static TlsConfig tls() {
        return TlsConfig.fromPem(
                TestTls.file("client.pem"),
                TestTls.file("client.key"),
                TestTls.file("nodes-ca.pem"));
    }

    private static FakeServer server(FakeServer.Script... scripts) throws IOException {
        if (scripts.length == 1) {
            return new FakeServer(TestTls.context("node", "clients-ca"), scripts[0]);
        }

        return new FakeServer(
                TestTls.context("node", "clients-ca"),
                scripts[0],
                Arrays.copyOfRange(scripts, 1, scripts.length));
    }

    private static RatchetClient.Builder client(FakeServer server) {
        return RatchetClient.builder().node(server.address().toString()).tls(tls());
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    /** Reads a request of a type and returns its request id. */
    private static int expect(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return Protocol.requestId(f.body);
    }

    private static byte[] info(
            int id, long total, long index, long topicId, String name, long retentionMs) {
        return new TopicListing(
                        id,
                        total,
                        index,
                        topicId,
                        2,
                        1048576,
                        64L << 20,
                        retentionMs,
                        17,
                        false,
                        1,
                        1,
                        name,
                        topicId == 0 ? "" : "default",
                        Collections.<String>emptyList())
                .encode();
    }

    private static byte[] dropOk(int id, boolean dry, String group) {
        return new TopicDrop(
                        id,
                        dry,
                        false,
                        dry ? 0 : 5,
                        3,
                        2,
                        10,
                        4096,
                        1,
                        0,
                        1,
                        0,
                        0,
                        group.isEmpty() ? 0 : 8192,
                        group)
                .encode();
    }

    private static byte[] error(int id, ErrorCode code) {
        return new ErrorFrame(id, WireErrorCodes.toWire(code)).encode();
    }

    @Test
    void createSendsTheOptionsAndReadsTheTopicBack() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame create = p.read();
                            assertEquals(FrameType.TOPIC_CREATE, create.type);
                            TopicCreate.Request r = TopicCreate.decodeRequest(create.body);
                            assertEquals(3, r.partitions());
                            assertEquals(Duration.ofDays(7).toMillis(), r.retentionMs());
                            assertEquals(Protocol.ENC_DEFAULT, r.encryption());
                            assertEquals("orders", r.name());
                            assertEquals("g1", r.group());
                            assertTrue(r.newGroup());
                            p.send(
                                    FrameType.TOPIC_CREATE_OK,
                                    TopicCreate.encodeOk(r.requestId(), 3, 11));
                            int list = expect(p, FrameType.TOPIC_LIST);
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(list, 1, 0, 3, "orders", Duration.ofDays(7).toMillis()));
                        });
                RatchetClient client = client(server).build()) {
            TopicInfo t =
                    client.admin()
                            .topics()
                            .create(
                                    "orders",
                                    TopicOptions.builder()
                                            .partitions(3)
                                            .retention(Retention.of(Duration.ofDays(7)))
                                            .newGroup("g1")
                                            .build());
            assertEquals("orders", t.name());
            assertEquals(3L, t.id());
            assertEquals(2, t.partitions());
            assertEquals(Retention.of(Duration.ofDays(7)), t.retention());
            assertEquals(17L, t.messageCount());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aTopicGoneBeforeTheReadBackSaysTheCreateHappened() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.TOPIC_CREATE_OK,
                                    TopicCreate.encodeOk(expect(p, FrameType.TOPIC_CREATE), 12, 3));
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 0, 0, 0, "", 0));
                        });
                RatchetClient client = client(server).build()) {
            CreatedButNotReadException e =
                    assertThrows(
                            CreatedButNotReadException.class,
                            () -> client.admin().topics().create("t", TopicOptions.defaults()));
            assertEquals("t", e.topicName());
            assertEquals(12L, e.topicId());
            assertFalse(e.isRetryable());
        }
    }

    @Test
    void aclListThatKeepsMovingGivesUp() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);

                            for (int pass = 0; pass < 5; pass++) {
                                p.send(
                                        FrameType.ACL_RULE,
                                        new AclFrames.Rule(
                                                        expect(p, FrameType.ACL_LIST),
                                                        10 + pass,
                                                        2,
                                                        0,
                                                        Protocol.ACL_PUBLISH,
                                                        "spiffe://example.org/a",
                                                        "t")
                                                .encode());
                                p.send(
                                        FrameType.ACL_RULE,
                                        new AclFrames.Rule(
                                                        expect(p, FrameType.ACL_LIST),
                                                        11 + pass,
                                                        2,
                                                        1,
                                                        Protocol.ACL_PUBLISH,
                                                        "spiffe://example.org/b",
                                                        "t")
                                                .encode());
                            }
                        });
                RatchetClient client = client(server).build()) {
            assertThrows(ListChangedException.class, () -> client.admin().acls().list());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void getReadsForeverRetentionAndEmptyForNoTopic() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            int a = expect(p, FrameType.TOPIC_LIST);
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(a, 1, 0, 8, "t", Protocol.INFO_RETENTION_FOREVER));
                            int b = expect(p, FrameType.TOPIC_LIST);
                            p.send(FrameType.TOPIC_INFO, info(b, 0, 0, 0, "", 0));
                        });
                RatchetClient client = client(server).build()) {
            Optional<TopicInfo> t = client.admin().topics().get("t");
            assertTrue(t.isPresent());
            assertTrue(t.get().retention().isForever());
            assertFalse(t.get().retention().duration().isPresent());
            assertFalse(client.admin().topics().get("none").isPresent());
        }
    }

    /** Reads a TOPIC_LIST, checks its index and pattern, and returns its request id. */
    private static int expectList(FakeServer.Peer p, long index, String pattern)
            throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(FrameType.TOPIC_LIST), FrameType.name(f.type));
        assertEquals(index, TopicListing.decodeRequestIndex(f.body));
        assertEquals(pattern, TopicListing.decodeRequestPattern(f.body));
        return Protocol.requestId(f.body);
    }

    private interface Check {
        void run(RatchetClient client) throws Exception;
    }

    /** Runs {@code check} with a client on a primary that maps n2.example:7444 to {@code node}. */
    private static void withNode(FakeServer.Script node, Check check) throws Exception {
        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer other = server(node);
                FakeServer primary =
                        server(p -> {
                            hello(p);
                            // Nothing comes here: the list goes to the node it names.
                            primaryDone.await();
                        });
                RatchetClient client =
                        client(primary)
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
    void aTopicListOfANodeAsksThatNodeThroughTheResolver() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    // Pass 1: the total moves. Pass 2 is asked of the same node.
                    p.send(FrameType.TOPIC_INFO, info(expectList(p, 0, ""), 2, 0, 1, "a", 1000));
                    p.send(FrameType.TOPIC_INFO, info(expectList(p, 1, ""), 3, 1, 4, "d", 1000));
                    p.send(FrameType.TOPIC_INFO, info(expectList(p, 0, ""), 2, 0, 1, "a", 1000));
                    p.send(FrameType.TOPIC_INFO, info(expectList(p, 1, ""), 2, 1, 4, "d", 1000));
                    p.send(
                            FrameType.TOPIC_INFO,
                            info(expectList(p, 0, "ord*"), 1, 0, 7, "orders", 1000));
                },
                client -> {
                    NodeAddress node = NodeAddress.of("n2.example", 7444);
                    List<TopicInfo> topics = client.admin().topics().list(node);
                    assertEquals(2, topics.size());
                    assertEquals("a", topics.get(0).name());
                    assertEquals("d", topics.get(1).name());
                    List<TopicInfo> some = client.admin().topics().list("ord*", node);
                    assertEquals(1, some.size());
                    assertEquals("orders", some.get(0).name());
                    assertThrows(
                            NullPointerException.class,
                            () -> client.admin().topics().list((NodeAddress) null));
                    assertThrows(
                            NullPointerException.class,
                            () -> client.admin().topics().list("ord*", null));
                });
    }

    @Test
    void aBusyTopicListOfANodeIsNotAskedOfAnotherNode() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(FrameType.ERROR, error(expectList(p, 0, ""), ErrorCode.BUSY));
                },
                client -> {
                    ServerException e =
                            assertThrows(
                                    ServerException.class,
                                    () ->
                                            client.admin()
                                                    .topics()
                                                    .list(NodeAddress.of("n2.example", 7444)));
                    assertEquals(ErrorCode.BUSY, e.errorCode());
                    assertTrue(e.isRetryable());
                });
    }

    @Test
    void aRedirectedTopicListOfANodeIsAProtocolError() throws Exception {
        withNode(
                p -> {
                    hello(p);
                    p.send(
                            FrameType.REDIRECT,
                            new Redirect(expectList(p, 0, ""), 0, 7445, "n3.example").encode());
                },
                client -> {
                    ConnectionException e =
                            assertThrows(
                                    ConnectionException.class,
                                    () ->
                                            client.admin()
                                                    .topics()
                                                    .list(NodeAddress.of("n2.example", 7444)));
                    assertTrue(e.getMessage().contains("redirected"), e.getMessage());
                });
    }

    @Test
    void aListThatMovesIsReadAgain() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            // Pass 1: two topics, then three: a topic came in between.
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 2, 0, 1, "a", 1000));
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 3, 1, 4, "d", 1000));
                            // Pass 2: ids that go down mean a drop and a create: read again.
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 2, 0, 4, "d", 1000));
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 2, 1, 2, "b", 1000));
                            // Pass 3: steady.
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 2, 0, 1, "a", 1000));
                            p.send(
                                    FrameType.TOPIC_INFO,
                                    info(expect(p, FrameType.TOPIC_LIST), 2, 1, 4, "d", 1000));
                        });
                RatchetClient client = client(server).build()) {
            List<TopicInfo> topics = client.admin().topics().list();
            assertEquals(2, topics.size());
            assertEquals("a", topics.get(0).name());
            assertEquals("d", topics.get(1).name());
            assertThrows(UnsupportedOperationException.class, () -> topics.add(topics.get(0)));
        }
    }

    @Test
    void aListThatKeepsMovingGivesUp() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);

                            for (int pass = 0; pass < 5; pass++) {
                                p.send(
                                        FrameType.TOPIC_INFO,
                                        info(
                                                expect(p, FrameType.TOPIC_LIST),
                                                2 + pass,
                                                0,
                                                1,
                                                "a",
                                                1));
                                p.send(
                                        FrameType.TOPIC_INFO,
                                        info(
                                                expect(p, FrameType.TOPIC_LIST),
                                                3 + pass,
                                                1,
                                                2,
                                                "b",
                                                1));
                            }
                        });
                RatchetClient client = client(server).build()) {
            ListChangedException e =
                    assertThrows(
                            ListChangedException.class, () -> client.admin().topics().list("a*"));
            assertTrue(e.isRetryable());
            assertTrue(e.getMessage().contains("5 attempts"), e.getMessage());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void serverErrorsBecomeExceptions() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.ERROR,
                                    error(
                                            expect(p, FrameType.TOPIC_CREATE),
                                            ErrorCode.TOPIC_EXISTS));
                            p.send(
                                    FrameType.ERROR,
                                    error(expect(p, FrameType.TOPIC_DROP), ErrorCode.NO_LEADER));
                            p.send(
                                    FrameType.ERROR,
                                    error(expect(p, FrameType.ACL_CHANGE), ErrorCode.ACL_VERSION));
                        });
                RatchetClient client = client(server).build()) {
            ServerException exists =
                    assertThrows(
                            ServerException.class,
                            () -> client.admin().topics().create("t", TopicOptions.defaults()));
            assertEquals(ErrorCode.TOPIC_EXISTS, exists.errorCode());
            assertFalse(exists.isRetryable());
            assertTrue(exists.getMessage().contains("create topic 't'"), exists.getMessage());

            ServerException noLeader =
                    assertThrows(ServerException.class, () -> client.admin().topics().delete("t"));
            assertEquals(ErrorCode.NO_LEADER, noLeader.errorCode());
            assertTrue(noLeader.isRetryable());

            AclChange change =
                    AclChange.from(TestValues.aclTable(3, Collections.<AclRule>emptyList()))
                            .grant("spiffe://example.org/a", "t", AclAction.PUBLISH);
            StaleVersionException stale =
                    assertThrows(
                            StaleVersionException.class,
                            () -> client.admin().acls().change(change));
            assertFalse(stale.isRetryable());
        }
    }

    @Test
    void aRedirectIsFollowedThroughTheResolverAndRemembered() throws Exception {
        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer leader =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), false, "g"));
                            // The second drop comes here at once: the leader is remembered.
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), false, ""));
                        });
                FakeServer primary =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.TOPIC_DROP);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 4, 7443, "leader.example.org").encode());
                            primaryDone.await();
                        });
                RatchetClient client =
                        client(primary)
                                .addressResolver(a ->
                                        a.host().equals("leader.example.org")
                                                ? leader.address()
                                                : a)
                                .build()) {
            DeleteImpact d = client.admin().topics().delete("t");
            assertEquals(3L, d.topicId());
            assertEquals(Optional.of("g"), d.deletedGroup());
            assertEquals(8192L, d.deletedGroupBytes());
            assertTrue(d.isMeasured());
            DeleteImpact second = client.admin().topics().delete("t");
            assertFalse(second.deletedGroup().isPresent());
            leader.done.get(5, TimeUnit.SECONDS);
            primaryDone.countDown();
        }
    }

    @Test
    @ClientProtocol1
    void aDropByALeaderThatDoesNotRunTheGroupIsNotMeasured() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.TOPIC_DROP);
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    new TopicDrop(
                                                    id, false, true, 5, 3, 2, 0, 0, 1, 0, 0, 0, 0,
                                                    0, "g")
                                            .encode());
                        });
                RatchetClient client = client(server).build()) {
            DeleteImpact d = client.admin().topics().delete("t");
            assertFalse(d.isMeasured());
            assertEquals(3L, d.topicId());
            assertEquals(2, d.partitions());
            assertEquals(1L, d.aclRules());
            assertEquals(Optional.of("g"), d.deletedGroup());
            assertEquals(0L, d.messageCount());
            assertEquals(0L, d.deletedGroupBytes());
            assertTrue(d.toString().contains("measured=false"), d.toString());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPreviewDoesNotMakeItsGroupLeaderTheClusterLeader() throws Exception {
        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer groupLeader =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), true, ""));
                            // Stays open and never answers: a drop sent here would time out.
                            primaryDone.await();
                        });
                FakeServer primary =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.TOPIC_DROP);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 4, groupLeader.address().port(), "127.0.0.1")
                                            .encode());
                            // The real drop comes back here, not to the group leader.
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), false, ""));
                            primaryDone.await();
                        });
                RatchetClient client =
                        client(primary).requestTimeout(Duration.ofSeconds(2)).build()) {
            DeleteImpact preview = client.admin().topics().previewDelete("t");
            assertEquals(3L, preview.topicId());
            DeleteImpact d = client.admin().topics().delete("t");
            assertEquals(3L, d.topicId());
            primaryDone.countDown();
            primary.done.get(5, TimeUnit.SECONDS);
            groupLeader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @SuppressWarnings("try") // closes the leader inside its try block on purpose
    void aLostLeaderFallsBackToThePrimaryNode() throws Exception {
        CountDownLatch primaryDone = new CountDownLatch(1);

        try (FakeServer leader =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), false, ""));
                        });
                FakeServer primary =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.TOPIC_DROP);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 4, leader.address().port(), "127.0.0.1")
                                            .encode());
                            // The leader is gone: the next drop comes back here, which now leads.
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    dropOk(expect(p, FrameType.TOPIC_DROP), false, ""));
                            primaryDone.await();
                        });
                RatchetClient client =
                        client(primary).connectTimeout(Duration.ofSeconds(2)).build()) {
            client.admin().topics().delete("t");
            leader.done.get(5, TimeUnit.SECONDS);
            leader.close();
            // Let the reader thread see the leader's close, so the client does not write to a dead
            // socket.
            Thread.sleep(300);
            client.admin().topics().delete("t");
            primaryDone.countDown();
        }
    }

    @Test
    void tooManyRedirectsIsAConnectionException() throws Exception {
        AtomicInteger primaryPort = new AtomicInteger();
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.ACL_CHANGE);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 1, primaryPort.get(), "127.0.0.1").encode());
                            finish.await();
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.ACL_CHANGE);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 1, b.address().port(), "127.0.0.1").encode());
                            finish.await();
                        });
                RatchetClient client = client(a).maxRedirects(1).build()) {
            primaryPort.set(a.address().port());
            AclChange change =
                    AclChange.from(TestValues.aclTable(1, Collections.<AclRule>emptyList()))
                            .removePrincipal("spiffe://example.org/x");
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> client.admin().acls().change(change));
            assertTrue(e.getMessage().contains("redirected more than 1"), e.getMessage());
            assertTrue(e.isRetryable());
            finish.countDown();
        }
    }

    @Test
    void noReplyTimesOutAndALateReplyIsDropped() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            int late = expect(p, FrameType.TOPIC_DROP);
                            int next = expect(p, FrameType.TOPIC_DROP);
                            assertNotEquals(late, next);
                            p.send(FrameType.TOPIC_DROP_OK, dropOk(late, false, ""));
                            p.send(FrameType.TOPIC_DROP_OK, dropOk(next, true, ""));
                        });
                RatchetClient client =
                        client(server).requestTimeout(Duration.ofMillis(300)).build()) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> client.admin().topics().delete("t"));
            assertTrue(e.getMessage().contains("outcome is unknown"), e.getMessage());
            // The late reply to the first drop must not answer the preview.
            DeleteImpact preview = client.admin().topics().previewDelete("t");
            assertEquals(3L, preview.topicId());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLostConnectionFailsTheRequestAndTheNextOneReconnects() throws Exception {
        try (FakeServer server =
                        server(
                                p -> {
                                    hello(p);
                                    expect(p, FrameType.TOPIC_DROP);
                                    // Close without an answer.
                                },
                                p -> {
                                    hello(p);
                                    p.send(
                                            FrameType.TOPIC_DROP_OK,
                                            dropOk(expect(p, FrameType.TOPIC_DROP), false, ""));
                                });
                RatchetClient client = client(server).build()) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> client.admin().topics().delete("t"));
            assertTrue(e.isRetryable());
            assertEquals(3L, client.admin().topics().delete("t").topicId());
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aWrongReplyTypeIsAProtocolError() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.ACL_OK,
                                    AclFrames.encodeOk(expect(p, FrameType.TOPIC_DROP), 1, 1));
                            p.read();
                        });
                RatchetClient client = client(server).build()) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> client.admin().topics().delete("t"));
            assertTrue(e.getMessage().contains("protocol error"), e.getMessage());
        }
    }

    @Test
    void aclListAndChange() throws Exception {
        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            int a = expect(p, FrameType.ACL_LIST);
                            p.send(
                                    FrameType.ACL_RULE,
                                    new AclFrames.Rule(
                                                    a,
                                                    6,
                                                    2,
                                                    0,
                                                    Protocol.ACL_PUBLISH | 0x40,
                                                    "spiffe://example.org/app/*",
                                                    "orders.*")
                                            .encode());
                            int b = expect(p, FrameType.ACL_LIST);
                            p.send(
                                    FrameType.ACL_RULE,
                                    new AclFrames.Rule(
                                                    b,
                                                    6,
                                                    2,
                                                    1,
                                                    Protocol.ACL_ADMIN | Protocol.ACL_MONITOR,
                                                    "spiffe://example.org/ops",
                                                    "*")
                                            .encode());
                            FakeServer.Peer.Frame change = p.read();
                            assertEquals(FrameType.ACL_CHANGE, change.type);
                            AclFrames.Change c = AclFrames.decodeChange(change.body);
                            assertEquals(6L, c.expectedVersion());
                            assertEquals(2, c.rows().size());
                            p.send(
                                    FrameType.ACL_OK,
                                    AclFrames.encodeOk(Protocol.requestId(change.body), 7, 99));
                        });
                RatchetClient client = client(server).build()) {
            AclTable table = client.admin().acls().list();
            assertEquals(6L, table.version());
            assertEquals(2, table.rules().size());
            AclRule first = table.rules().get(0);
            assertEquals("spiffe://example.org/app/*", first.principalPattern());
            assertEquals("orders.*", first.topicPattern());
            assertEquals(
                    EnumSet.of(AclAction.PUBLISH), first.actions()); // an unknown bit is left out
            assertEquals(
                    EnumSet.of(AclAction.ADMIN, AclAction.MONITOR), table.rules().get(1).actions());
            long version =
                    client.admin()
                            .acls()
                            .change(
                                    AclChange.from(table)
                                            .grant(
                                                    "spiffe://example.org/app/*",
                                                    "orders.*",
                                                    AclAction.CONSUME)
                                            .revoke(
                                                    "spiffe://example.org/ops",
                                                    "*",
                                                    AclAction.MONITOR));
            assertEquals(7L, version);
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void closedClientRefusesCalls() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server =
                server(p -> {
                    hello(p);
                    finish.await();
                })) {
            RatchetClient client = client(server).build();
            client.close();
            assertThrows(IllegalStateException.class, () -> client.admin().topics().list());
            client.close();
            finish.countDown();
        }
    }
}
