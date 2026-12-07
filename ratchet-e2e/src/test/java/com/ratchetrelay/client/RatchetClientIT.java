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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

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

    /**
     * A client certificate under an intermediate CA from {@code rr_certgen intermediate}, as the
     * Ratchet UI issues them: the client CA allows one intermediate below it ({@code pathlen:1}).
     */
    @Test
    void clientUnderAnIntermediateCa(@TempDir Path dir) throws Exception {
        String certgen = System.getProperty("ratchet.certgen");
        String openssl = System.getProperty("ratchet.openssl", "openssl");
        Path conf = dir.resolve("rr.conf");
        Files.write(
                conf,
                ("[server]\npeer_tls_ca = " + rrd.file("tls/nodes-ca.pem") + "\n")
                        .getBytes(StandardCharsets.UTF_8));
        run(
                dir,
                openssl,
                "req",
                "-new",
                "-newkey",
                "ec",
                "-pkeyopt",
                "ec_paramgen_curve:P-256",
                "-nodes",
                "-keyout",
                dir.resolve("issuer.key").toString(),
                "-out",
                dir.resolve("issuer.csr").toString(),
                "-subj",
                "/CN=issuer");
        run(
                dir,
                certgen,
                "intermediate",
                "--csr=" + dir.resolve("issuer.csr"),
                "--name=issuer",
                "--domain=example.org",
                "--days=1",
                "--out-dir=" + dir,
                "--ca-cert=" + rrd.file("tls/clients-ca.pem"),
                "--ca-key=" + rrd.file("ca/clients-ca.key"),
                "--config=" + conf);
        run(
                dir,
                certgen,
                "--spiffe-id=spiffe://example.org/sdk/issued",
                "--generate-key",
                "--name=issued",
                "--out-dir=" + dir,
                "--days=1",
                "--ca-cert=" + dir.resolve("issuer.crt"),
                "--ca-key=" + dir.resolve("issuer.key"),
                "--server-ca=" + rrd.file("tls/nodes-ca.pem"),
                "--force");
        Path chain = dir.resolve("issued-chain.pem");
        Files.write(
                chain,
                (Files.readString(dir.resolve("issued.crt"))
                                + Files.readString(dir.resolve("issuer.crt")))
                        .getBytes(StandardCharsets.UTF_8));

        try (RatchetClient client =
                RatchetClient.builder()
                        .node(rrd.address().toString())
                        .tls(
                                TlsConfig.fromPem(
                                        chain,
                                        dir.resolve("issued.key"),
                                        rrd.file("client/server-ca.crt")))
                        .build()) {
            assertEquals(777L, client.serverLimits().transactionMaxMessages());
        }
    }

    private static void run(Path dir, String... command) throws Exception {
        Path out = dir.resolve("command.out");
        Process p =
                new ProcessBuilder(command)
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile())
                        .start();

        if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
            p.destroyForcibly();
            throw new IOException(String.join(" ", command) + " failed:\n" + Files.readString(out));
        }
    }
}
