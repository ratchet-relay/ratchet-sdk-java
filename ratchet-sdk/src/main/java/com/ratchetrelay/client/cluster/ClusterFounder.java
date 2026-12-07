package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.client.internal.impl.Founding;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.FoundFrames;
import com.ratchetrelay.client.internal.protocol.Names;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Founds a cluster from nodes that are forming: clustered nodes with no saved member list. It does
 * what {@code rr_cluster start-cluster} does. Every node gets the member list ({@code FOUND_PREPARE});
 * when every node holds it, every node saves it ({@code FOUND_COMMIT}) and starts as a member; then
 * the founder waits until the leader lists every node with a health report. A node that refuses the
 * list makes the founder abort on every node, so all stay forming. Each request goes to the named
 * node only: the founder never follows a redirect. Separate from
 * {@link com.ratchetrelay.client.RatchetClient}, which needs a founded cluster. The principal needs
 * {@code admin} on {@code *} (on a forming node: the {@code admin_principal} of its configuration).
 *
 * <pre>{@code
 * List<NodeInfo> members = ClusterFounder.builder()
 *     .tls(tls)
 *     .node("n1.example.org:7443").node("n2.example.org:7443").node("n3.example.org:7443")
 *     .build()
 *     .found(Duration.ofMinutes(1));
 * }</pre>
 */
public final class ClusterFounder {

    private final List<NodeAddress> nodes;
    private final TlsConfig tls;
    private final ServerIdentity serverIdentity;
    private final AddressResolver addressResolver;
    private final int voters;
    private final ClusterSettings settings;

    private ClusterFounder(Builder b) {
        this.nodes = Collections.unmodifiableList(new ArrayList<>(b.nodes));
        this.tls = b.tls;
        this.serverIdentity = b.serverIdentity;
        this.addressResolver = b.addressResolver;
        this.voters = b.voters;
        this.settings = b.settings;
    }

    /**
     * Starts a founder.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Founds the cluster and waits until it is healthy: the leader applied the founding member list
     * and lists every node, each with a health report. Once this returns, {@link
     * Nodes#add(NodeAddress) Nodes.add} is not refused with {@code BUSY} for the founding list.
     *
     * @param wait how long to wait for that after the last node saved the list
     * @return the members as the leader lists them
     * @throws com.ratchetrelay.client.exception.ServerException             a node refused the list
     *                                                                       ({@code NOT_FORMING},
     *                                                                       {@code SELF_NOT_IN_LIST},
     *                                                                       {@code DENIED}, ...): every
     *                                                                       node was told to abort and
     *                                                                       nothing is saved
     * @throws com.ratchetrelay.client.exception.ConnectionException         a node could not be reached
     *                                                                       before any node saved the
     *                                                                       list: nothing is saved
     * @throws com.ratchetrelay.client.exception.FoundingIncompleteException some nodes saved the list
     *                                                                       and another failed
     * @throws com.ratchetrelay.client.exception.ChangePendingException      every node saved the list
     *                                                                       but the cluster was not
     *                                                                       healthy in time
     */
    public List<NodeInfo> found(Duration wait) {
        Objects.requireNonNull(wait, "wait");

        if (wait.isNegative() || wait.isZero()) {
            throw new IllegalArgumentException("wait must be positive: " + wait);
        }

        return Founding.found(nodes, voters, settings, tls, serverIdentity, addressResolver, wait);
    }

    /**
     * Builds a {@link ClusterFounder}. Not thread-safe.
     */
    public static final class Builder {

        private static final int VOTERS_DEFAULT = 3;

        private final List<NodeAddress> nodes = new ArrayList<>();
        private TlsConfig tls;
        private ServerIdentity serverIdentity = ServerIdentity.anyNode();
        private AddressResolver addressResolver = AddressResolver.identity();
        private int voters = VOTERS_DEFAULT;
        private ClusterSettings settings = ClusterSettings.defaults();

        private Builder() {}

        /**
         * Adds a node, as its certificate names it ({@code spiffe://<domain>/node/<host>:<port>}).
         * The first {@link #voters(int)} nodes vote; the others are read-only learners.
         *
         * @param hostPort {@code host:port}, or {@code [ipv6]:port}
         * @return this builder
         * @throws IllegalArgumentException when the text is not an address, the host has a character
         *                                  a member address may not have, or the node is listed twice
         */
        public Builder node(String hostPort) {
            NodeAddress a = NodeAddress.parse(hostPort);
            Names.memberHost(a.host());

            if (nodes.contains(a)) {
                throw new IllegalArgumentException("node " + a + " is listed twice");
            }

            nodes.add(a);
            return this;
        }

        /**
         * Sets the TLS material. Required.
         *
         * @param tls the client certificate, key and server CA
         * @return this builder
         */
        public Builder tls(TlsConfig tls) {
            this.tls = Objects.requireNonNull(tls, "tls");
            return this;
        }

        /**
         * Sets the server identity to accept, as
         * {@link com.ratchetrelay.client.RatchetClient.Builder#serverIdentity(String)} does.
         *
         * @param pattern the pattern
         * @return this builder
         * @throws IllegalArgumentException when it is not a SPIFFE ID with a path, or has a {@code *}
         *                                  that is not the last character
         */
        public Builder serverIdentity(String pattern) {
            this.serverIdentity = ServerIdentity.pattern(pattern);
            return this;
        }

        /**
         * Sets how the node addresses are mapped to addresses to dial, for nodes behind NAT or port
         * mapping. Default: {@link AddressResolver#identity()}.
         *
         * @param resolver the resolver
         * @return this builder
         */
        public Builder addressResolver(AddressResolver resolver) {
            this.addressResolver = Objects.requireNonNull(resolver, "resolver");
            return this;
        }

        /**
         * Sets how many of the first nodes vote. Default 3.
         *
         * @param voters 3 or 5
         * @return this builder
         * @throws IllegalArgumentException for another number
         */
        public Builder voters(int voters) {
            if (voters != 3 && voters != 5) {
                throw new IllegalArgumentException("voters must be 3 or 5: " + voters);
            }

            this.voters = voters;
            return this;
        }

        /**
         * Sets the cluster-wide settings. Default {@link ClusterSettings#defaults()}.
         *
         * @param settings the settings
         * @return this builder
         */
        public Builder settings(ClusterSettings settings) {
            this.settings = Objects.requireNonNull(settings, "settings");
            return this;
        }

        /**
         * Builds the founder. It connects to nothing yet.
         *
         * @return the founder
         * @throws IllegalStateException when no TLS configuration is set, there are fewer than 3 or
         *                               more than 16 nodes, or fewer nodes than voters, or
         *                               {@code minVoters} of the settings is above the voters
         */
        public ClusterFounder build() {
            if (tls == null) {
                throw new IllegalStateException("no TLS configuration: call tls(TlsConfig)");
            }

            if (nodes.size() < FoundFrames.NODES_MIN || nodes.size() > FoundFrames.NODES_MAX) {
                throw new IllegalStateException(
                        "a cluster is founded with "
                                + FoundFrames.NODES_MIN
                                + " to "
                                + FoundFrames.NODES_MAX
                                + " nodes: "
                                + nodes.size()
                                + " given");
            }

            if (voters > nodes.size()) {
                throw new IllegalStateException(
                        voters
                                + " voters need at least "
                                + voters
                                + " nodes: "
                                + nodes.size()
                                + " given");
            }

            if (settings.minVoters() > voters) {
                throw new IllegalStateException(
                        "minVoters "
                                + settings.minVoters()
                                + " is above the "
                                + voters
                                + " voters");
            }

            return new ClusterFounder(this);
        }
    }
}
