package com.ratchetrelay.client.internal.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.protocol.ClientHello;
import com.ratchetrelay.client.internal.protocol.ClientProtocol1;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Ping;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests {@link Connection} against a fake TLS server.
 */
@Timeout(30)
class ConnectionTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final ServerHello HELLO =
            new ServerHello(1, 0, 42L, 1048576L, 8454144L, 16777216L, 1000L, 30000L, 16L);

    /** Records what the reader thread hands over. */
    static final class Recorder implements FrameHandler {
        final BlockingQueue<FakeServer.Peer.Frame> frames = new ArrayBlockingQueue<>(16);
        final CountDownLatch closed = new CountDownLatch(1);
        final AtomicReference<RatchetException> cause = new AtomicReference<>();
        volatile int closeCalls;

        @Override
        public void onFrame(Connection connection, int type, byte[] body) {
            frames.add(new FakeServer.Peer.Frame(type, body));
        }

        @Override
        public void onClosed(Connection connection, RatchetException why) {
            closeCalls++;
            cause.set(why);
            closed.countDown();
        }
    }

    private static SSLContext client() {
        return TestTls.context("client", "nodes-ca");
    }

    private static SSLContext node(String leaf) {
        return TestTls.context(leaf, "clients-ca");
    }

    /** Reads the client hello and answers with the hello. */
    private static void hello(FakeServer.Peer p) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.CLIENT_HELLO, f.type);
        assertArrayEquals(ClientHello.encode(1, 0), f.body);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    @Test
    @ClientProtocol1
    void handshakeHelloPingAndFrames() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            FakeServer.Peer.Frame f = p.read();
                            assertEquals(FrameType.CLIENT_HELLO, f.type);
                            // A PING before SERVER_HELLO is answered too.
                            p.send(FrameType.PING, Ping.encode(5L));
                            FakeServer.Peer.Frame pong = p.read();
                            assertEquals(FrameType.PONG, pong.type);
                            assertEquals(5L, Ping.decode(pong.body));
                            p.send(FrameType.SERVER_HELLO, HELLO.encode());

                            // The client pings: echo it.
                            FakeServer.Peer.Frame ping = p.read();
                            assertEquals(FrameType.PING, ping.type);
                            p.send(FrameType.PONG, ping.body);

                            // The reader thread answers a PING after the hello.
                            p.send(FrameType.PING, Ping.encode(-7L));
                            FakeServer.Peer.Frame pong2 = p.read();
                            assertEquals(FrameType.PONG, pong2.type);
                            assertEquals(-7L, Ping.decode(pong2.body));

                            // A stray PONG is dropped; any other frame goes to the handler.
                            p.send(FrameType.PONG, Ping.encode(99L));
                            p.send(FrameType.HEALTH_OK, new byte[12]);
                            finish.await();
                        })) {
            Recorder rec = new Recorder();

            try (Connection c =
                    Connection.open(
                            server.address(), client(), ServerIdentity.anyNode(), TIMEOUT, rec)) {
                assertEquals(42L, c.serverHello().sessionId());
                assertEquals(30000L, c.serverHello().transactionTimeoutMillis());
                assertTrue(c.ping(TIMEOUT).toNanos() > 0);
                FakeServer.Peer.Frame f = rec.frames.poll(5, TimeUnit.SECONDS);
                assertEquals(FrameType.HEALTH_OK, f.type);
                assertTrue(c.isOpen());
                finish.countDown();
                server.done.get(5, TimeUnit.SECONDS);
                // The script ended, so the server closed the socket: the reader sees the end.
                assertTrue(rec.closed.await(5, TimeUnit.SECONDS));
                ConnectionException lost =
                        assertInstanceOf(ConnectionException.class, rec.cause.get());
                assertEquals(ConnectionException.Failure.CLOSED, lost.failure());
                assertEquals(Optional.of(server.address()), lost.dialed());
                assertEquals(Optional.of(server.address()), lost.advertised());
                assertFalse(c.isOpen());
                assertThrows(
                        ConnectionException.class, () -> c.send(FrameType.HEALTH, new byte[4]));
            }

            assertEquals(1, rec.closeCalls);
        }
    }

    @Test
    void closeByTheClientReportsNoCause() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            hello(p);
                            finish.await();
                        })) {
            Recorder rec = new Recorder();
            Connection c =
                    Connection.open(
                            server.address(), client(), ServerIdentity.anyNode(), TIMEOUT, rec);
            c.close();
            c.close();
            assertTrue(rec.closed.await(5, TimeUnit.SECONDS));
            assertNull(rec.cause.get());
            assertEquals(1, rec.closeCalls);
            assertThrows(ConnectionException.class, () -> c.ping(TIMEOUT));
            finish.countDown();
        }
    }

    @Test
    void errorOnHelloIsAServerException() throws Exception {
        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            p.read();
                            p.send(FrameType.ERROR, new ErrorFrame(0, 6).encode());
                        })) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertEquals(ErrorCode.BUSY, e.errorCode());
            assertEquals(6, e.rawCode());
            assertTrue(e.isRetryable());
        }
    }

    @Test
    @ClientProtocol1
    void otherProtocolVersionIsRefused() throws Exception {
        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            p.read();
                            p.send(
                                    FrameType.SERVER_HELLO,
                                    new ServerHello(2, 0, 1L, 1L, 1L, 1L, 1L, 1L, 1L).encode());
                        })) {
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertTrue(e.getMessage().contains("protocol 2"), e.getMessage());
            assertEquals(ConnectionException.Failure.PROTOCOL, e.failure());
            assertEquals(Optional.of(server.address()), e.dialed());
        }
    }

    @Test
    void serverOutsideNodePathIsRefused() throws Exception {
        try (FakeServer server = new FakeServer(node("not-node"), p -> p.read())) {
            TlsException e =
                    assertThrows(
                            TlsException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertTrue(
                    e.getMessage().contains("spiffe://example.org/service/rogue"), e.getMessage());
        }
    }

    @Test
    void patternPinsTheTrustDomain() throws Exception {
        // The default takes a node of any domain.
        try (FakeServer server = new FakeServer(node("other-domain-node"), ConnectionTest::hello)) {
            Connection.open(
                            server.address(),
                            client(),
                            ServerIdentity.anyNode(),
                            TIMEOUT,
                            new Recorder())
                    .close();
        }

        try (FakeServer server = new FakeServer(node("other-domain-node"), p -> p.read())) {
            assertThrows(
                    TlsException.class,
                    () ->
                            Connection.open(
                                    server.address(),
                                    client(),
                                    ServerIdentity.pattern("spiffe://example.org/node/*"),
                                    TIMEOUT,
                                    new Recorder()));
        }

        try (FakeServer server = new FakeServer(node("node"), ConnectionTest::hello)) {
            Connection.open(
                            server.address(),
                            client(),
                            ServerIdentity.pattern("spiffe://example.org/node/127.0.0.1:7443"),
                            TIMEOUT,
                            new Recorder())
                    .close();
        }
    }

    @Test
    void untrustedServerCaIsRefused() throws Exception {
        NodeAddress advertised = NodeAddress.of("n1.example", 7443);

        try (FakeServer server = new FakeServer(node("untrusted-node"), p -> p.read())) {
            TlsException e =
                    assertThrows(
                            TlsException.class,
                            () ->
                                    Connection.open(
                                            advertised,
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertEquals(Optional.of(server.address()), e.dialed());
            assertEquals(Optional.of(advertised), e.advertised());
        }
    }

    @Test
    void refusedClientCertificateIsATlsException() throws Exception {
        // The server trusts another CA for clients.
        try (FakeServer server =
                new FakeServer(TestTls.context("node", "other-ca"), p -> p.read())) {
            TlsException e =
                    assertThrows(
                            TlsException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertEquals(Optional.of(server.address()), e.dialed());
            assertEquals(Optional.of(server.address()), e.advertised());
        }
    }

    /** Like rrd: the server ends the handshake, then closes without a frame. */
    @Test
    void closeAfterHandshakeIsATlsException() throws Exception {
        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            p.socket.startHandshake();
                            p.socket.setSoLinger(true, 0);
                        })) {
            TlsException e =
                    assertThrows(
                            TlsException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            TIMEOUT,
                                            new Recorder()));
            assertTrue(e.getMessage().contains("refused"), e.getMessage());
            assertFalse(e.isRetryable());
        }
    }

    @Test
    void tls12ServerIsRefused() throws Exception {
        try (FakeServer server =
                new FakeServer(
                        TestTls.context("node", "clients-ca", "TLSv1.2"),
                        p -> p.read(),
                        new String[] {"TLSv1.2"})) {
            assertThrows(
                    TlsException.class,
                    () ->
                            Connection.open(
                                    server.address(),
                                    client(),
                                    ServerIdentity.anyNode(),
                                    TIMEOUT,
                                    new Recorder()));
        }
    }

    @Test
    void silentServerTimesOut() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            p.read();
                            finish.await();
                        })) {
            long start = System.nanoTime();
            ConnectionException e =
                    assertThrows(
                            ConnectionException.class,
                            () ->
                                    Connection.open(
                                            server.address(),
                                            client(),
                                            ServerIdentity.anyNode(),
                                            Duration.ofMillis(500),
                                            new Recorder()));
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
            assertEquals(ConnectionException.Failure.TIMED_OUT, e.failure());
            assertEquals(Optional.of(server.address()), e.dialed());
            assertTrue(ms >= 400 && ms < 4000, "took " + ms + " ms");
            finish.countDown();
        }
    }

    @Test
    void closedPortIsAConnectionException() throws Exception {
        int port;

        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }

        NodeAddress advertised = NodeAddress.of("n1.example", 7443);
        NodeAddress dialed = NodeAddress.of("127.0.0.1", port);
        ConnectionException e =
                assertThrows(
                        ConnectionException.class,
                        () ->
                                Connection.open(
                                        advertised,
                                        dialed,
                                        client(),
                                        ServerIdentity.anyNode(),
                                        TIMEOUT,
                                        new Recorder()));
        assertTrue(e.isRetryable());
        assertEquals(ConnectionException.Failure.REFUSED, e.failure());
        assertInstanceOf(ConnectException.class, e.getCause());
        assertEquals(Optional.of(dialed), e.dialed());
        assertEquals(Optional.of(advertised), e.advertised());
    }

    @Test
    void aHostThatDoesNotResolveIsAnUnknownHost() {
        // The top-level domain "invalid" never resolves (RFC 2606).
        NodeAddress dialed = NodeAddress.of("no-such-node.invalid", 7443);
        ConnectionException e =
                assertThrows(
                        ConnectionException.class,
                        () ->
                                Connection.open(
                                        dialed,
                                        client(),
                                        ServerIdentity.anyNode(),
                                        TIMEOUT,
                                        new Recorder()));
        assertEquals(ConnectionException.Failure.UNKNOWN_HOST, e.failure());
        assertInstanceOf(UnknownHostException.class, e.getCause());
        assertEquals(Optional.of(dialed), e.dialed());
        assertEquals(Optional.of(dialed), e.advertised());
    }

    @Test
    void corruptFrameAfterHelloClosesWithACause() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server =
                new FakeServer(
                        node("node"),
                        p -> {
                            hello(p);
                            byte[] bad =
                                    com.ratchetrelay.client.internal.protocol.FrameCodec.encode(
                                            FrameType.HEALTH_OK, new byte[12]);
                            bad[bad.length - 1] ^= 1;
                            p.out.write(bad);
                            p.out.flush();
                            finish.await();
                        })) {
            Recorder rec = new Recorder();
            Connection c =
                    Connection.open(
                            server.address(), client(), ServerIdentity.anyNode(), TIMEOUT, rec);
            assertTrue(rec.closed.await(5, TimeUnit.SECONDS));
            assertTrue(rec.cause.get().getMessage().contains("CRC"), rec.cause.get().getMessage());
            ConnectionException corrupt =
                    assertInstanceOf(ConnectionException.class, rec.cause.get());
            assertEquals(ConnectionException.Failure.PROTOCOL, corrupt.failure());
            assertEquals(Optional.of(server.address()), corrupt.dialed());
            assertFalse(c.isOpen());
            assertTrue(rec.frames.isEmpty());
            finish.countDown();
        }
    }
}
