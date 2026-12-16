package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.BatchFrame;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ConsumeFrames;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Ping;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.SubscribeFrame;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SeekPosition;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.client.messaging.Subscription;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Subscriptions against fake servers: subscribe and its redirects and refusals, batches, acks,
 * seeks and the generation, a restart of delivery, the pushed end, resubscribing after a loss, and
 * close.
 *
 * <p>The client reads a connection on one thread, in order, and answers a {@code PING} there. So a
 * script that pushes frames and then gets its {@code PONG} back ({@link #sync}) knows the client has
 * handled every frame it pushed before.
 */
@Timeout(30)
@SuppressWarnings(
        "try") // the tests close clients and subscriptions inside try-with-resources on purpose
class SubscribeTest {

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

    private static FakeServer.Peer.Frame read(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return f;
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

    /** Reads a SUBSCRIBE of the BATCH form with start RESUME and answers it. */
    private static SubscribeFrame.Request subscribeOk(
            FakeServer.Peer p, long subscriptionId, long generation) throws IOException {
        return subscribeOk(p, subscriptionId, generation, SubscribeFrame.START_RESUME);
    }

    /** Reads a SUBSCRIBE of the BATCH form with this start and answers it. */
    private static SubscribeFrame.Request subscribeOk(
            FakeServer.Peer p, long subscriptionId, long generation, int start) throws IOException {
        SubscribeFrame.Request r = readSubscribe(p, start);
        p.send(
                FrameType.SUBSCRIBE_OK,
                new SubscribeFrame(r.requestId(), subscriptionId, generation, 0, 100, 1 << 20)
                        .encode());
        return r;
    }

    /** Reads a SUBSCRIBE of the BATCH form and checks its start. */
    private static SubscribeFrame.Request readSubscribe(FakeServer.Peer p, int start)
            throws IOException {
        SubscribeFrame.Request r = SubscribeFrame.decodeRequest(read(p, FrameType.SUBSCRIBE).body);
        assertEquals(SubscribeFrame.FORM_BATCH, r.form());
        assertEquals(start, r.start(), "start");
        return r;
    }

    private static SubscribeOptions start(SubscribeStart start) {
        return SubscribeOptions.builder().start(start).build();
    }

    /**
     * Pushes a BATCH of messages with these sequences; the value of each is its sequence as text.
     * {@link BatchFrame#REDELIVERED} in the flags marks every entry, as the server marks a batch it
     * sends again whole.
     */
    private static void batch(
            FakeServer.Peer p, long subscriptionId, long generation, int flags, long... sequences)
            throws IOException {
        List<BatchFrame.Entry> es = new ArrayList<>();

        for (long s : sequences) {
            es.add(
                    new BatchFrame.Entry(
                            s,
                            1733400000000000L + s,
                            flags & BatchFrame.REDELIVERED,
                            0,
                            MessageId.fromParts("m", Long.toString(s)).toBytes(),
                            Long.toString(s).getBytes(StandardCharsets.UTF_8)));
        }

        p.send(FrameType.BATCH, new BatchFrame(subscriptionId, generation, flags, 1, es).encode());
    }

    /** One message alone in its transaction, with extra flags. */
    private static BatchFrame.Entry entry(long sequence, int flags) {
        return new BatchFrame.Entry(
                sequence,
                1733400000000000L + sequence,
                flags | BatchFrame.TXN_FIRST | BatchFrame.TXN_LAST,
                0,
                MessageId.fromParts("m", Long.toString(sequence)).toBytes(),
                new byte[0]);
    }

    /** Returns once the client has handled every frame pushed before. */
    private static void sync(FakeServer.Peer p) throws IOException {
        p.send(FrameType.PING, Ping.encode(42));
        assertEquals(42, Ping.decode(read(p, FrameType.PONG).body));
    }

    /** Reads an ACK and checks it. */
    private static void ack(FakeServer.Peer p, long subscriptionId, long generation, long sequence)
            throws IOException {
        byte[] b = read(p, FrameType.ACK).body;
        assertEquals(subscriptionId, ConsumeFrames.subscriptionIdOf(b), "subscription id");
        assertEquals(generation, ConsumeFrames.ackGeneration(b), "generation");
        assertEquals(sequence, ConsumeFrames.ackSequence(b), "sequence");
    }

    private static byte[] error(int id, ErrorCode code) {
        return new ErrorFrame(id, WireErrorCodes.toWire(code)).encode();
    }

    private static List<Long> sequences(Batch b) {
        List<Long> out = new ArrayList<>();

        for (IncomingMessage d : b.messages()) {
            out.add(d.sequence());
        }

        return out;
    }

    private static void noBatch(Subscription s) {
        assertEquals(Optional.empty(), s.poll(Duration.ofMillis(200)));
    }

    @Test
    void ackToAcksASequenceInsideTheBatch() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1, 2, 3);
                                    ack(p, 5, 1, 2);
                                    ack(p, 5, 1, 3);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch b = sub.take();
            assertEquals(Arrays.asList(1L, 2L, 3L), sequences(b));
            assertThrows(IllegalArgumentException.class, () -> b.ackTo(0));
            assertThrows(IllegalArgumentException.class, () -> b.ackTo(4));
            b.ackTo(2);
            b.ackTo(3);
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void subscribeTakeAndAck() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    SubscribeFrame.Request r = subscribeOk(p, 5, 1);
                                    assertEquals("orders", r.topic());
                                    assertEquals("billing", r.name());
                                    assertEquals(250, r.batchMaxMessages());
                                    assertEquals(4096, r.batchMaxBytes());
                                    // Pushed at once after the answer: the client must keep it.
                                    batch(p, 5, 1, 0, 1, 2);
                                    ack(p, 5, 1, 2);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub =
                        client.subscribe(
                                "orders",
                                "billing",
                                SubscribeOptions.builder()
                                        .batchMaxMessages(250)
                                        .batchMaxBytes(4096)
                                        .build())) {
            assertEquals("orders", sub.topic());
            assertEquals("billing", sub.name());
            Batch b = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(b));
            IncomingMessage d = b.messages().get(0);
            assertEquals(MessageId.fromParts("m", "1"), d.messageId());
            assertArrayEquals("1".getBytes(StandardCharsets.UTF_8), d.value());
            assertEquals(Instant.ofEpochSecond(1733400000L, 1000L), d.commitTime());
            assertFalse(d.isRedelivered());
            b.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void eachMessageCarriesItsHeaders() throws Exception {
        Map<String, byte[]> headers = new LinkedHashMap<>();
        headers.put("Trace-Id", new byte[] {1, 2});
        headers.put("rr.hop", new byte[] {3});
        headers.put("empty", new byte[0]);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    List<BatchFrame.Entry> es =
                                            Arrays.asList(
                                                    new BatchFrame.Entry(
                                                            7,
                                                            1,
                                                            BatchFrame.TXN_FIRST,
                                                            0,
                                                            MessageId.fromParts("a").toBytes(),
                                                            headers,
                                                            new byte[] {9}),
                                                    new BatchFrame.Entry(
                                                            8,
                                                            1,
                                                            BatchFrame.TXN_LAST,
                                                            0,
                                                            MessageId.fromParts("b").toBytes(),
                                                            new byte[0]));
                                    p.send(
                                            FrameType.BATCH,
                                            new BatchFrame(5, 1, 0, 1, es).encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            List<IncomingMessage> ds = sub.take().messages();
            Map<String, byte[]> h = ds.get(0).headers();
            assertEquals(
                    Arrays.asList("Trace-Id", "rr.hop", "empty"),
                    Arrays.asList(h.keySet().toArray()),
                    "in the order sent, the broker's names included");
            assertArrayEquals(new byte[] {1, 2}, h.get("trace-id"));
            assertArrayEquals(new byte[] {3}, h.get("RR.HOP"));
            assertArrayEquals(new byte[0], h.get("empty"));
            assertArrayEquals(new byte[] {9}, ds.get(0).value());
            assertTrue(ds.get(0).toString().contains("headers=3"), ds.get(0).toString());
            assertTrue(ds.get(1).headers().isEmpty());
            assertThrows(UnsupportedOperationException.class, () -> h.remove("empty"));
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @ClientProtocol1
    void deliveryFlags() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    List<BatchFrame.Entry> es =
                                            Arrays.asList(
                                                    new BatchFrame.Entry(
                                                            7,
                                                            1,
                                                            BatchFrame.TXN_FIRST
                                                                    | BatchFrame.REDELIVERED,
                                                            3,
                                                            MessageId.fromParts("a").toBytes(),
                                                            new byte[0]),
                                                    new BatchFrame.Entry(
                                                            8,
                                                            1,
                                                            BatchFrame.TXN_LAST,
                                                            0,
                                                            MessageId.fromParts("b").toBytes(),
                                                            new byte[0]));
                                    p.send(
                                            FrameType.BATCH,
                                            new BatchFrame(5, 1, BatchFrame.REDELIVERED, 2, es)
                                                    .encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            List<IncomingMessage> ds = sub.take().messages();
            assertTrue(ds.get(0).isTransactionStart());
            assertFalse(ds.get(0).isTransactionEnd());
            assertEquals(3, ds.get(0).schemaVersion());
            assertFalse(ds.get(1).isTransactionStart());
            assertTrue(ds.get(1).isTransactionEnd());
            assertTrue(ds.get(0).isRedelivered(), "the entry's own flag");
            assertFalse(ds.get(1).isRedelivered(), "sent before and new in one batch");
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @ClientProtocol1
    void redeliveredIsReadFromEachEntryNotTheHead() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    // A server before 9fe9e03: the head alone, no entry marked.
                                    p.send(
                                            FrameType.BATCH,
                                            new BatchFrame(
                                                            5,
                                                            1,
                                                            BatchFrame.REDELIVERED,
                                                            2,
                                                            Arrays.asList(entry(1, 0), entry(2, 0)))
                                                    .encode());
                                    // An order the server does not send: a new message, then
                                    // one sent before.
                                    p.send(
                                            FrameType.BATCH,
                                            new BatchFrame(
                                                            5,
                                                            1,
                                                            0,
                                                            1,
                                                            Arrays.asList(
                                                                    entry(3, 0),
                                                                    entry(
                                                                            4,
                                                                            BatchFrame
                                                                                    .REDELIVERED)))
                                                    .encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            List<IncomingMessage> ds = sub.take().messages();
            assertFalse(ds.get(0).isRedelivered(), "the head flag is not the message's");
            assertFalse(ds.get(1).isRedelivered(), "the head flag is not the message's");
            ds = sub.take().messages();
            assertFalse(ds.get(0).isRedelivered());
            assertTrue(ds.get(1).isRedelivered(), "the second entry's own flag");
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void subscribeFollowsARedirect() throws Exception {
        try (FakeServer follower2 =
                        server(p -> {
                            hello(p);
                            subscribeOk(p, 9, 4);
                            batch(p, 9, 4, 0, 1);
                            ack(p, 9, 4, 1);
                            untilClosed(p);
                        });
                FakeServer leader =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    int id = Protocol.requestId(read(p, FrameType.SUBSCRIBE).body);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(
                                                            id,
                                                            3,
                                                            follower2.address().port(),
                                                            "127.0.0.1")
                                                    .encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(leader).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch b = sub.take();
            assertEquals(Arrays.asList(1L), sequences(b));
            b.ack();
            sub.close();
            follower2.done.get(5, TimeUnit.SECONDS);
            client.close();
            leader.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void subscribeStopsAtTheRedirectLimit() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    int id = Protocol.requestId(read(p, FrameType.SUBSCRIBE).body);
                                    p.send(
                                            FrameType.REDIRECT,
                                            new Redirect(id, 3, 7443, "127.0.0.1").encode());
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).maxRedirects(0).build()) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class, () -> client.subscribe("orders", "billing"));
            assertTrue(e.getMessage().contains("redirected more than 0 times"), e.getMessage());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRefusedSubscribeThrows() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    int id = Protocol.requestId(read(p, FrameType.SUBSCRIBE).body);
                                    p.send(FrameType.ERROR, error(id, ErrorCode.UNKNOWN_TOPIC));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build()) {
            ServerException e =
                    assertThrows(
                            ServerException.class, () -> client.subscribe("orders", "billing"));
            assertEquals(ErrorCode.UNKNOWN_TOPIC, e.errorCode());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    /** A subscription connection that refuses the SUBSCRIBE with this code. */
    private static FakeServer.Script refuseSubscribe(ErrorCode code, AtomicInteger refused) {
        return p -> {
            hello(p);
            int id = Protocol.requestId(read(p, FrameType.SUBSCRIBE).body);
            p.send(FrameType.ERROR, error(id, code));
            refused.incrementAndGet();
            untilClosed(p);
        };
    }

    @Test
    void aSubscribeRefusedWithNoLeaderOrBusyIsTriedAgain() throws Exception {
        AtomicInteger refused = new AtomicInteger();

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                refuseSubscribe(ErrorCode.NO_LEADER, refused),
                                refuseSubscribe(ErrorCode.BUSY, refused),
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1);
                                    ack(p, 5, 1, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            assertEquals(2, refused.get());
            Batch b = sub.take();
            assertEquals(Arrays.asList(1L), sequences(b));
            b.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aSubscribeStillRefusedAfterTheRequestTimeoutThrows() throws Exception {
        AtomicInteger refused = new AtomicInteger();
        FakeServer.Script[] scripts = new FakeServer.Script[21];
        scripts[0] = SubscribeTest::idle;
        Arrays.fill(scripts, 1, scripts.length, refuseSubscribe(ErrorCode.BUSY, refused));
        Duration timeout = Duration.ofMillis(400);

        // The server is not waited for: the client stops before it has used every script.
        try (FakeServer server = server(scripts);
                RatchetClient client = client(server).requestTimeout(timeout).build()) {
            long start = System.nanoTime();
            ServerException e =
                    assertThrows(
                            ServerException.class, () -> client.subscribe("orders", "billing"));
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            assertEquals(ErrorCode.BUSY, e.errorCode());
            assertTrue(e.isRetryable());
            assertTrue(refused.get() >= 2, "refused " + refused.get() + " times");
            assertTrue(took.compareTo(timeout) >= 0, "gave up after " + took);
        }
    }

    @Test
    void aSubscribeRefusedWithAnotherRetryableCodeThrowsAtOnce() throws Exception {
        AtomicInteger refused = new AtomicInteger();

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                refuseSubscribe(ErrorCode.NOT_CAUGHT_UP, refused));
                RatchetClient client = client(server).build()) {
            ServerException e =
                    assertThrows(
                            ServerException.class, () -> client.subscribe("orders", "billing"));
            assertEquals(ErrorCode.NOT_CAUGHT_UP, e.errorCode());
            assertEquals(1, refused.get());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void namesAreCheckedBeforeSending() throws Exception {
        try (FakeServer server = server(SubscribeTest::idle);
                RatchetClient client = client(server).build()) {
            char[] n = new char[SubscribeFrame.NAME_MAX + 1];
            Arrays.fill(n, 'a');
            assertThrows(
                    IllegalArgumentException.class,
                    () -> client.subscribe("orders", new String(n)));
            assertThrows(IllegalArgumentException.class, () -> client.subscribe("orders", "a b"));
            assertThrows(
                    IllegalArgumentException.class, () -> client.subscribe("__orders", "billing"));
            assertThrows(NullPointerException.class, () -> client.subscribe("orders", null));
            assertThrows(
                    NullPointerException.class, () -> client.subscribe("orders", "billing", null));
            client.close();
            assertThrows(IllegalStateException.class, () -> client.subscribe("orders", "billing"));
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void seekRaisesTheGenerationAndDropsOlderBatches() throws Exception {
        CountDownLatch synced = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1, 2);
                                    FakeServer.Peer.Frame f = read(p, FrameType.SEEK);
                                    assertEquals(5, ConsumeFrames.subscriptionIdOf(f.body));
                                    assertEquals(
                                            ConsumeFrames.SEEK_SEQUENCE,
                                            ConsumeFrames.seekKind(f.body));
                                    assertEquals(1, ConsumeFrames.seekValue(f.body));
                                    batch(p, 5, 1, 0, 3); // sent before the seek took effect
                                    p.send(
                                            FrameType.SEEK_OK,
                                            ConsumeFrames.seekOk(Protocol.requestId(f.body), 2, 0));
                                    batch(p, 5, 1, 0, 4); // late, of the old generation
                                    batch(p, 5, 2, 0, 1, 2);
                                    sync(p);
                                    synced.countDown();
                                    // The ack of the batch taken before the seek sends nothing.
                                    ack(p, 5, 2, 2);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch before = sub.take();
            sub.seek(SeekPosition.sequence(1));
            assertTrue(synced.await(5, TimeUnit.SECONDS));
            before.ack();
            Batch after = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(after));
            noBatch(sub);
            after.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRestartOfDeliveryReplacesWhatIsQueued() throws Exception {
        CountDownLatch synced = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1, 2);
                                    batch(p, 5, 1, 0, 3, 4);
                                    // The consumer got the lease back: delivery starts again at the
                                    // cursor.
                                    batch(p, 5, 1, BatchFrame.REDELIVERED, 1, 2);
                                    batch(p, 5, 1, 0, 3, 4);
                                    sync(p);
                                    synced.countDown();
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            assertTrue(synced.await(5, TimeUnit.SECONDS));
            Batch first = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(first));
            assertTrue(first.messages().get(0).isRedelivered(), "the batch of the restart");
            assertEquals(Arrays.asList(3L, 4L), sequences(sub.take()));
            noBatch(sub);
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRestartAtAHigherGenerationReplacesWhatIsQueuedAndOldAcksDoNothing() throws Exception {
        CountDownLatch taken = new CountDownLatch(1);
        CountDownLatch synced = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1, 2);
                                    batch(p, 5, 1, 0, 3, 4);
                                    assertTrue(taken.await(5, TimeUnit.SECONDS));
                                    // The server fenced this consumer and gave it the role again:
                                    // delivery starts again at the cursor, one generation higher,
                                    // with no SUBSCRIBE_OK.
                                    batch(p, 5, 2, 0, 1, 2);
                                    sync(p);
                                    synced.countDown();
                                    // The ack of the batch of generation 1 sends nothing.
                                    ack(p, 5, 2, 2);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch old = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(old));
            taken.countDown();
            assertTrue(synced.await(5, TimeUnit.SECONDS));
            old.ack();
            Batch again = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(again));
            noBatch(sub);
            again.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPushedTopicDeletedEndsTheSubscription() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    int id = Protocol.requestId(read(p, FrameType.SEEK).body);
                                    p.send(FrameType.ERROR, error(id, ErrorCode.BAD_REQUEST));
                                    p.send(FrameType.ERROR, error(0, ErrorCode.TOPIC_DELETED));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            ServerException refused =
                    assertThrows(ServerException.class, () -> sub.seek(SeekPosition.latest()));
            assertEquals(ErrorCode.BAD_REQUEST, refused.errorCode());
            SubscriptionEndedException e =
                    assertThrows(SubscriptionEndedException.class, sub::take);
            assertFalse(e.isRetryable());
            ServerException cause = assertInstanceOf(ServerException.class, e.getCause());
            assertEquals(ErrorCode.TOPIC_DELETED, cause.errorCode());
            assertThrows(SubscriptionEndedException.class, () -> sub.poll(Duration.ofMillis(10)));
            assertThrows(SubscriptionEndedException.class, () -> sub.seek(SeekPosition.earliest()));
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPushedTransientErrorSubscribesAgain() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    p.send(FrameType.ERROR, error(0, ErrorCode.NOT_CAUGHT_UP));
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 6, 3);
                                    batch(p, 6, 3, BatchFrame.REDELIVERED, 1);
                                    ack(p, 6, 3, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch b = sub.take();
            assertEquals(Arrays.asList(1L), sequences(b));
            assertTrue(b.messages().get(0).isRedelivered());
            b.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void earliestIsSentAtTheOpenAndAtAReconnect() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1, SubscribeFrame.START_EARLIEST);
                                    // The script ends: the socket closes under the client.
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 6, 1, SubscribeFrame.START_EARLIEST);
                                    batch(p, 6, 1, 0, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub =
                        client.subscribe("orders", "billing", start(SubscribeStart.EARLIEST))) {
            assertEquals(Arrays.asList(1L), sequences(sub.take()));
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void latestIsSentAtTheOpenAndAReconnectResumes() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1, SubscribeFrame.START_LATEST);
                                    // The script ends: the socket closes under the client.
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 6, 1, SubscribeFrame.START_RESUME);
                                    batch(p, 6, 1, 0, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub =
                        client.subscribe("orders", "billing", start(SubscribeStart.LATEST))) {
            assertEquals(Arrays.asList(1L), sequences(sub.take()));
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPushedCursorBehindRetentionEndsAResumeSubscription() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    p.send(
                                            FrameType.ERROR,
                                            error(0, ErrorCode.CURSOR_BEHIND_RETENTION));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            SubscriptionEndedException e =
                    assertThrows(SubscriptionEndedException.class, sub::take);
            assertEquals(
                    ErrorCode.CURSOR_BEHIND_RETENTION,
                    assertInstanceOf(ServerException.class, e.getCause()).errorCode());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPushedCursorBehindRetentionMovesAnEarliestSubscription() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1, SubscribeFrame.START_EARLIEST);
                                    p.send(
                                            FrameType.ERROR,
                                            error(0, ErrorCode.CURSOR_BEHIND_RETENTION));
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    // The server moves the cursor: a new generation.
                                    subscribeOk(p, 6, 2, SubscribeFrame.START_EARLIEST);
                                    batch(p, 6, 2, 0, 40);
                                    ack(p, 6, 2, 40);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub =
                        client.subscribe("orders", "billing", start(SubscribeStart.EARLIEST))) {
            Batch b = sub.take();
            assertEquals(Arrays.asList(40L), sequences(b));
            b.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLatestSubscriptionBehindRetentionResumesThenMovesAfterTheLastMessage() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1, SubscribeFrame.START_LATEST);
                                    p.send(
                                            FrameType.ERROR,
                                            error(0, ErrorCode.CURSOR_BEHIND_RETENTION));
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    SubscribeFrame.Request r =
                                            readSubscribe(p, SubscribeFrame.START_RESUME);
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    r.requestId(),
                                                    ErrorCode.CURSOR_BEHIND_RETENTION));
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 7, 2, SubscribeFrame.START_LATEST);
                                    batch(p, 7, 2, 0, 90);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub =
                        client.subscribe("orders", "billing", start(SubscribeStart.LATEST))) {
            assertEquals(Arrays.asList(90L), sequences(sub.take()));
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aResumeSubscriptionRefusedBehindRetentionAtAReconnectEnds() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    // The script ends: the socket closes under the client.
                                },
                                p -> {
                                    hello(p);
                                    SubscribeFrame.Request r =
                                            readSubscribe(p, SubscribeFrame.START_RESUME);
                                    p.send(
                                            FrameType.ERROR,
                                            error(
                                                    r.requestId(),
                                                    ErrorCode.CURSOR_BEHIND_RETENTION));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            SubscriptionEndedException e =
                    assertThrows(SubscriptionEndedException.class, sub::take);
            assertEquals(
                    ErrorCode.CURSOR_BEHIND_RETENTION,
                    assertInstanceOf(ServerException.class, e.getCause()).errorCode());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLostConnectionSubscribesAgainAndOldAcksDoNothing() throws Exception {
        CountDownLatch taken = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    batch(p, 5, 1, 0, 1, 2);
                                    assertTrue(taken.await(5, TimeUnit.SECONDS));
                                    // The script ends: the socket closes under the client.
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 9, 1);
                                    batch(p, 9, 1, BatchFrame.REDELIVERED, 1, 2);
                                    // Only the ack of the new batch arrives, with the new
                                    // subscription id.
                                    ack(p, 9, 1, 2);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Batch old = sub.take();
            taken.countDown();
            Batch again = sub.take();
            assertEquals(Arrays.asList(1L, 2L), sequences(again));
            assertTrue(again.messages().get(0).isRedelivered());
            old.ack();
            again.ack();
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRefusalWhileSubscribingAgainEndsIt() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    // The script ends: the socket closes under the client.
                                },
                                p -> {
                                    hello(p);
                                    int id = Protocol.requestId(read(p, FrameType.SUBSCRIBE).body);
                                    p.send(FrameType.ERROR, error(id, ErrorCode.DENIED));
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            SubscriptionEndedException e =
                    assertThrows(SubscriptionEndedException.class, sub::take);
            assertEquals(
                    ErrorCode.DENIED,
                    assertInstanceOf(ServerException.class, e.getCause()).errorCode());
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void seekWhileReconnectingIsRetryable() throws Exception {
        CountDownLatch resubscribing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                },
                                p -> {
                                    hello(p);
                                    read(p, FrameType.SUBSCRIBE);
                                    resubscribing.countDown();
                                    assertTrue(release.await(5, TimeUnit.SECONDS));
                                    // The answer never comes; the client gives up when it closes.
                                    untilClosed(p);
                                });
                RatchetClient client =
                        client(server).requestTimeout(Duration.ofSeconds(20)).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            assertTrue(resubscribing.await(5, TimeUnit.SECONDS));
            ConnectionException e =
                    assertThrows(ConnectionException.class, () -> sub.seek(SeekPosition.latest()));
            assertTrue(e.isRetryable());
            release.countDown();
            sub.close();
            assertThrows(SubscriptionEndedException.class, sub::take);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void closeWakesAWaitingTake() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            CompletableFuture<Throwable> waiting =
                    CompletableFuture.supplyAsync(() -> {
                        try {
                            sub.take();
                            return null;
                        } catch (RuntimeException e) {
                            return e;
                        }
                    });
            assertFalse(waiting.isDone());
            Thread.sleep(100);
            sub.close();
            assertInstanceOf(SubscriptionEndedException.class, waiting.get(5, TimeUnit.SECONDS));
            sub.close(); // a second close does nothing
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void takeWithATimeoutReturnsEmpty() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            long start = System.nanoTime();
            assertEquals(Optional.empty(), sub.poll(Duration.ofMillis(150)));
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(150));
            assertEquals(Optional.empty(), sub.poll(Duration.ZERO));
            assertEquals(Optional.empty(), sub.poll(Duration.ofMillis(-1)));
            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void closingTheClientEndsItsSubscriptions() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    untilClosed(p);
                                },
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 6, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription a = client.subscribe("orders", "billing");
                Subscription b = client.subscribe("orders", "audit")) {
            client.close();
            assertThrows(SubscriptionEndedException.class, a::take);
            assertThrows(SubscriptionEndedException.class, b::take);
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void anInterruptedTakeKeepsTheFlag() throws Exception {
        try (FakeServer server =
                        server(
                                SubscribeTest::idle,
                                p -> {
                                    hello(p);
                                    subscribeOk(p, 5, 1);
                                    untilClosed(p);
                                });
                RatchetClient client = client(server).build();
                Subscription sub = client.subscribe("orders", "billing")) {
            Thread.currentThread().interrupt();

            try {
                assertThrows(ConnectionException.class, sub::take);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }

            sub.close();
            client.close();
            server.done.get(5, TimeUnit.SECONDS);
        }
    }
}
