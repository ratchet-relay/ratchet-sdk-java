package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TransactionLostException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.BatchFrame;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SubscribeFrame;
import com.ratchetrelay.client.internal.protocol.TopicDrop;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.Subscription;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A node that stops, against fake servers: it answers {@code STOPPING} to the hello, to a request
 * and, at the end of its drain, to each subscription. The refusal is retryable, and the client's
 * next request, connection or subscribe goes to another node.
 */
@Timeout(30)
@SuppressWarnings(
        "try") // the tests close clients and sessions inside try-with-resources on purpose
class StoppingTest {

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

    private static byte[] stopping(int id) {
        return new ErrorFrame(id, WireErrorCodes.toWire(ErrorCode.STOPPING)).encode();
    }

    private static void assertStopping(Runnable call) {
        ServerException e = assertThrows(ServerException.class, call::run);
        assertEquals(ErrorCode.STOPPING, e.errorCode());
        assertTrue(e.isRetryable());
    }

    private static void drop(FakeServer.Peer p) throws IOException {
        int id = expect(p, FrameType.TOPIC_DROP);
        p.send(
                FrameType.TOPIC_DROP_OK,
                new TopicDrop(id, false, false, 5, 3, 2, 10, 4096, 1, 0, 1, 0, 0, 0, "").encode());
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

    private static void subscribeOk(FakeServer.Peer p) throws IOException {
        SubscribeFrame.Request r = SubscribeFrame.decodeRequest(read(p, FrameType.SUBSCRIBE).body);
        p.send(
                FrameType.SUBSCRIBE_OK,
                new SubscribeFrame(r.requestId(), 5, 1, 0, 100, 1 << 20).encode());
    }

    private static OutgoingMessage message() {
        return OutgoingMessage.of(
                MessageId.fromParts("m", "1"), "hello".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theCodeIsKnownAndRetryable() {
        ServerException e =
                new ServerException(
                        WireErrorCodes.fromWire(WireErrorCodes.toWire(ErrorCode.STOPPING)),
                        WireErrorCodes.toWire(ErrorCode.STOPPING),
                        "x");
        assertEquals(ErrorCode.STOPPING, e.errorCode());
        assertTrue(e.isRetryable());
    }

    @Test
    void aHelloRefusedWithStoppingTriesTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            drop(p);
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            p.read();
                            p.send(FrameType.ERROR, stopping(0));
                        });
                RatchetClient client = client(a, b).build()) {
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRequestRefusedWithStoppingSendsTheNextRequestToTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            drop(p);
                            untilClosed(p);
                        });
                FakeServer a =
                        server(p -> {
                            hello(p);
                            // A change for the cluster leader: unlike BUSY, STOPPING moves on.
                            p.send(FrameType.ERROR, stopping(expect(p, FrameType.TOPIC_DROP)));
                            untilClosed(p);
                        });
                RatchetClient client = client(a, b).build()) {
            // Thrown: the SDK does not try again by itself.
            assertStopping(() -> client.admin().topics().delete("t"));
            client.admin().topics().delete("t");
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBeginRefusedWithStoppingIsSentToTheNextNode() throws Exception {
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
                                    p.send(FrameType.ERROR, stopping(expect(p, FrameType.BEGIN)));
                                    // The session drops this connection.
                                    untilClosed(p);
                                });
                RatchetClient client = client(a, b).build();
                Session session = client.openSession()) {
            session.begin();
            assertStopping(() -> session.publish("orders", Collections.singletonList(m)));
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
    void aCommitRefusedWithStoppingLosesTheTransaction() throws Exception {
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
                                    beginOk(p);
                                    PublishFrame.Request r =
                                            PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                                    p.send(
                                            FrameType.PUBLISH_OK,
                                            PublishFrame.encodeOk(
                                                    r.requestId, new byte[r.messages.size()]));
                                    p.send(FrameType.ERROR, stopping(expect(p, FrameType.COMMIT)));
                                    // The session drops this connection: the node discards the
                                    // transaction.
                                    untilClosed(p);
                                });
                RatchetClient client = client(a, b).build();
                Session session = client.openSession()) {
            session.begin();
            session.publish("orders", Collections.singletonList(m));
            TransactionLostException e =
                    assertThrows(TransactionLostException.class, session::commit);
            assertTrue(e.isRetryable());
            ServerException cause = assertInstanceOf(ServerException.class, e.getCause());
            assertEquals(ErrorCode.STOPPING, cause.errorCode());
            assertTrue(!session.isInTransaction());
            // The new transaction goes to the next node: the stopping one is no longer the
            // topic's leader nor the primary.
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
    void aSubscribeRefusedWithStoppingIsTriedOnTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            subscribeOk(p);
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
                                            stopping(expect(p, FrameType.SUBSCRIBE)));
                                    untilClosed(p);
                                });
                // A connect to the first node again would hang in its handshake (its scripts are
                // used up) until this timeout: the time shows that the retry went elsewhere.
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
    void aSubscriptionStoppedWithStoppingSubscribesAgainOnTheNextNode() throws Exception {
        try (FakeServer b =
                        server(p -> {
                            hello(p);
                            subscribeOk(p);
                            p.send(
                                    FrameType.BATCH,
                                    new BatchFrame(
                                                    5,
                                                    1,
                                                    0,
                                                    1,
                                                    Collections.singletonList(
                                                            new BatchFrame.Entry(
                                                                    1,
                                                                    1733400000000001L,
                                                                    0,
                                                                    0,
                                                                    MessageId.fromParts("m", "1")
                                                                            .toBytes(),
                                                                    "1"
                                                                            .getBytes(
                                                                                    StandardCharsets
                                                                                            .UTF_8))))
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
                                    subscribeOk(p);
                                    // The end of the drain: request id 0 stops the subscription.
                                    p.send(FrameType.ERROR, stopping(0));
                                    untilClosed(p);
                                });
                RatchetClient client =
                        client(a, b).connectTimeout(Duration.ofSeconds(20)).build()) {
            Subscription sub = client.subscribe("orders", "billing");
            // Not ended: the message comes from the next node.
            Optional<Batch> batch = sub.poll(Duration.ofSeconds(10));
            assertTrue(batch.isPresent(), "no batch after the node stopped");
            assertEquals(1, batch.get().messages().size());
            sub.close();
            client.close();
            a.done.get(5, TimeUnit.SECONDS);
            b.done.get(5, TimeUnit.SECONDS);
        }
    }
}
