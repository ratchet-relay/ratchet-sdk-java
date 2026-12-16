package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RejectedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TransactionLostException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.ExtRejected;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.TransactionId;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Publishing against fake servers: {@code send} with no reply and its redirects, sessions and the
 * ways a transaction ends, and the decisions of prepared transactions.
 */
@Timeout(30)
@SuppressWarnings(
        "try") // the tests close clients and sessions inside try-with-resources on purpose
class MessagingTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);
    private static final byte[] TXN_ID = {2, 0, 0, (byte) 0x80, 8, 7, 6, 5, 4, 3, 2, 1};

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

    /** Reads a request of a type. */
    private static FakeServer.Peer.Frame read(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return f;
    }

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

    /** The main connection of the client: the hello, then nothing until the client closes. */
    private static void idle(FakeServer.Peer p) throws IOException {
        hello(p);
        untilClosed(p);
    }

    private static byte[] error(int id, ErrorCode code) {
        return new ErrorFrame(id, WireErrorCodes.toWire(code)).encode();
    }

    private static OutgoingMessage message(String text) {
        return OutgoingMessage.of(MessageId.fromParts(text), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void begin(FakeServer.Peer p, String topic) throws IOException {
        FakeServer.Peer.Frame f = read(p, FrameType.BEGIN);
        assertEquals(topic, TxnFrames.decodeBeginTopic(f.body));
        p.send(FrameType.BEGIN_OK, TxnFrames.encodeBeginOk(Protocol.requestId(f.body), 30000));
    }

    /** Reads a PUBLISH in the transaction and answers every message OK. */
    private static PublishFrame.Request publishOk(FakeServer.Peer p) throws IOException {
        PublishFrame.Request r = PublishFrame.decode(read(p, FrameType.PUBLISH).body);
        assertEquals(PublishFrame.MODE_IN_TXN, r.mode);
        assertEquals(PublishFrame.ACK_COMMIT, r.ack);
        p.send(
                FrameType.PUBLISH_OK,
                PublishFrame.encodeOk(r.requestId, new byte[r.messages.size()]));
        return r;
    }

    private static void commitOk(FakeServer.Peer p) throws IOException {
        FakeServer.Peer.Frame f = read(p, FrameType.COMMIT);
        assertArrayEquals(new byte[12], TxnFrames.decodeRef(f.body), "the open transaction");
        p.send(FrameType.COMMIT_OK, TxnFrames.encodeCommitOk(Protocol.requestId(f.body), 77));
    }

    private static void rollbackOk(FakeServer.Peer p) throws IOException {
        FakeServer.Peer.Frame f = read(p, FrameType.ROLLBACK);
        assertArrayEquals(new byte[12], TxnFrames.decodeRef(f.body), "the open transaction");
        p.send(FrameType.ROLLBACK_OK, TxnFrames.encodeRollbackOk(Protocol.requestId(f.body)));
    }

    @Test
    void sendPublishesAloneWithNoReply() throws Exception {
        OutgoingMessage m = message("one");

        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            PublishFrame.Request r =
                                    PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                            assertEquals(PublishFrame.MODE_ALONE, r.mode);
                            assertEquals(PublishFrame.ACK_NONE, r.ack);
                            assertEquals(Arrays.asList("orders"), r.topics);
                            assertEquals(Arrays.asList(m), r.messages);
                            untilClosed(p);
                        });
                RatchetClient client = client(server).build()) {
            client.send("orders", m);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void sendFollowsARedirectAndRemembersTheLeader() throws Exception {
        OutgoingMessage first = message("first");
        OutgoingMessage second = message("second");
        CountDownLatch resent = new CountDownLatch(1);

        try (FakeServer leader =
                        server(p -> {
                            hello(p);
                            assertEquals(
                                    Arrays.asList(first),
                                    PublishFrame.decode(read(p, FrameType.PUBLISH).body).messages);
                            resent.countDown();
                            assertEquals(
                                    Arrays.asList(second),
                                    PublishFrame.decode(read(p, FrameType.PUBLISH).body).messages);
                            untilClosed(p);
                        });
                FakeServer follower =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.PUBLISH);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 3, leader.address().port(), "127.0.0.1")
                                            .encode());
                            untilClosed(p); // the second message goes straight to the leader
                        });
                RatchetClient client = client(follower).build()) {
            client.send("orders", first);
            assertTrue(
                    resent.await(10, TimeUnit.SECONDS),
                    "the redirected message reached the leader");
            client.send("orders", second);
            client.close();
            leader.done.get(5, TimeUnit.SECONDS);
            follower.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void sendDropsAMessagePastTheRedirectLimit() throws Exception {
        AtomicInteger leaderConnections = new AtomicInteger();
        CountDownLatch redirected = new CountDownLatch(1);

        try (FakeServer leader =
                        server(p -> {
                            leaderConnections.incrementAndGet();
                            idle(p);
                        });
                FakeServer follower =
                        server(p -> {
                            hello(p);
                            int id = expect(p, FrameType.PUBLISH);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(id, 3, leader.address().port(), "127.0.0.1")
                                            .encode());
                            redirected.countDown();
                            untilClosed(p);
                        });
                RatchetClient client = client(follower).maxRedirects(0).build()) {
            client.send("orders", message("lost"));
            assertTrue(redirected.await(5, TimeUnit.SECONDS));
            Thread.sleep(300);
            assertEquals(0, leaderConnections.get(), "no resend past the limit");
            client.close();
            follower.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void sendCarriesTheHeadersInTheirOrder() throws Exception {
        Map<String, byte[]> headers = new LinkedHashMap<>();
        headers.put("trace-id", new byte[] {1});
        headers.put("Tenant", new byte[0]);
        OutgoingMessage m = OutgoingMessage.of(MessageId.fromParts("h"), new byte[] {7}, headers);

        try (FakeServer server =
                        server(p -> {
                            hello(p);
                            PublishFrame.Request r =
                                    PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                            assertEquals(Arrays.asList(m), r.messages);
                            assertEquals(
                                    Arrays.asList("trace-id", "Tenant"),
                                    Arrays.asList(r.messages.get(0).headers().keySet().toArray()));
                            untilClosed(p);
                        });
                RatchetClient client = client(server).build()) {
            client.send("orders", m);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    /** 8 headers of 512 bytes, named h0 to h7, or h0 to h6 and h7x with {@code oneMore}. */
    private static Map<String, byte[]> fullHeaders(boolean oneMore) {
        Map<String, byte[]> headers = new LinkedHashMap<>();

        for (int i = 0; i < 8; i++) {
            headers.put("h" + i + (oneMore && i == 7 ? "x" : ""), new byte[512]);
        }

        return headers;
    }

    @Test
    void headerBytesCountInTheFrameNotInTheMessageSize() throws Exception {
        // A value of the largest size with 8 headers of 512 bytes: 4146 header bytes.
        OutgoingMessage full =
                OutgoingMessage.of(MessageId.fromParts("a"), new byte[100], fullHeaders(false));
        OutgoingMessage oneByteMore =
                OutgoingMessage.of(MessageId.fromParts("b"), new byte[100], fullHeaders(true));
        long frame = PublishFrame.FIXED + PublishFrame.messageBytes(6, full);
        assertEquals(PublishFrame.FIXED + 1 + 6 + 32 + 2 + 8 * (4 + 2 + 512) + 8 + 100, frame);
        // The largest message is 100 bytes, and a frame holds exactly one such message.
        ServerHello hello = new ServerHello(1, 0, 9L, 100L, frame, 0xFFFFFFFFL, 1000L, 30000L, 16L);
        FakeServer.Script helloSmall =
                p -> {
                    assertEquals(FrameType.CLIENT_HELLO, p.read().type);
                    p.send(FrameType.SERVER_HELLO, hello.encode());
                };

        try (FakeServer server =
                        server(
                                p -> {
                                    helloSmall.run(p);
                                    PublishFrame.Request r =
                                            PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                                    assertEquals(Arrays.asList(full), r.messages);
                                    untilClosed(p);
                                },
                                p -> {
                                    helloSmall.run(p);
                                    begin(p, "orders");
                                    assertEquals(
                                            Arrays.asList(full), publishOk(p).messages, "first");
                                    assertEquals(
                                            Arrays.asList(full), publishOk(p).messages, "second");
                                    commitOk(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build()) {
            client.send("orders", full);
            IllegalArgumentException tooLarge =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> client.send("orders", oneByteMore));
            assertTrue(tooLarge.getMessage().contains("does not fit in a frame"));

            try (Session session = client.openSession()) {
                session.begin();
                assertThrows(
                        IllegalArgumentException.class,
                        () -> session.publish("orders", Arrays.asList(full, oneByteMore)));
                assertEquals(
                        Arrays.asList(PublishResult.PUBLISHED, PublishResult.PUBLISHED),
                        session.publish("orders", Arrays.asList(full, full)),
                        "one request each: the headers fill the frame");
                session.commit();
            }

            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void sendChecksTheMessageBeforeItSends() throws Exception {
        try (FakeServer server = server(MessagingTest::idle);
                RatchetClient client = client(server).build()) {
            OutgoingMessage big =
                    OutgoingMessage.of(
                            MessageId.random(), new byte[(int) HELLO.maxMessageBytes() + 1]);
            assertThrows(IllegalArgumentException.class, () -> client.send("orders", big));
            assertThrows(
                    IllegalArgumentException.class, () -> client.send("bad name", message("x")));
            assertThrows(NullPointerException.class, () -> client.send("orders", null));
            client.close();
            assertThrows(IllegalStateException.class, () -> client.send("orders", message("x")));
            assertThrows(IllegalStateException.class, client::openSession);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSessionCommitsOnItsOwnConnection() throws Exception {
        OutgoingMessage a = message("a");

        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    PublishFrame.Request r =
                                            PublishFrame.decode(read(p, FrameType.PUBLISH).body);
                                    assertEquals(Arrays.asList(a, a), r.messages);
                                    p.send(
                                            FrameType.PUBLISH_OK,
                                            PublishFrame.encodeOk(
                                                    r.requestId,
                                                    new byte[] {
                                                        PublishFrame.STATUS_OK,
                                                        PublishFrame.STATUS_CONFLICT
                                                    }));
                                    commitOk(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            assertFalse(session.isInTransaction());
            session.begin();
            assertTrue(session.isInTransaction());
            assertEquals(
                    Arrays.asList(PublishResult.PUBLISHED, PublishResult.DUPLICATE),
                    session.publish("orders", Arrays.asList(a, a)));
            session.commit();
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void beginFollowsTheRedirectAndTheTopicStaysWithItsLeader() throws Exception {
        CountDownLatch sessionDone = new CountDownLatch(1);

        try (FakeServer leader =
                        server(
                                p -> {
                                    // The session connection: two transactions.
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    commitOk(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    rollbackOk(p);
                                    sessionDone.countDown();
                                    untilClosed(p);
                                },
                                p -> {
                                    // The shared connection of send(): the topic's leader is known
                                    // by now.
                                    hello(p);
                                    assertEquals(
                                            Arrays.asList("orders"),
                                            PublishFrame.decode(read(p, FrameType.PUBLISH).body)
                                                    .topics);
                                    untilClosed(p);
                                });
                FakeServer seed =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    int id = expect(p, FrameType.BEGIN);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(
                                                            id,
                                                            5,
                                                            leader.address().port(),
                                                            "127.0.0.1")
                                                    .encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(seed).build()) {
            try (Session session = client.openSession()) {
                session.begin();
                assertEquals(PublishResult.PUBLISHED, session.publish("orders", message("1")));
                session.commit();
                session.begin();
                session.publish("orders", message("2"));
                session.rollback();
                assertFalse(session.isInTransaction());
                assertTrue(sessionDone.await(5, TimeUnit.SECONDS));
            }

            client.send("orders", message("3"));
            client.close();
            leader.done.get(5, TimeUnit.SECONDS);
            seed.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRedirectInTheTransactionLosesIt() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    int id = expect(p, FrameType.PUBLISH);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(id, 6, 7443, "elsewhere.example.org")
                                                    .encode());
                                    untilClosed(p); // the session closes the connection: the server
                                    // drops what it staged
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            TransactionLostException e =
                    assertThrows(
                            TransactionLostException.class,
                            () -> session.publish("orders", message("a")));
            assertTrue(e.isRetryable());
            assertFalse(session.isInTransaction());
            assertThrows(IllegalStateException.class, session::commit);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void txnAbortedLosesTheTransactionAndTheConnectionStays() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    expect(p, FrameType.PUBLISH),
                                                    ErrorCode.TXN_ABORTED));
                                    // The same connection takes the next transaction.
                                    begin(p, "orders");
                                    publishOk(p);
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    expect(p, FrameType.COMMIT),
                                                    ErrorCode.TXN_ABORTED));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            TransactionLostException e =
                    assertThrows(
                            TransactionLostException.class,
                            () -> session.publish("orders", message("a")));
            assertTrue(e.getMessage().contains("transaction timeout"), e.getMessage());
            assertFalse(session.isInTransaction());

            session.begin();
            session.publish("orders", message("a"));
            assertThrows(TransactionLostException.class, session::commit);
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void anExtensionRefusalEndsTheTransaction() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    int id = expect(p, FrameType.PUBLISH);
                                    p.send(
                                            FrameType.EXT_REJECTED,
                                            new ExtRejected(
                                                            id,
                                                            0x80000007L,
                                                            "rr_protobuf",
                                                            "field 3: wrong wire type")
                                                    .encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            RejectedException e =
                    assertThrows(
                            RejectedException.class, () -> session.publish("orders", message("a")));
            assertEquals("rr_protobuf", e.extension());
            assertEquals(0x80000007L, e.code());
            assertEquals("field 3: wrong wire type", e.text());
            assertFalse(e.isRetryable());
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aServerRefusalEndsTheTransaction() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    expect(p, FrameType.PUBLISH),
                                                    ErrorCode.TXN_GROUPS));
                                    // A refused BEGIN ends it too.
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    expect(p, FrameType.BEGIN),
                                                    ErrorCode.UNKNOWN_TOPIC));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            session.publish("orders", message("a"));
            ServerException e =
                    assertThrows(
                            ServerException.class, () -> session.publish("audit", message("b")));
            assertEquals(ErrorCode.TXN_GROUPS, e.errorCode());
            assertFalse(session.isInTransaction());

            session.begin();
            ServerException unknown =
                    assertThrows(
                            ServerException.class, () -> session.publish("gone", message("c")));
            assertEquals(ErrorCode.UNKNOWN_TOPIC, unknown.errorCode());
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aCommitWithNoReplyHasAnUnknownOutcome() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    expect(p, FrameType.COMMIT);
                                    // The node goes away before it answers.
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            session.publish("orders", message("a"));
            ConnectionException e = assertThrows(ConnectionException.class, session::commit);
            assertTrue(e.getMessage().contains("outcome is unknown"), e.getMessage());
            assertFalse(session.isInTransaction());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLostConnectionBeforeTheCommitLosesTheTransaction() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    expect(p, FrameType.PUBLISH);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            TransactionLostException e =
                    assertThrows(
                            TransactionLostException.class,
                            () -> session.publish("orders", message("a")));
            assertTrue(e.getCause() instanceof ConnectionException);
            assertFalse(session.isInTransaction());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBusyCommitIsRetryableAndRollsBack() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    p.send(
                                            FrameType.ERROR,
                                            error(expect(p, FrameType.COMMIT), ErrorCode.BUSY));
                                    // The server may still hold it: the session discards it.
                                    rollbackOk(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            session.publish("orders", message("a"));
            ServerException e = assertThrows(ServerException.class, session::commit);
            assertEquals(ErrorCode.BUSY, e.errorCode());
            assertTrue(e.isRetryable());
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void prepareThenDecideFromTheClient() throws Exception {
        try (FakeServer server =
                        server(
                                p -> {
                                    hello(p);
                                    FakeServer.Peer.Frame commit = read(p, FrameType.COMMIT);
                                    assertArrayEquals(TXN_ID, TxnFrames.decodeRef(commit.body));
                                    p.send(
                                            FrameType.COMMIT_OK,
                                            TxnFrames.encodeCommitOk(
                                                    Protocol.requestId(commit.body), 90));
                                    FakeServer.Peer.Frame rollback = read(p, FrameType.ROLLBACK);
                                    assertArrayEquals(TXN_ID, TxnFrames.decodeRef(rollback.body));
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    Protocol.requestId(rollback.body),
                                                    ErrorCode.TXN_COMMITTED));
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    p.send(
                                            FrameType.PREPARE_OK,
                                            TxnFrames.encodePrepareOk(
                                                    expect(p, FrameType.PREPARE), TXN_ID));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build()) {
            TransactionId id;

            try (Session session = client.openSession()) {
                session.begin();
                session.publish("orders", message("a"));
                id = session.prepare();
                assertFalse(session.isInTransaction());
            }

            assertEquals("020000800807060504030201", id.toString());
            client.commitPrepared(TransactionId.parse(id.toString()));
            ServerException e =
                    assertThrows(ServerException.class, () -> client.rollbackPrepared(id));
            assertEquals(ErrorCode.TXN_COMMITTED, e.errorCode());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void closeRollsBackAnOpenTransaction() throws Exception {
        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    publishOk(p);
                                    rollbackOk(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build()) {
            Session session = client.openSession();
            session.begin();
            session.publish("orders", message("a"));
            session.close();
            session.close();
            assertThrows(IllegalStateException.class, session::begin);
            assertThrows(IllegalStateException.class, session::rollback);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void stateRules() throws Exception {
        try (FakeServer server = server(MessagingTest::idle);
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            assertThrows(
                    IllegalStateException.class, () -> session.publish("orders", message("a")));
            assertThrows(IllegalStateException.class, session::commit);
            assertThrows(IllegalStateException.class, session::prepare);
            session.rollback(); // nothing open: nothing to do

            session.begin();
            assertThrows(IllegalStateException.class, session::begin);
            assertThrows(IllegalStateException.class, session::prepare, "nothing published yet");
            assertTrue(session.isInTransaction());
            assertEquals(0, session.publish("orders", new ArrayList<OutgoingMessage>()).size());
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            session.publish(
                                    "orders",
                                    OutgoingMessage.of(
                                            MessageId.random(),
                                            new byte[(int) HELLO.maxMessageBytes() + 1])));
            assertTrue(
                    session.isInTransaction(),
                    "a message refused before it was sent changes nothing");
            session.commit(); // nothing published: no request, so no session connection either
            assertFalse(session.isInTransaction());
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @ClientProtocol1
    void aLongListGoesIn512MessageRequests() throws Exception {
        List<OutgoingMessage> messages = new ArrayList<>();

        for (int i = 0; i < 1000; i++) {
            messages.add(message("m" + i));
        }

        AtomicInteger seen = new AtomicInteger();

        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    PublishFrame.Request first = publishOk(p);
                                    PublishFrame.Request second = publishOk(p);
                                    assertEquals(512, first.messages.size());
                                    assertEquals(488, second.messages.size());
                                    assertEquals(messages.get(512), second.messages.get(0));
                                    seen.set(first.messages.size() + second.messages.size());
                                    commitOk(p);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Session session = client.openSession()) {
            session.begin();
            List<PublishResult> results = session.publish("orders", messages);
            assertEquals(1000, results.size());
            session.commit();
            session.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
            assertEquals(1000, seen.get());
        }
    }

    @Test
    void aStuckPublishTimesOutAndLosesTheTransaction() throws Exception {
        CountDownLatch release = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                MessagingTest::idle,
                                p -> {
                                    hello(p);
                                    begin(p, "orders");
                                    expect(p, FrameType.PUBLISH);
                                    release.await(10, TimeUnit.SECONDS);
                                });
                RatchetClient client =
                        client(server).requestTimeout(Duration.ofMillis(300)).build();
                Session session = client.openSession()) {
            session.begin();
            TransactionLostException e =
                    assertThrows(
                            TransactionLostException.class,
                            () -> session.publish("orders", message("a")));
            assertTrue(e.getMessage().contains("no reply"), e.getMessage());
            assertFalse(session.isInTransaction());
            release.countDown();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }
}
