package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ConnectionException.Failure;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.HealthFrames;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The addresses and the kind of failure on {@link ConnectionException} and {@link TlsException},
 * and what a {@link ConnectionListener} hears.
 */
@Timeout(30)
class ConnectionFailureTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);

    private static final NodeAddress LEADER = NodeAddress.of("leader.example.org", 7443);

    /** Records every call, as text: the two addresses and, for a failure, its class. */
    private static final class Dials implements ConnectionListener {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<RatchetException> causes = new CopyOnWriteArrayList<>();

        @Override
        public void connected(NodeAddress advertised, NodeAddress dialed) {
            calls.add("connected " + advertised + " " + dialed);
        }

        @Override
        public void failed(NodeAddress advertised, NodeAddress dialed, RatchetException cause) {
            calls.add(
                    "failed " + advertised + " " + dialed + " " + cause.getClass().getSimpleName());
            causes.add(cause);
        }
    }

    private static FakeServer server(FakeServer.Script first, FakeServer.Script... more)
            throws IOException {
        return new FakeServer(TestTls.context("node", "clients-ca"), first, more);
    }

    private static TlsConfig tls() {
        return TlsConfig.fromPem(
                TestTls.file("client.pem"),
                TestTls.file("client.key"),
                TestTls.file("nodes-ca.pem"));
    }

    private static RatchetClient.Builder builder(NodeAddress... nodes) {
        RatchetClient.Builder b = RatchetClient.builder().tls(tls());

        for (NodeAddress n : nodes) {
            b.node(n.toString());
        }

        return b;
    }

    private static void hello(FakeServer.Peer p) throws IOException {
        assertEquals(FrameType.CLIENT_HELLO, p.read().type);
        p.send(FrameType.SERVER_HELLO, HELLO.encode());
    }

    private static int expect(FakeServer.Peer p, int type) throws IOException {
        FakeServer.Peer.Frame f = p.read();
        assertEquals(FrameType.name(type), FrameType.name(f.type));
        return Protocol.requestId(f.body);
    }

    /** A loopback address where nothing listens. */
    private static NodeAddress closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return NodeAddress.of("127.0.0.1", s.getLocalPort());
        }
    }

    @Test
    void aRedirectToAnAddressThatRefusesNamesBothAddresses() throws Exception {
        NodeAddress closed = closedPort();
        CountDownLatch primaryDone = new CountDownLatch(1);
        Dials dials = new Dials();

        try (FakeServer primary =
                        server(p -> {
                            hello(p);
                            p.send(
                                    FrameType.REDIRECT,
                                    new Redirect(
                                                    expect(p, FrameType.TOPIC_DROP),
                                                    4,
                                                    LEADER.port(),
                                                    LEADER.host())
                                            .encode());
                            primaryDone.await();
                        });
                RatchetClient client =
                        builder(primary.address())
                                .addressResolver(a -> a.equals(LEADER) ? closed : a)
                                .connectionListener(dials)
                                .build()) {
            try {
                ConnectionException e =
                        assertThrows(
                                ConnectionException.class,
                                () -> client.admin().topics().delete("t"));
                assertEquals(Failure.REFUSED, e.failure());
                assertInstanceOf(ConnectException.class, e.getCause());
                assertEquals(Optional.of(LEADER), e.advertised());
                assertEquals(Optional.of(closed), e.dialed());
                assertTrue(e.isRetryable());
                assertEquals(
                        List.of(
                                "connected " + primary.address() + " " + primary.address(),
                                "failed " + LEADER + " " + closed + " ConnectionException"),
                        dials.calls);
                assertSame(e, dials.causes.get(0));
            } finally {
                primaryDone.countDown();
            }
        }
    }

    @Test
    void noNodeOfAListNamesNoAddressAndKeepsEveryFailure() throws Exception {
        NodeAddress first = closedPort();
        NodeAddress second = closedPort();
        Dials dials = new Dials();
        ConnectionException e =
                assertThrows(
                        ConnectionException.class,
                        () -> builder(first, second).connectionListener(dials).build());

        assertEquals(Failure.OTHER, e.failure());
        assertFalse(e.dialed().isPresent());
        assertFalse(e.advertised().isPresent());
        Throwable[] each = e.getSuppressed();
        assertEquals(2, each.length);
        assertSame(each[1], e.getCause());

        // The builder's nodes are tried from a start that moves, so compare as a set.
        assertEquals(
                java.util.Set.of(Optional.of(first), Optional.of(second)),
                java.util.Set.of(
                        ((ConnectionException) each[0]).dialed(),
                        ((ConnectionException) each[1]).dialed()));
        assertEquals(Failure.REFUSED, ((ConnectionException) each[0]).failure());
        assertEquals(0, each[0].getSuppressed().length);
        assertEquals(2, dials.calls.size());
        assertTrue(dials.calls.get(0).startsWith("failed "), dials.calls.toString());
    }

    @Test
    void theOnlyNodeOfAListIsItsOwnFailure() throws Exception {
        NodeAddress closed = closedPort();
        ConnectionException e =
                assertThrows(ConnectionException.class, () -> builder(closed).build());
        assertEquals(Failure.REFUSED, e.failure());
        assertEquals(Optional.of(closed), e.dialed());
        assertEquals(Optional.of(closed), e.advertised());
    }

    @Test
    void aLostConnectionIsClosedAndTheNextDialIsReportedAgain() throws Exception {
        Dials dials = new Dials();

        try (FakeServer node =
                        server(
                                p -> {
                                    hello(p);
                                    // Reads the request and ends: the connection closes.
                                    expect(p, FrameType.HEALTH);
                                },
                                p -> {
                                    hello(p);
                                    p.send(
                                            FrameType.HEALTH_OK,
                                            new HealthFrames(
                                                            expect(p, FrameType.HEALTH),
                                                            NodeRow.STATE_OK,
                                                            0)
                                                    .encode());
                                });
                RatchetClient client = builder(node.address()).connectionListener(dials).build()) {
            ConnectionException lost =
                    assertThrows(
                            ConnectionException.class,
                            () -> client.cluster().nodes().health(node.address()));
            assertEquals(Failure.CLOSED, lost.failure());
            assertEquals(Optional.of(node.address()), lost.dialed());
            assertEquals(Optional.of(node.address()), lost.advertised());

            assertEquals(HealthState.OK, client.cluster().nodes().health(node.address()).state());
            String connected = "connected " + node.address() + " " + node.address();
            assertEquals(List.of(connected, connected), dials.calls);
        }
    }

    @Test
    void aRequestWithNoReplyInTimeIsTimedOut() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer node =
                        server(p -> {
                            hello(p);
                            expect(p, FrameType.HEALTH);
                            finish.await();
                        });
                RatchetClient client =
                        builder(node.address()).requestTimeout(Duration.ofMillis(300)).build()) {
            try {
                ConnectionException e =
                        assertThrows(
                                ConnectionException.class,
                                () -> client.cluster().nodes().health(node.address()));
                assertEquals(Failure.TIMED_OUT, e.failure());
                assertEquals(Optional.of(node.address()), e.dialed());
            } finally {
                finish.countDown();
            }
        }
    }

    @Test
    void aRefusalAtTheHelloAndATlsFailureReachTheListener() throws Exception {
        Dials dials = new Dials();

        try (FakeServer refusing =
                server(p -> {
                    assertEquals(FrameType.CLIENT_HELLO, p.read().type);
                    p.send(
                            FrameType.ERROR,
                            new ErrorFrame(0, WireErrorCodes.toWire(ErrorCode.DENIED)).encode());
                })) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () -> builder(refusing.address()).connectionListener(dials).build());
            assertEquals(ErrorCode.DENIED, e.errorCode());
            assertSame(e, dials.causes.get(0));
        }

        // A node whose certificate the client's CA did not sign.
        try (FakeServer untrusted =
                new FakeServer(TestTls.context("untrusted-node", "clients-ca"), p -> p.read())) {
            TlsException e =
                    assertThrows(
                            TlsException.class,
                            () -> builder(untrusted.address()).connectionListener(dials).build());
            assertEquals(Optional.of(untrusted.address()), e.dialed());
            assertEquals(Optional.of(untrusted.address()), e.advertised());
            assertSame(e, dials.causes.get(1));
        }

        assertEquals(2, dials.calls.size());
        assertTrue(dials.calls.get(0).endsWith(" ServerException"), dials.calls.toString());
        assertTrue(dials.calls.get(1).endsWith(" TlsException"), dials.calls.toString());
    }

    @Test
    void aListenerThatThrowsIsIgnored() throws Exception {
        NodeAddress closed = closedPort();
        CountDownLatch finish = new CountDownLatch(1);
        ConnectionListener throwing =
                new ConnectionListener() {
                    @Override
                    public void connected(NodeAddress advertised, NodeAddress dialed) {
                        throw new IllegalStateException("from connected");
                    }

                    @Override
                    public void failed(
                            NodeAddress advertised, NodeAddress dialed, RatchetException cause) {
                        throw new IllegalStateException("from failed");
                    }
                };

        try (FakeServer node =
                        server(p -> {
                            hello(p);
                            finish.await();
                        });
                RatchetClient client =
                        builder(node.address()).connectionListener(throwing).build()) {
            try {
                ConnectionException e =
                        assertThrows(
                                ConnectionException.class,
                                () -> client.cluster().nodes().health(closed));
                assertEquals(Failure.REFUSED, e.failure());
            } finally {
                finish.countDown();
            }
        }
    }

    @Test
    void aListenerWithNoMethodsDoesNothing() {
        ConnectionListener none = new ConnectionListener() {};
        none.connected(LEADER, LEADER);
        none.failed(LEADER, LEADER, new ConnectionException("x"));
        assertEquals(Failure.OTHER, new ConnectionException("x").failure());
        assertFalse(new TlsException("x").dialed().isPresent());
    }
}
