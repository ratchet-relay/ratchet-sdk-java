package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.Sample;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SubscribeFrame;
import com.ratchetrelay.client.internal.protocol.TopicDrop;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.Subscription;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The primary node, against fake servers: when it answers {@code NO_LEADER} to a request sent to it
 * as the primary, the next of the builder's nodes becomes the primary, so the caller's retry asks
 * another node. A node that lost its cluster group stays up and answers every such request so.
 * {@code BUSY} to a request for a topic's data group moves the primary too: a node that does not
 * have the group open answers it until it is repaired.
 */
@Timeout(30)
@SuppressWarnings(
        "try") // the tests close clients and sessions inside try-with-resources on purpose
class PrimaryNodeTest {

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

    private static RatchetClient.Builder client(FakeServer... servers) {
        RatchetClient.Builder b = RatchetClient.builder().tls(tls());

        for (FakeServer s : servers) {
            b.node(s.address().toString());
        }

        return b;
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    private static FakeServer.Peer.Frame read(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return f;
    }

    /** Reads a request of a type and returns its request id. */
    private static int expect(FakeServer.Peer p, int type) throws IOException {
        return Protocol.requestId(read(p, type).body);
    }

    /** Waits until the client closes the connection; any frame fails the script. */
    private static void untilClosed(FakeServer.Peer p) {
        try {
            FakeServer.Peer.Frame f = p.read();
            fail("unexpected " + FrameType.name(f.type));
        } catch (IOException expected) {
            // The client closed the connection.
        }
    }

    private static byte[] noLeader(int id) {
        return new ErrorFrame(id, WireErrorCodes.toWire(ErrorCode.NO_LEADER)).encode();
    }

    private static byte[] busy(int id) {
        return new ErrorFrame(id, WireErrorCodes.toWire(ErrorCode.BUSY)).encode();
    }

    private static void assertBusy(Runnable call) {
        ServerException e = assertThrows(ServerException.class, call::run);
        assertEquals(ErrorCode.BUSY, e.errorCode());
        assertTrue(e.isRetryable());
    }

    private static void beginOk(FakeServer.Peer p) throws IOException {
        p.send(FrameType.BEGIN_OK, TxnFrames.encodeBeginOk(expect(p, FrameType.BEGIN), 30000));
    }

    private static void publishAndCommit(FakeServer.Peer p) throws IOException {
        PublishFrame.Request r = PublishFrame.decode(read(p, FrameType.PUBLISH).body);
        p.send(
                FrameType.PUBLISH_OK,
                PublishFrame.encodeOk(r.requestId, new byte[r.messages.size()]));
        p.send(FrameType.COMMIT_OK, TxnFrames.encodeCommitOk(expect(p, FrameType.COMMIT), 77));
    }

    private static OutgoingMessage message() {
        return OutgoingMessage.of(
                MessageId.fromParts("m", "1"), "hello".getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] dropOk(int id) {
        return new TopicDrop(id, false, false, 5, 3, 2, 10, 4096, 1, 0, 1, 0, 0, 0, "").encode();
    }

    private static void dropRefused(FakeServer.Peer p) throws IOException {
        p.send(FrameType.ERROR, noLeader(expect(p, FrameType.TOPIC_DROP)));
    }

    private static void drop(FakeServer.Peer p) throws IOException {
        p.send(FrameType.TOPIC_DROP_OK, dropOk(expect(p, FrameType.TOPIC_DROP)));
    }

    private static void assertNoLeader(Runnable call) {
        ServerException e = assertThrows(ServerException.class, call::run);
        assertEquals(ErrorCode.NO_LEADER, e.errorCode());
        assertTrue(e.isRetryable());
    }

    @Test
    void aPrimaryWithNoLeaderGivesWayToTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            drop(p);
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            dropRefused(p);
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            // Thrown as before: the SDK does not try again by itself.
            assertNoLeader(() -> client.admin().topics().delete("t"));
            // The retry goes to the next node.
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void theLastNodeGivesWayToTheFirstOnItsOpenConnection() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            dropRefused(p);
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            dropRefused(p);
                            // Back to the first node, on the connection it already has.
                            drop(p);
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            assertNoLeader(() -> client.admin().topics().delete("t"));
            assertNoLeader(() -> client.admin().topics().delete("t"));
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSingleNodeStaysThePrimary() throws Exception {
        try (FakeServer a =
                        server(p -> {
                            hello(p);
                            dropRefused(p);
                            drop(p);
                            untilClosed(p);
                        });
                RatchetClient client = client(a).build()) {
            assertNoLeader(() -> client.admin().topics().delete("t"));
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSubscribeRefusedWithNoLeaderByThePrimaryIsTriedOnTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            SubscribeFrame.Request r =
                                    SubscribeFrame.decodeRequest(read(p, FrameType.SUBSCRIBE).body);
                            p.send(
                                    FrameType.SUBSCRIBE_OK,
                                    new SubscribeFrame(r.requestId(), 5, 1, 0, 100, 1 << 20)
                                            .encode());
                            untilClosed(p);
                        });
                FakeServer a =
                        server(
                                p -> {
                                    hello(p);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    p.send(
                                            FrameType.ERROR,
                                            noLeader(expect(p, FrameType.SUBSCRIBE)));
                                    untilClosed(p);
                                });
                // A connect to the first node again would hang in its handshake (its scripts are
                // used up) until this timeout, then fall through to the next node: the time shows
                // it.
                RatchetClient client =
                        client(a, b).connectTimeout(Duration.ofSeconds(20)).build()) {
            long start = System.nanoTime();
            Subscription sub = client.subscribe("orders", "billing");
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(took.compareTo(Duration.ofSeconds(5)) < 0, "subscribed after " + took);
            sub.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBeginRefusedWithNoLeaderByThePrimaryIsSentToTheNextNode() throws Exception {
        OutgoingMessage m =
                OutgoingMessage.of(
                        MessageId.fromParts("m", "1"), "hello".getBytes(StandardCharsets.UTF_8));

        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            FakeServer.Peer.Frame f = read(p, FrameType.BEGIN);
                            p.send(
                                    FrameType.BEGIN_OK,
                                    TxnFrames.encodeBeginOk(Protocol.requestId(f.body), 30000));
                            PublishFrame.Request r =
                                    PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                            p.send(
                                    FrameType.PUBLISH_OK,
                                    PublishFrame.encodeOk(
                                            r.requestId, new byte[r.messages.size()]));
                            FakeServer.Peer.Frame c = read(p, FrameType.COMMIT);
                            p.send(
                                    FrameType.COMMIT_OK,
                                    TxnFrames.encodeCommitOk(Protocol.requestId(c.body), 77));
                            untilClosed(p);
                        });
                FakeServer a =
                        server(
                                p -> {
                                    hello(p);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    p.send(FrameType.ERROR, noLeader(expect(p, FrameType.BEGIN)));
                                    // The session drops this connection.
                                    untilClosed(p);
                                });
                RatchetClient client = client(a, b).build();
                Session session = client.openSession()) {
            session.begin();
            assertNoLeader(() -> session.publish("orders", Collections.singletonList(m)));
            session.begin();
            session.publish("orders", Collections.singletonList(m));
            session.commit();
            session.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSampleRefusedWithBusyByThePrimaryIsSentToTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.SAMPLE);
                            p.send(
                                    FrameType.SAMPLE_OK,
                                    new Sample(id, false, 0, 0, 0, 0, null, null).encode());
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.ERROR, busy(expect(p, FrameType.SAMPLE)));
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            // Thrown as before: the SDK does not try again by itself.
            assertBusy(() -> client.admin().topics().sample("orders"));
            assertTrue(client.admin().topics().sample("orders").isEmpty());
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPreviewRefusedWithBusyByThePrimaryIsSentToTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.TOPIC_DROP);
                            p.send(
                                    FrameType.TOPIC_DROP_OK,
                                    new TopicDrop(
                                                    id, true, false, 5, 3, 2, 10, 4096, 1, 0, 1, 0,
                                                    0, 0, "")
                                            .encode());
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.ERROR, busy(expect(p, FrameType.TOPIC_DROP)));
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            assertBusy(() -> client.admin().topics().previewDelete("t"));
            client.admin().topics().previewDelete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aDeleteRefusedWithBusyStaysOnThePrimary() throws Exception {
        try (FakeServer b = server(PrimaryNodeTest::untilClosed);
                FakeServer a =
                        server(p -> {
                            hello(p);
                            // A change goes to the cluster leader: BUSY from it is "try later".
                            p.send(FrameType.ERROR, busy(expect(p, FrameType.TOPIC_DROP)));
                            drop(p);
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            assertBusy(() -> client.admin().topics().delete("t"));
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSubscribeRefusedWithBusyByThePrimaryIsTriedOnTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            SubscribeFrame.Request r =
                                    SubscribeFrame.decodeRequest(read(p, FrameType.SUBSCRIBE).body);
                            p.send(
                                    FrameType.SUBSCRIBE_OK,
                                    new SubscribeFrame(r.requestId(), 5, 1, 0, 100, 1 << 20)
                                            .encode());
                            untilClosed(p);
                        });
                FakeServer a =
                        server(
                                p -> {
                                    hello(p);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    p.send(FrameType.ERROR, busy(expect(p, FrameType.SUBSCRIBE)));
                                    untilClosed(p);
                                });
                // As in the NO_LEADER test: a second connect to the first node would hang until
                // this timeout.
                RatchetClient client =
                        client(a, b).connectTimeout(Duration.ofSeconds(20)).build()) {
            long start = System.nanoTime();
            Subscription sub = client.subscribe("orders", "billing");
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(took.compareTo(Duration.ofSeconds(5)) < 0, "subscribed after " + took);
            sub.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBeginRefusedWithBusyByThePrimaryIsSentToTheNextNode() throws Exception {
        OutgoingMessage m = message();

        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            beginOk(p);
                            publishAndCommit(p);
                            untilClosed(p);
                        });
                FakeServer a =
                        server(
                                p -> {
                                    hello(p);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    p.send(FrameType.ERROR, busy(expect(p, FrameType.BEGIN)));
                                    // The session drops this connection.
                                    untilClosed(p);
                                });
                RatchetClient client = client(a, b).build();
                Session session = client.openSession()) {
            session.begin();
            assertBusy(() -> session.publish("orders", Collections.singletonList(m)));
            session.begin();
            session.publish("orders", Collections.singletonList(m));
            session.commit();
            session.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBeginRefusedWithBusyByARedirectTargetAsksThePrimaryAgain() throws Exception {
        OutgoingMessage m = message();

        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            p.send(FrameType.ERROR, busy(expect(p, FrameType.BEGIN)));
                            // The session drops this connection, and forgets this node as the
                            // leader of the topic's group.
                            untilClosed(p);
                        });
                FakeServer a =
                        server(
                                p -> {
                                    hello(p);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    int id = expect(p, FrameType.BEGIN);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(id, 4, b.address().port(), "127.0.0.1")
                                                    .encode());
                                    untilClosed(p);
                                },
                                p -> {
                                    // Still the primary: the busy node was not it.
                                    hello(p);
                                    beginOk(p);
                                    publishAndCommit(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(a, b).build();
                Session session = client.openSession()) {
            session.begin();
            assertBusy(() -> session.publish("orders", Collections.singletonList(m)));
            session.begin();
            session.publish("orders", Collections.singletonList(m));
            session.commit();
            session.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }
}
