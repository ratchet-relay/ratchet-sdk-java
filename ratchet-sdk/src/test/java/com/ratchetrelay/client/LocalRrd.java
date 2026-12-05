package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * A standalone {@code rrd} from the local server build, for integration tests. It makes its own
 * CAs (as the server install does), a node certificate and a client certificate with
 * {@code rr_certgen}, and writes an {@code rr.conf} that sets every path, so nothing of an installed
 * server is read or written. The tests are skipped when the binaries are missing.
 *
 * <p>System properties: {@code ratchet.rrd} and {@code ratchet.certgen} (set by the pom),
 * {@code ratchet.openssl} (default {@code openssl} on the PATH).
 */
public final class LocalRrd implements AutoCloseable {

    /** The SPIFFE ID of the client certificate; also the bootstrap admin. */
    public static final String CLIENT_ID = "spiffe://example.org/sdk/test";
    private static final String DOMAIN = "example.org";
    private static final long READY_TIMEOUT_MS = 20_000;

    private final Path dir;
    private final String rrd;
    private final String certgen;
    private final String openssl;
    private final int port;
    private final Process process;
    private final Path log;

    private LocalRrd(Map<String, Map<String, String>> settings) throws IOException, InterruptedException {
        rrd = System.getProperty("ratchet.rrd", "../../ratchet-server/build/rrd");
        certgen = System.getProperty("ratchet.certgen", "../../ratchet-server/build/tools/rr_certgen");
        openssl = System.getProperty("ratchet.openssl", "openssl");
        assumeTrue(new File(rrd).canExecute(), "no rrd at " + rrd + ": build the server or set -Dratchet.rrd");
        assumeTrue(new File(certgen).canExecute(), "no rr_certgen at " + certgen + ": set -Dratchet.certgen");

        dir = Files.createTempDirectory("ratchet-it-");
        port = freePort();
        try {
            prepare(settings);
        } catch (IOException | InterruptedException | RuntimeException e) {
            deleteDir();
            throw e;
        }
        log = dir.resolve("data/rrd.log");
        process = new ProcessBuilder(rrd, "--config", dir.resolve("rr.conf").toString(), "-D", dir.resolve("data").toString())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("rrd.out").toFile())
            .start();
        try {
            waitReady();
        } catch (IOException | InterruptedException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private void prepare(Map<String, Map<String, String>> settings) throws IOException, InterruptedException {
        Path ca = Files.createDirectories(dir.resolve("ca"));
        Files.setPosixFilePermissions(ca, PosixFilePermissions.fromString("rwx------"));
        Files.createDirectories(dir.resolve("tls"));
        Files.createDirectories(dir.resolve("client"));
        Files.createDirectories(dir.resolve("data/extensions"));
        makeCa("nodes-ca");
        makeCa("clients-ca");
        makeCa("other-clients-ca");

        Path conf = dir.resolve("rr.conf");
        writeConf(conf, settings);
        run(certgen, "node", "--host", "127.0.0.1", "--port", Integer.toString(port), "--domain", DOMAIN,
            "--generate-key", "--name", "node", "--out-dir", dir.resolve("tls").toString(), "--days", "1",
            "--ca-cert", dir.resolve("tls/nodes-ca.pem").toString(), "--ca-key", dir.resolve("ca/nodes-ca.key").toString());
        clientCert("client", "clients-ca", CLIENT_ID);
        clientCert("stranger", "other-clients-ca", "spiffe://example.org/sdk/stranger");
    }

    /**
     * Starts a server with the default settings.
     *
     * @return the running server
     */
    public static LocalRrd start() throws IOException, InterruptedException {
        return start(new LinkedHashMap<>());
    }

    /**
     * Starts a server.
     *
     * @param settings extra settings by section, which replace the defaults of this class
     * @return the running server
     */
    public static LocalRrd start(Map<String, Map<String, String>> settings) throws IOException, InterruptedException {
        return new LocalRrd(settings);
    }

    /** The address clients dial. */
    public NodeAddress address() {
        return NodeAddress.of("127.0.0.1", port);
    }

    /** The node identity in the server certificate. */
    public String nodeId() {
        return "spiffe://" + DOMAIN + "/node/127.0.0.1:" + port;
    }

    /** A file under the test folder: client/client.crt, client/client.key, client/server-ca.crt, ... */
    public Path file(String relative) {
        return dir.resolve(relative);
    }

    /** The client TLS files of the trusted client. */
    public TlsConfig clientTls() {
        return TlsConfig.fromPem(file("client/client.crt"), file("client/client.key"), file("client/server-ca.crt"));
    }

    /** A client certificate from a CA the server does not trust. */
    public TlsConfig strangerTls() {
        return TlsConfig.fromPem(file("client/stranger.crt"), file("client/stranger.key"), file("client/server-ca.crt"));
    }

    /** The server log so far. */
    public String log() {
        try {
            return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(cannot read " + log + ": " + e + ")";
        }
    }

    private String output() {
        try {
            return new String(Files.readAllBytes(dir.resolve("rrd.out")), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /** Stops the server with SIGTERM and deletes the test folder. */
    @Override
    public void close() throws IOException {
        process.destroy();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
        deleteDir();
    }

    private void deleteDir() throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    private void writeConf(Path conf, Map<String, Map<String, String>> extra) throws IOException {
        Map<String, Map<String, String>> s = new LinkedHashMap<>();
        Map<String, String> server = new LinkedHashMap<>();
        server.put("server_role", "standalone");
        server.put("listen_addr", "127.0.0.1");
        server.put("listen_port", Integer.toString(port));
        server.put("tls_cert", dir.resolve("tls/node.crt").toString());
        server.put("tls_key", dir.resolve("tls/node.key").toString());
        server.put("tls_ca", dir.resolve("tls/clients-ca.pem").toString());
        server.put("peer_tls_ca", dir.resolve("tls/nodes-ca.pem").toString());
        server.put("pid_file", "");
        s.put("server", server);
        Map<String, String> security = new LinkedHashMap<>();
        security.put("file_encryption_enabled", "false");
        security.put("kek_path", "");
        security.put("admin_principal", CLIENT_ID);
        s.put("security", security);
        Map<String, String> resources = new LinkedHashMap<>();
        resources.put("network_threads", "1");
        resources.put("writer_threads", "1");
        resources.put("pin_threads", "false");
        s.put("resources", resources);
        Map<String, String> extensions = new LinkedHashMap<>();
        extensions.put("extension_path", "extensions");
        s.put("extensions", extensions);
        Map<String, String> logging = new LinkedHashMap<>();
        logging.put("level", "info");
        logging.put("format", "text");
        // A file in the data directory: with stderr the INFO lines, the ready line among them, do not appear.
        logging.put("file", "rrd.log");
        s.put("logging", logging);
        for (Map.Entry<String, Map<String, String>> e : extra.entrySet()) {
            s.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>()).putAll(e.getValue());
        }
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, Map<String, String>> section : s.entrySet()) {
            text.append('[').append(section.getKey()).append("]\n");
            for (Map.Entry<String, String> kv : section.getValue().entrySet()) {
                text.append(kv.getKey()).append(" = ").append(kv.getValue()).append('\n');
            }
        }
        Files.write(conf, text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void makeCa(String name) throws IOException, InterruptedException {
        run(openssl, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes",
            "-keyout", dir.resolve("ca/" + name + ".key").toString(), "-out", dir.resolve("tls/" + name + ".pem").toString(),
            "-subj", "/CN=" + name, "-days", "2", "-addext", "basicConstraints=critical,CA:TRUE,pathlen:0",
            "-addext", "keyUsage=critical,keyCertSign,cRLSign");
        Files.setPosixFilePermissions(dir.resolve("ca/" + name + ".key"), PosixFilePermissions.fromString("rw-------"));
    }

    private void clientCert(String name, String ca, String id) throws IOException, InterruptedException {
        run(certgen, "--spiffe-id", id, "--generate-key", "--name", name, "--out-dir", dir.resolve("client").toString(),
            "--days", "1", "--ca-cert", dir.resolve("tls/" + ca + ".pem").toString(),
            "--ca-key", dir.resolve("ca/" + ca + ".key").toString(),
            "--server-ca", dir.resolve("tls/nodes-ca.pem").toString(), "--config", dir.resolve("rr.conf").toString(),
            "--force");
    }

    private void run(String... command) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(command));
        Path out = Files.createTempFile(dir, "cmd-", ".out");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
            p.destroyForcibly();
            throw new IOException(String.join(" ", cmd) + " failed:\n"
                + new String(Files.readAllBytes(out), StandardCharsets.UTF_8));
        }
    }

    private void waitReady() throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + READY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                throw new IOException("rrd exited with " + process.exitValue() + ":\n" + log() + output());
            }
            // Clustered: "rrd ready, node links on ...". Standalone: "Ratchet Relay Server (rrd) ready, standalone, ...".
            String text = log();
            if (text.contains("rrd ready") || text.contains("(rrd) ready")) {
                return;
            }
            Thread.sleep(50);
        }
        process.destroyForcibly();
        throw new IOException("rrd was not ready in " + READY_TIMEOUT_MS + " ms:\n" + log() + output());
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    /**
     * The settings that load the server's {@code rr_protobuf} extension, from the absolute path in
     * {@code -Dratchet.protobuf}. Skips the test when the file is missing.
     *
     * @return settings for {@link #start(Map)}
     */
    public static Map<String, Map<String, String>> withProtobuf() {
        String so = new File(System.getProperty("ratchet.protobuf",
            "../../ratchet-server/build/src/extension/rr_protobuf/rr_protobuf.so")).getAbsolutePath();
        assumeTrue(new File(so).isFile(), "no rr_protobuf.so at " + so + ": build the server or set -Dratchet.protobuf");
        return settings("extensions", "extension", so);
    }

    /** Settings for {@link #start(Map)}: section, key, value, section, key, value, ... */
    public static Map<String, Map<String, String>> settings(String... sectionKeyValue) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i + 2 < sectionKeyValue.length + 1; i += 3) {
            out.computeIfAbsent(sectionKeyValue[i], k -> new LinkedHashMap<>()).put(sectionKeyValue[i + 1], sectionKeyValue[i + 2]);
        }
        return out;
    }

}
