package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 1 end to end: {@code build()} and {@code serverLimits()} against a real {@code rrd}.
 */
@RequiresRrd
@Timeout(60)
class RatchetClientIT {

    private static LocalRrd rrd;

    @BeforeAll
    static void start() throws Exception {
        rrd =
                LocalRrd.start(
                        LocalRrd.settings(
                                "transactions",
                                "txn_timeout_ms",
                                "12000",
                                "transactions",
                                "txn_max_messages",
                                "777",
                                "transactions",
                                "txn_max_bytes",
                                "3MB"));
    }

    @AfterAll
    static void stop() throws Exception {
        if (rrd != null) {
            rrd.close();
        }
    }

    @Test
    void buildAndServerLimits() {
        try (RatchetClient client =
                RatchetClient.builder()
                        .node(rrd.address().toString())
                        .tls(
                                TlsConfig.fromPem(
                                        rrd.file("client/client.crt"),
                                        rrd.file("client/client.key"),
                                        rrd.file("client/server-ca.crt")))
                        .build()) {
            ServerLimits limits = client.serverLimits();
            assertEquals(Duration.ofSeconds(12), limits.transactionTimeout());
            assertEquals(777L, limits.transactionMaxMessages());
            assertEquals(3L * 1024 * 1024, limits.transactionMaxBytes());
            assertEquals(8L * 1024 * 1024 + 64 * 1024, limits.maxFrameBytes());
            assertTrue(
                    limits.maxMessageBytes() > 0
                            && limits.maxMessageBytes() <= limits.maxFrameBytes(),
                    limits.toString());
        }
    }

    @Test
    void pinnedIdentityAndADownNodeFirst() throws IOException {
        int down;

        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            down = s.getLocalPort();
        }

        try (RatchetClient client =
                RatchetClient.builder()
                        .node("127.0.0.1", down)
                        .node(rrd.address().toString())
                        .tls(rrd.clientTls())
                        .serverIdentity("spiffe://example.org/node/*")
                        .build()) {
            assertEquals(777L, client.serverLimits().transactionMaxMessages());
        }
    }

    @Test
    void otherTrustDomainIsRefused() {
        TlsException e =
                assertThrows(
                        TlsException.class,
                        () ->
                                RatchetClient.builder()
                                        .node(rrd.address().toString())
                                        .tls(rrd.clientTls())
                                        .serverIdentity("spiffe://other.org/node/*")
                                        .build());
        assertTrue(e.getMessage().contains(rrd.nodeId()), e.getMessage());
    }
}
