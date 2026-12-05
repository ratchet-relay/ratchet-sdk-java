package com.ratchetrelay.client;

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
 * Several clustered {@code rrd} processes from the local server build, for integration tests. They
 * share one folder of CAs and client certificates; each node has its own certificate
 * ({@code spiffe://example.org/node/127.0.0.1:<port>}), {@code rr.conf} and data. A node starts
 * forming (no saved member list): found the cluster with {@link #founder()}, or add a node to a
 * founded one. Node links share the client port. The tests are skipped when the binaries are missing.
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
     */
    public static LocalCluster startForming(int count, Map<String, Map<String, String>> settings)
        throws IOException, InterruptedException {
        LocalRrd.binary("ratchet.rrd", "../../ratchet-server/build/rrd");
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
     */
    public LocalRrd startNode() throws IOException, InterruptedException {
        Path dir = Files.createDirectories(root.resolve("node" + nodes.size()));
        LocalRrd n = new LocalRrd(root, dir, settings);
        nodes.add(n);
        return n;
    }

    /** The nodes in the order they were started. */
    public List<LocalRrd> nodes() {
        return Collections.unmodifiableList(nodes);
    }

    /** The node at {@code index}. */
    public LocalRrd node(int index) {
        return nodes.get(index);
    }

    /** The client TLS files of the trusted client (also the bootstrap admin of every node). */
    public TlsConfig clientTls() {
        return TlsConfig.fromPem(root.resolve("client/client.crt"), root.resolve("client/client.key"),
            root.resolve("client/server-ca.crt"));
    }

    /** A client certificate from a CA the nodes do not trust. */
    public TlsConfig strangerTls() {
        return TlsConfig.fromPem(root.resolve("client/stranger.crt"), root.resolve("client/stranger.key"),
            root.resolve("client/server-ca.crt"));
    }

    /** A founder with the client TLS and every node started so far, in order. */
    public ClusterFounder.Builder founder() {
        ClusterFounder.Builder b = ClusterFounder.builder().tls(clientTls());
        for (LocalRrd n : nodes) {
            b.node(n.address().toString());
        }
        return b;
    }

    /** A client of the nodes, any of which may answer. */
    public RatchetClient client() {
        RatchetClient.Builder b = RatchetClient.builder().tls(clientTls());
        for (LocalRrd n : nodes) {
            b.node(n.address().toString());
        }
        return b.build();
    }

    /** The logs of every node, for a failure message. */
    public String logs() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < nodes.size(); i++) {
            out.append("--- node ").append(i).append(' ').append(nodes.get(i).address()).append('\n')
                .append(nodes.get(i).log());
        }
        return out.toString();
    }

    /** Stops every node and deletes the cluster folder. */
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
