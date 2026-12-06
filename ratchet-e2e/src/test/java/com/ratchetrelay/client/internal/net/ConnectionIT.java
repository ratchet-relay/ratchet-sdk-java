package com.ratchetrelay.client.internal.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.TlsConfigAccess;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@link Connection} against a real {@code rrd}.
 */
@RequiresRrd
@Timeout(60)
class ConnectionIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static LocalRrd rrd;

    @BeforeAll
    static void start() throws Exception {
        rrd =
                LocalRrd.start(
                        LocalRrd.settings(
                                "server",
                                "client_keepalive_ms",
                                "1000",
                                "transactions",
                                "txn_timeout_ms",
                                "4321",
                                "transactions",
                                "txn_max_messages",
                                "1234",
                                "transactions",
                                "txn_max_bytes",
                                "2MB",
                                "topic_defaults",
                                "max_message_bytes",
                                "512KB"));
    }

    @AfterAll
    static void stop() throws Exception {
        if (rrd != null) {
            rrd.close();
        }
    }

    /** Keeps the cause of a close. */
    static final class Closes implements FrameHandler {
        final AtomicReference<RatchetException> cause = new AtomicReference<>();
        volatile boolean closed;

        @Override
        public void onFrame(Connection connection, int type, byte[] body) {}

        @Override
        public void onClosed(Connection connection, RatchetException why) {
            cause.set(why);
            closed = true;
        }
    }

    private static SSLContext client() {
        return TlsConfigAccess.sslContext(rrd.clientTls());
    }

    @Test
    void helloCarriesTheServerSettings() {
        try (Connection c =
                Connection.open(
                        rrd.address(), client(), ServerIdentity.anyNode(), TIMEOUT, new Closes())) {
            ServerHello h = c.serverHello();
            assertEquals(1, h.version());
            assertEquals(4321L, h.transactionTimeoutMillis());
            assertEquals(1234L, h.transactionMaxMessages());
            assertEquals(2L * 1024 * 1024, h.transactionMaxBytes());
            assertEquals(8L * 1024 * 1024 + 64 * 1024, h.maxFrameBytes());
            assertTrue(h.maxMessageBytes() > 0, "max message " + h.maxMessageBytes());
            assertTrue(c.ping(TIMEOUT).compareTo(TIMEOUT) < 0);
        }
    }

    /** With client_keepalive_ms 1000 the server closes a silent client after 3 s: the reader answers its PINGs. */
    @Test
    void staysOpenThroughServerKeepalive() throws Exception {
        Closes closes = new Closes();

        try (Connection c =
                Connection.open(
                        rrd.address(), client(), ServerIdentity.anyNode(), TIMEOUT, closes)) {
            Thread.sleep(5000);
            assertTrue(c.isOpen(), () -> "closed: " + closes.cause.get());
            c.ping(TIMEOUT);
        }

        assertNull(closes.cause.get());
    }

    @Test
    void exactIdentityMatches() {
        Connection.open(
                        rrd.address(),
                        client(),
                        ServerIdentity.pattern(rrd.nodeId()),
                        TIMEOUT,
                        new Closes())
                .close();
    }

    @Test
    void otherIdentityIsRefused() {
        TlsException e =
                assertThrows(
                        TlsException.class,
                        () ->
                                Connection.open(
                                        rrd.address(),
                                        client(),
                                        ServerIdentity.pattern(
                                                "spiffe://example.org/node/10.9.9.9:1"),
                                        TIMEOUT,
                                        new Closes()));
        assertTrue(e.getMessage().contains(rrd.nodeId()), e.getMessage());
    }

    @Test
    void untrustedClientCertificateIsRefused() {
        SSLContext stranger = TlsConfigAccess.sslContext(rrd.strangerTls());
        TlsException e =
                assertThrows(
                        TlsException.class,
                        () ->
                                Connection.open(
                                        rrd.address(),
                                        stranger,
                                        ServerIdentity.anyNode(),
                                        TIMEOUT,
                                        new Closes()));
        assertTrue(e.getMessage().contains(rrd.address().toString()), e.getMessage());
    }
}
