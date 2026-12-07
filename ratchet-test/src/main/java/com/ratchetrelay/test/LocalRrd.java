package com.ratchetrelay.test;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.TlsConfig;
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
 * A Ratchet server process ({@code rrd}) from a local server build, for integration tests. It is
 * not a container: it runs the {@code rrd} and {@code rr_certgen} binaries of a server that was
 * built on this machine, on a free port of {@code 127.0.0.1}, in a temporary folder that
 * {@link #close()} deletes.
 *
 * <p>A standalone server makes its own CAs (as the server install does), a node certificate and
 * three client certificates: {@link #clientTls()} ({@link #CLIENT_ID}, the bootstrap admin),
 * {@link #peerTls()} ({@link #PEER_ID}, trusted, with no rights until granted) and
 * {@link #strangerTls()} (from a CA the server does not trust). It writes an {@code rr.conf} that
 * sets every path, so nothing of an installed server is read or written. A node of a
 * {@link LocalCluster} is clustered and shares the CAs and client certificates of the cluster folder.
 *
 * <p>Where the binaries are, from system properties:
 * <ul>
 *   <li>{@code ratchet.rrd}, {@code ratchet.certgen} and {@code ratchet.protobuf} (the
 *       {@code rr_protobuf} extension, only for {@link #withProtobuf()}): each the path of one file.</li>
 *   <li>{@code ratchet.server}: the folder of a built server repository. It gives each of the paths
 *       above that is not set: {@code build/rrd}, {@code build/tools/rr_certgen} and
 *       {@code build/src/extension/rr_protobuf/rr_protobuf.so}.</li>
 *   <li>{@code ratchet.openssl}: the {@code openssl} program, default {@code openssl} on the PATH.</li>
 * </ul>
 * Without them, {@link #start()} throws {@link IllegalStateException}. A test that should be
 * skipped instead checks {@link #isAvailable()} first.
 */
public final class LocalRrd implements AutoCloseable {

    /** The SPIFFE ID of the {@link #clientTls()} certificate; also the bootstrap admin of the server. */
    public static final String CLIENT_ID = "spiffe://example.org/sdk/test";

    /** A second trusted client, with no rights until a test grants them. */
    public static final String PEER_ID = "spiffe://example.org/sdk/peer";

    private static final String DOMAIN = "example.org";
    private static final long READY_TIMEOUT_MS = 20_000;

    /** The folder of this node: its certificate, rr.conf and data. */
    private final Path dir;

    /** The folder of the CAs and client certificates: {@link #dir} for a standalone server. */
    private final Path shared;

    private final boolean clustered;
    private final String rrd;
    private final String certgen;
    private final int port;
    private Process process;
    private final Path log;

    private static final String RRD = "ratchet.rrd";
    private static final String CERTGEN = "ratchet.certgen";
    private static final String PROTOBUF = "ratchet.protobuf";
    private static final String SERVER = "ratchet.server";

    private LocalRrd(Map<String, Map<String, String>> settings)
            throws IOException, InterruptedException {
        this(null, Files.createTempDirectory("ratchet-it-"), settings);
    }

    /**
     * Starts a node. With {@code shared} null: standalone, in its own folder. Else clustered, in
     * {@code dir}, with the CAs and client certificates of {@code shared}, which
     * {@link #prepareShared(Path)} made.
     */
    LocalRrd(Path shared, Path dir, Map<String, Map<String, String>> settings)
            throws IOException, InterruptedException {
        rrd = binary(RRD, "build/rrd");
        certgen = binary(CERTGEN, "build/tools/rr_certgen");

        this.dir = dir;
        this.shared = shared == null ? dir : shared;
        this.clustered = shared != null;
        port = freePort();

        try {
            if (!clustered) {
                prepareShared(dir);
            }

            prepare(settings);
        } catch (IOException | InterruptedException | RuntimeException e) {
            deleteDir();
            throw e;
        }

        log = dir.resolve("data/rrd.log");

        try {
            launch();
        } catch (IOException | InterruptedException | RuntimeException e) {
            close();
            throw e;
        }
    }

    /** Starts the process and waits for a ready line that was not in the log before. */
    private void launch() throws IOException, InterruptedException {
        int before = Files.exists(log) ? log().length() : 0;
        // rr_certgen takes long options as --name=VALUE only; rrd (server 97a2b8b) still takes
        // "--config FILE" and "-D DIR" with a space, and not --config=FILE.
        process =
                new ProcessBuilder(
                                rrd,
                                "--config",
                                dir.resolve("rr.conf").toString(),
                                "-D",
                                dir.resolve("data").toString())
                        .redirectErrorStream(true)
                        .redirectOutput(
                                ProcessBuilder.Redirect.appendTo(dir.resolve("rrd.out").toFile()))
                        .start();
        waitReady(before);
    }

    /**
     * Stops the server with SIGTERM and keeps its folder, for {@link #restart()}.
     *
     * @throws InterruptedException when interrupted while waiting for the process to end
     */
    public void stop() throws InterruptedException {
        process.destroy();

        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    /**
     * Stops the server, wipes its data folder and starts it again on the same port: a clustered node
     * is forming again.
     *
     * @throws IOException          when the data cannot be deleted or the server does not start
     * @throws InterruptedException when interrupted while waiting
     */
    public void wipe() throws IOException, InterruptedException {
        stop();
        Path data = dir.resolve("data");

        try (Stream<Path> files = Files.walk(data)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }

        Files.createDirectories(data.resolve("extensions"));
        launch();
    }

    /**
     * Starts a stopped server again on the same port, with the same data.
     *
     * @throws IllegalStateException when the server is running
     * @throws IOException           when the server does not start
     * @throws InterruptedException  when interrupted while waiting for it
     */
    public void restart() throws IOException, InterruptedException {
        if (process.isAlive()) {
            throw new IllegalStateException("the server is running");
        }

        launch();
    }

    /**
     * Whether {@code rrd} and {@code rr_certgen} are found (see the class description), so that
     * {@link #start()} can run. The {@code openssl} program is not checked.
     *
     * @return whether both binaries exist and can be run
     */
    public static boolean isAvailable() {
        return executable(path(RRD, "build/rrd"))
                && executable(path(CERTGEN, "build/tools/rr_certgen"));
    }

    /**
     * Whether {@link #isAvailable()} and the {@code rr_protobuf} extension is found, so that
     * {@link #withProtobuf()} can be used.
     *
     * @return whether the server and the extension are found
     */
    public static boolean isProtobufAvailable() {
        String so = path(PROTOBUF, "build/src/extension/rr_protobuf/rr_protobuf.so");
        return isAvailable() && so != null && new File(so).isFile();
    }

    /** The path a property names, else the file under ratchet.server, else null. */
    private static String path(String property, String underServer) {
        String path = System.getProperty(property, "");

        if (!path.isEmpty()) {
            return path;
        }

        String server = System.getProperty(SERVER, "");
        return server.isEmpty() ? null : Path.of(server, underServer).toString();
    }

    private static boolean executable(String path) {
        return path != null && new File(path).canExecute();
    }

    /** The path of a binary; throws when it is not set or not there. */
    static String binary(String property, String underServer) {
        String path = path(property, underServer);

        if (path == null) {
            throw new IllegalStateException(
                    "no "
                            + new File(underServer).getName()
                            + ": set -D"
                            + property
                            + " to the file, or -D"
                            + SERVER
                            + " to a built server repository");
        }

        if (!executable(path)) {
            throw new IllegalStateException(
                    "no "
                            + new File(path).getName()
                            + " at "
                            + path
                            + ": build the server, or set -D"
                            + property);
        }

        return path;
    }

    /**
     * Makes the CAs and the client certificates in {@code root}: ca/ (keys), tls/ (CA certificates),
     * client/ (client certificates and the server CA).
     */
    static void prepareShared(Path root) throws IOException, InterruptedException {
        String certgen = binary(CERTGEN, "build/tools/rr_certgen");
        String openssl = System.getProperty("ratchet.openssl", "openssl");
        Path ca = Files.createDirectories(root.resolve("ca"));
        Files.setPosixFilePermissions(ca, PosixFilePermissions.fromString("rwx------"));
        Files.createDirectories(root.resolve("tls"));
        Files.createDirectories(root.resolve("client"));
        makeCa(root, openssl, "nodes-ca", 0);
        // pathlen:1, as the server's installer makes it: one intermediate CA (rr_certgen
        // intermediate) may sign client certificates below it.
        makeCa(root, openssl, "clients-ca", 1);
        makeCa(root, openssl, "other-clients-ca", 0);
        clientCert(root, certgen, "client", "clients-ca", CLIENT_ID);
        clientCert(root, certgen, "peer", "clients-ca", PEER_ID);
        clientCert(
                root, certgen, "stranger", "other-clients-ca", "spiffe://example.org/sdk/stranger");
    }

    private void prepare(Map<String, Map<String, String>> settings)
            throws IOException, InterruptedException {
        Files.createDirectories(dir.resolve("tls"));
        Files.createDirectories(dir.resolve("data/extensions"));
        writeConf(dir.resolve("rr.conf"), settings);
        run(
                dir,
                certgen,
                "node",
                "--host=127.0.0.1",
                "--port=" + port,
                "--domain=" + DOMAIN,
                "--generate-key",
                "--name=node",
                "--out-dir=" + dir.resolve("tls"),
                "--days=1",
                "--ca-cert=" + shared.resolve("tls/nodes-ca.pem"),
                "--ca-key=" + shared.resolve("ca/nodes-ca.key"));
    }

    /**
     * Starts a standalone server with the default settings and waits until it is ready.
     *
     * @return the running server
     * @throws IllegalStateException when {@code rrd} or {@code rr_certgen} is not found (see
     *                               {@link #isAvailable()})
     * @throws IOException           when a certificate cannot be made or the server does not start
     * @throws InterruptedException  when interrupted while waiting for it
     */
    public static LocalRrd start() throws IOException, InterruptedException {
        return start(new LinkedHashMap<>());
    }

    /**
     * Starts a standalone server and waits until it is ready.
     *
     * @param settings extra {@code rr.conf} settings by section and key, which replace the defaults
     *                 of this class (see {@link #settings(String...)})
     * @return the running server
     * @throws IllegalStateException when {@code rrd} or {@code rr_certgen} is not found (see
     *                               {@link #isAvailable()})
     * @throws IOException           when a certificate cannot be made or the server does not start
     * @throws InterruptedException  when interrupted while waiting for it
     */
    public static LocalRrd start(Map<String, Map<String, String>> settings)
            throws IOException, InterruptedException {
        // Before the folder is made, so a missing binary leaves nothing behind.
        binary(RRD, "build/rrd");
        binary(CERTGEN, "build/tools/rr_certgen");
        return new LocalRrd(settings);
    }

    /**
     * The address clients dial, on {@code 127.0.0.1}.
     *
     * @return the address
     */
    public NodeAddress address() {
        return NodeAddress.of("127.0.0.1", port);
    }

    /**
     * The node identity in the server certificate: {@code spiffe://example.org/node/127.0.0.1:<port>}.
     *
     * @return the SPIFFE ID
     */
    public String nodeId() {
        return "spiffe://" + DOMAIN + "/node/127.0.0.1:" + port;
    }

    /**
     * A file under the folder of the CAs and client certificates, such as {@code client/client.crt},
     * {@code client/client.key} or {@code client/server-ca.crt}.
     *
     * @param relative the path inside that folder
     * @return the file
     */
    public Path file(String relative) {
        return shared.resolve(relative);
    }

    /**
     * Whether the server process still runs.
     *
     * @return whether it runs
     */
    public boolean isAlive() {
        return process.isAlive();
    }

    /**
     * The TLS files of the trusted client {@link #CLIENT_ID}, the bootstrap admin.
     *
     * @return the TLS configuration
     */
    public TlsConfig clientTls() {
        return TlsConfig.fromPem(
                file("client/client.crt"), file("client/client.key"), file("client/server-ca.crt"));
    }

    /**
     * The TLS files of the second trusted client {@link #PEER_ID}, which has no rights until a rule
     * grants them.
     *
     * @return the TLS configuration
     */
    public TlsConfig peerTls() {
        return TlsConfig.fromPem(
                file("client/peer.crt"), file("client/peer.key"), file("client/server-ca.crt"));
    }

    /**
     * TLS files with a client certificate from a CA the server does not trust: the server refuses
     * them.
     *
     * @return the TLS configuration
     */
    public TlsConfig strangerTls() {
        return TlsConfig.fromPem(
                file("client/stranger.crt"),
                file("client/stranger.key"),
                file("client/server-ca.crt"));
    }

    /**
     * The server log so far, for a failure message.
     *
     * @return the log text, or a note when it cannot be read
     */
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

    /**
     * Stops the server with SIGTERM and deletes its folder (for a cluster node: only the node's own).
     *
     * @throws IOException when the folder cannot be read
     */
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
        server.put("server_role", clustered ? "clustered" : "standalone");
        server.put("listen_addr", "127.0.0.1");
        server.put("listen_port", Integer.toString(port));
        server.put("tls_cert", dir.resolve("tls/node.crt").toString());
        server.put("tls_key", dir.resolve("tls/node.key").toString());
        server.put("tls_ca", shared.resolve("tls/clients-ca.pem").toString());
        server.put("peer_tls_ca", shared.resolve("tls/nodes-ca.pem").toString());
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
        // A file in the data directory: with stderr the INFO lines, the ready line among them, do
        // not appear.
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

    private static void makeCa(Path dir, String openssl, String name, int pathlen)
            throws IOException, InterruptedException {
        run(
                dir,
                openssl,
                "req",
                "-x509",
                "-newkey",
                "ec",
                "-pkeyopt",
                "ec_paramgen_curve:P-256",
                "-nodes",
                "-keyout",
                dir.resolve("ca/" + name + ".key").toString(),
                "-out",
                dir.resolve("tls/" + name + ".pem").toString(),
                "-subj",
                "/CN=" + name,
                "-days",
                "2",
                "-addext",
                "basicConstraints=critical,CA:TRUE,pathlen:" + pathlen,
                "-addext",
                "keyUsage=critical,keyCertSign,cRLSign");
        Files.setPosixFilePermissions(
                dir.resolve("ca/" + name + ".key"), PosixFilePermissions.fromString("rw-------"));
    }

    private static void clientCert(Path dir, String certgen, String name, String ca, String id)
            throws IOException, InterruptedException {
        run(
                dir,
                certgen,
                "--spiffe-id=" + id,
                "--generate-key",
                "--name=" + name,
                "--out-dir=" + dir.resolve("client"),
                "--days=1",
                "--ca-cert=" + dir.resolve("tls/" + ca + ".pem"),
                "--ca-key=" + dir.resolve("ca/" + ca + ".key"),
                "--server-ca=" + dir.resolve("tls/nodes-ca.pem"),
                "--force");
    }

    private static void run(Path dir, String... command) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(command));
        Path out = Files.createTempFile(dir, "cmd-", ".out");
        Process p =
                new ProcessBuilder(cmd)
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile())
                        .start();

        if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
            p.destroyForcibly();
            throw new IOException(
                    String.join(" ", cmd)
                            + " failed:\n"
                            + new String(Files.readAllBytes(out), StandardCharsets.UTF_8));
        }
    }

    private void waitReady(int logFrom) throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + READY_TIMEOUT_MS;

        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                throw new IOException(
                        "rrd exited with " + process.exitValue() + ":\n" + log() + output());
            }

            // Clustered: "rrd ready, node links on ...". Standalone: "Ratchet Relay Server (rrd)
            // ready, standalone, ...".
            String all = log();
            String text = all.length() > logFrom ? all.substring(logFrom) : "";

            if (text.contains("rrd ready") || text.contains("(rrd) ready")) {
                return;
            }

            Thread.sleep(50);
        }

        process.destroyForcibly();
        throw new IOException(
                "rrd was not ready in " + READY_TIMEOUT_MS + " ms:\n" + log() + output());
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    /**
     * The settings that load the server's {@code rr_protobuf} extension (see the class description).
     *
     * @return settings for {@link #start(Map)}
     * @throws IllegalStateException when the extension is not found (see {@link #isProtobufAvailable()})
     */
    public static Map<String, Map<String, String>> withProtobuf() {
        String so = path(PROTOBUF, "build/src/extension/rr_protobuf/rr_protobuf.so");

        if (so == null || !new File(so).isFile()) {
            throw new IllegalStateException(
                    "no rr_protobuf.so"
                            + (so == null ? "" : " at " + so)
                            + ": build the server, or set -D"
                            + PROTOBUF
                            + " to the file, or -D"
                            + SERVER
                            + " to a built server repository");
        }

        return settings("extensions", "extension", new File(so).getAbsolutePath());
    }

    /**
     * Settings for {@link #start(Map)}, as triples: section, key, value, section, key, value, ...
     *
     * @param sectionKeyValue the triples
     * @return the settings by section and key
     */
    public static Map<String, Map<String, String>> settings(String... sectionKeyValue) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();

        for (int i = 0; i + 2 < sectionKeyValue.length + 1; i += 3) {
            out.computeIfAbsent(sectionKeyValue[i], k -> new LinkedHashMap<>())
                    .put(sectionKeyValue[i + 1], sectionKeyValue[i + 2]);
        }

        return out;
    }
}
