package com.ratchetrelay.test;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.client.cluster.ClusterFounder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Several clustered server processes ({@code rrd}) from a local server build, for integration
 * tests. Like {@link LocalRrd}, it is not a container and finds the binaries the same way. The
 * nodes share one temporary folder of CAs and client certificates; each node has its own
 * certificate ({@code spiffe://example.org/node/127.0.0.1:<port>}), {@code rr.conf} and data. A node
 * starts forming (no saved member list): found the cluster with {@link #founder()}, or add a node to
 * a founded one. Node links share the client port. {@link #close()} stops every node and deletes
 * the folder.
 */
public final class LocalCluster implements AutoCloseable {

    private final Path root;
    private final Map<String, Map<String, String>> settings;
    private final List<LocalRrd> nodes = new ArrayList<>();

    private LocalCluster(Path root, Map<String, Map<String, String>> settings) {
        this.root = root;
        this.settings = settings;
    }

    /**
     * Starts nodes that are forming.
     *
     * @param count how many
     * @return the cluster folder with its running nodes
     * @throws IllegalStateException when {@code rrd} or {@code rr_certgen} is not found (see
     *                               {@link LocalRrd#isAvailable()})
     * @throws IOException           when a certificate cannot be made or a node does not start
     * @throws InterruptedException  when interrupted while waiting for a node
     */
    public static LocalCluster startForming(int count) throws IOException, InterruptedException {
        return startForming(count, new LinkedHashMap<>());
    }

    /**
     * Starts nodes that are forming, with extra settings for each.
     *
     * @param count    how many
     * @param settings extra settings by section, as {@link LocalRrd#start(Map)} takes them
     * @return the cluster folder with its running nodes
     * @throws IllegalStateException when {@code rrd} or {@code rr_certgen} is not found (see
     *                               {@link LocalRrd#isAvailable()})
     * @throws IOException           when a certificate cannot be made or a node does not start
     * @throws InterruptedException  when interrupted while waiting for a node
     */
    public static LocalCluster startForming(int count, Map<String, Map<String, String>> settings)
            throws IOException, InterruptedException {
        LocalRrd.binary("ratchet.rrd", "build/rrd");
        Path root = Files.createTempDirectory("ratchet-cluster-it-");
        LocalCluster c = new LocalCluster(root, settings);

        try {
            LocalRrd.prepareShared(root);

            for (int i = 0; i < count; i++) {
                c.startNode();
            }
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            c.close();
            throw e;
        }

        return c;
    }

    /**
     * Starts one more node, forming.
     *
     * @return the node
     * @throws IOException          when its certificate cannot be made or it does not start
     * @throws InterruptedException when interrupted while waiting for it
     */
    public LocalRrd startNode() throws IOException, InterruptedException {
        Path dir = Files.createDirectories(root.resolve("node" + nodes.size()));
        LocalRrd n = new LocalRrd(root, dir, settings);
        nodes.add(n);
        return n;
    }

    /**
     * The nodes in the order they were started.
     *
     * @return the nodes, unmodifiable
     */
    public List<LocalRrd> nodes() {
        return Collections.unmodifiableList(nodes);
    }

    /**
     * One node.
     *
     * @param index its place in {@link #nodes()}
     * @return the node
     */
    public LocalRrd node(int index) {
        return nodes.get(index);
    }

    /**
     * The TLS files of the trusted client {@link LocalRrd#CLIENT_ID}, the bootstrap admin of every
     * node.
     *
     * @return the TLS configuration
     */
    public TlsConfig clientTls() {
        return TlsConfig.fromPem(
                root.resolve("client/client.crt"),
                root.resolve("client/client.key"),
                root.resolve("client/server-ca.crt"));
    }

    /**
     * TLS files with a client certificate from a CA the nodes do not trust.
     *
     * @return the TLS configuration
     */
    public TlsConfig strangerTls() {
        return TlsConfig.fromPem(
                root.resolve("client/stranger.crt"),
                root.resolve("client/stranger.key"),
                root.resolve("client/server-ca.crt"));
    }

    /**
     * A founder with the client TLS and every node started so far, in order; set the rest and call
     * {@code build().found(...)}.
     *
     * @return the founder's builder
     */
    public ClusterFounder.Builder founder() {
        ClusterFounder.Builder b = ClusterFounder.builder().tls(clientTls());

        for (LocalRrd n : nodes) {
            b.node(n.address().toString());
        }

        return b;
    }

    /**
     * A client of the nodes, any of which may answer, with {@link #clientTls()}.
     *
     * @return a connected client; close it
     */
    public RatchetClient client() {
        RatchetClient.Builder b = RatchetClient.builder().tls(clientTls());

        for (LocalRrd n : nodes) {
            b.node(n.address().toString());
        }

        return b.build();
    }

    /**
     * The logs of every node, for a failure message.
     *
     * @return the logs, node by node
     */
    public String logs() {
        StringBuilder out = new StringBuilder();

        for (int i = 0; i < nodes.size(); i++) {
            out.append("--- node ")
                    .append(i)
                    .append(' ')
                    .append(nodes.get(i).address())
                    .append('\n')
                    .append(nodes.get(i).log());
        }

        return out.toString();
    }

    /**
     * Stops every node and deletes the cluster folder.
     *
     * @throws IOException when a folder cannot be read
     */
    @Override
    public void close() throws IOException {
        IOException failed = null;

        for (LocalRrd n : nodes) {
            try {
                n.close();
            } catch (IOException e) {
                failed = e;
            }
        }

        try (Stream<Path> files = Files.walk(root)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }

        if (failed != null) {
            throw failed;
        }
    }
}
