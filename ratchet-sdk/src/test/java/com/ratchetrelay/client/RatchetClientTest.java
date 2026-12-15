package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.net.FakeServer;
import com.ratchetrelay.client.internal.net.TestTls;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The builder, and {@link RatchetClient#serverLimits()} against fake servers.
 */
@Timeout(30)
class RatchetClientTest {

    private static final ServerHello HELLO =
            new ServerHello(1, 0, 9L, 1048576L, 8454144L, 0xFFFFFFFFL, 1000L, 30000L, 16L);

    private static TlsConfig tls() {
        return TlsConfig.fromPem(
                TestTls.file("client.pem"),
                TestTls.file("client.key"),
                TestTls.file("nodes-ca.pem"));
    }

    private static FakeServer helloServer(CountDownLatch finish) throws IOException {
        return new FakeServer(
                TestTls.context("node", "clients-ca"),
                p -> {
                    assertEquals(FrameType.CLIENT_HELLO, p.read().type);
                    p.send(FrameType.SERVER_HELLO, HELLO.encode());
                    // An unexpected frame is dropped with a warning; the client stays usable.
                    p.send(FrameType.HEALTH_OK, new byte[12]);
                    finish.await();
                });
    }

    private static String closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return "127.0.0.1:" + s.getLocalPort();
        }
    }

    @Test
    void buildConnectsAndExposesTheLimits() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server = helloServer(finish);
                RatchetClient client =
                        RatchetClient.builder()
                                .node(server.address().toString())
                                .tls(tls())
                                .build()) {
            ServerLimits limits = client.serverLimits();
            assertEquals(1048576L, limits.maxMessageBytes());
            assertEquals(8454144L, limits.maxFrameBytes());
            assertEquals(0xFFFFFFFFL, limits.transactionMaxBytes());
            assertEquals(1000L, limits.transactionMaxMessages());
            assertEquals(Duration.ofSeconds(30), limits.transactionTimeout());
            assertEquals(limits, client.serverLimits());
            finish.countDown();
        }
    }

    @Test
    void aDownNodeIsSkipped() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer server = helloServer(finish);
                RatchetClient client =
                        RatchetClient.builder()
                                .node(closedPort())
                                .node(server.address().host(), server.address().port())
                                .tls(tls())
                                .connectTimeout(Duration.ofSeconds(5))
                                .build()) {
            assertEquals(1000L, client.serverLimits().transactionMaxMessages());
            finish.countDown();
        }
    }

    @Test
    void allNodesDownIsAConnectionException() throws Exception {
        String a = closedPort();
        String b = closedPort();
        ConnectionException e =
                assertThrows(
                        ConnectionException.class,
                        () -> RatchetClient.builder().node(a).node(b).tls(tls()).build());
        assertTrue(e.getMessage().contains(a) && e.getMessage().contains(b), e.getMessage());
        assertTrue(e.isRetryable());
    }

    @Test
    void aTlsFailureStopsAtTheFirstNode() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer rogue =
                        new FakeServer(TestTls.context("not-node", "clients-ca"), p -> p.read());
                FakeServer good = helloServer(finish)) {
            assertThrows(
                    TlsException.class,
                    () ->
                            RatchetClient.builder()
                                    .node(rogue.address().toString())
                                    .node(good.address().toString())
                                    .tls(tls())
                                    .build());
            finish.countDown();
        }
    }

    @Test
    void aRetryableRefusalTriesTheNextNode() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);

        try (FakeServer busy =
                        new FakeServer(
                                TestTls.context("node", "clients-ca"),
                                p -> {
                                    p.read();
                                    p.send(
                                            FrameType.ERROR,
                                            new ErrorFrame(0, 26).encode()); // NOT_ACCEPTING
                                });
                FakeServer good = helloServer(finish);
                RatchetClient client =
                        RatchetClient.builder()
                                .node(busy.address().toString())
                                .node(good.address().toString())
                                .tls(tls())
                                .build()) {
            assertEquals(30000L, client.serverLimits().transactionTimeout().toMillis());
            finish.countDown();
        }
    }

    @Test
    void aFinalRefusalIsThrown() throws Exception {
        try (FakeServer server =
                new FakeServer(
                        TestTls.context("node", "clients-ca"),
                        p -> {
                            p.read();
                            p.send(FrameType.ERROR, new ErrorFrame(0, 2).encode()); // DENIED
                        })) {
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () ->
                                    RatchetClient.builder()
                                            .node(server.address().toString())
                                            .tls(tls())
                                            .build());
            assertEquals(com.ratchetrelay.client.exception.ErrorCode.DENIED, e.errorCode());
        }
    }

    @Test
    void builderChecksItsInput() {
        assertThrows(IllegalStateException.class, () -> RatchetClient.builder().tls(tls()).build());
        assertThrows(
                IllegalStateException.class,
                () -> RatchetClient.builder().node("127.0.0.1:1").build());
        RatchetClient.Builder b = RatchetClient.builder();
        assertThrows(IllegalArgumentException.class, () -> b.node("no-port"));
        assertThrows(IllegalArgumentException.class, () -> b.node("h", 0));
        assertThrows(IllegalArgumentException.class, () -> b.serverIdentity("example.org/node/*"));
        assertThrows(IllegalArgumentException.class, () -> b.connectTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> b.requestTimeout(Duration.ofMillis(-1)));
        assertThrows(IllegalArgumentException.class, () -> b.maxRedirects(-1));
        assertThrows(NullPointerException.class, () -> b.tls(null));
        assertThrows(NullPointerException.class, () -> b.addressResolver(null));
        NodeAddress a = NodeAddress.of("10.0.0.1", 7443);
        assertEquals(a, AddressResolver.identity().resolve(a));
    }
}
