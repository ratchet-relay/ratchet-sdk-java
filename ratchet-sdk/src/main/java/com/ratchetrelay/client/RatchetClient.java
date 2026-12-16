package com.ratchetrelay.client;

import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.cluster.Cluster;
import com.ratchetrelay.client.internal.impl.ClientImpl;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.client.messaging.TransactionId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A client of a Ratchet cluster. Thread-safe. Made by {@link #builder()}, which connects at once.
 *
 * <pre>{@code
 * try (RatchetClient client = RatchetClient.builder()
 *         .node("node1.example.org:7443")
 *         .tls(TlsConfig.fromPem(cert, key, ca))
 *         .build()) {
 *     ServerLimits limits = client.serverLimits();
 *     TopicInfo topic = client.admin().topics().create("orders", TopicOptions.defaults());
 *     client.send("orders", OutgoingMessage.of(MessageId.random(), value));
 * }
 * }</pre>
 */
public interface RatchetClient extends AutoCloseable {

    /**
     * Starts a builder.
     *
     * @return a new builder
     */
    static Builder builder() {
        return new Builder();
    }

    /**
     * Publishes a message on its own, with no reply: fire and forget. It goes to the leader of the
     * topic's data group. A node that does not lead it redirects, and the client sends the message
     * again from a background thread. The server drops a message it refuses (unknown topic, no
     * {@code publish} right, an extension's check) without a word, and the client logs a warning for
     * one it could not send again. Use a {@link Session} to know the outcome.
     *
     * @param topic   the topic
     * @param message the message
     * @throws IllegalArgumentException when the topic name is not valid, or the message is larger than
     *                                  the server takes
     * @throws com.ratchetrelay.client.exception.ConnectionException when no node can be reached or the
     *                                                               write fails
     * @throws IllegalStateException    when the client is closed
     */
    void send(String topic, OutgoingMessage message);

    /**
     * Opens a session for transactions. It connects at its first publish, on a connection of its own.
     *
     * @return a new session; close it when done
     * @throws IllegalStateException when the client is closed
     */
    Session openSession();

    /**
     * Opens a named subscription to a topic with the server's batch sizes. The server keeps the
     * cursor by name: a new name starts at the first message left in the topic, a known one resumes
     * after its last ack, and one whose next message retention deleted is refused (see {@link
     * com.ratchetrelay.client.messaging.SubscribeStart} to move it instead). It connects and subscribes before it returns, on a connection of its own.
     * A node that cannot answer from current state yet refuses with {@code NO_LEADER} or {@code
     * BUSY}: those refusals are tried again, with backoff, until the request timeout has passed.
     * When another consumer of the name is active, this one waits as a standby: {@link
     * Subscription#take()} blocks until it takes over.
     *
     * @param topic the topic
     * @param name  the subscription name: the topic name rule, at most 127 characters
     * @return the subscription; close it when done
     * @throws IllegalArgumentException when a name is not valid
     * @throws com.ratchetrelay.client.exception.ServerException with {@code DENIED} without the
     *         {@code consume} right, {@code UNKNOWN_TOPIC}, {@code CURSOR_BEHIND_RETENTION},
     *         {@code BAD_REQUEST} or {@code LIMIT};
     *         {@code NO_LEADER} or {@code BUSY} (retryable) when still refused after the request
     *         timeout
     * @throws com.ratchetrelay.client.exception.ConnectionException when no node can be reached
     * @throws IllegalStateException    when the client is closed
     */
    Subscription subscribe(String topic, String name);

    /**
     * Opens a named subscription to a topic, as {@link #subscribe(String, String)} does, with batch
     * sizes and a start of its own. The start applies only when the name has no usable place: a new
     * name, or one whose next message retention deleted; see {@link
     * com.ratchetrelay.client.messaging.SubscribeStart}.
     *
     * @param topic   the topic
     * @param name    the subscription name: the topic name rule, at most 127 characters
     * @param options the batch sizes and the start
     * @return the subscription; close it when done
     * @throws IllegalArgumentException when a name is not valid
     * @throws com.ratchetrelay.client.exception.ServerException with {@code DENIED} without the
     *         {@code consume} right, {@code UNKNOWN_TOPIC}, {@code CURSOR_BEHIND_RETENTION},
     *         {@code BAD_REQUEST} or {@code LIMIT};
     *         {@code NO_LEADER} or {@code BUSY} (retryable) when still refused after the request
     *         timeout
     * @throws com.ratchetrelay.client.exception.ConnectionException when no node can be reached
     * @throws IllegalStateException    when the client is closed
     */
    Subscription subscribe(String topic, String name, SubscribeOptions options);

    /**
     * Commits a prepared transaction. Any client with the certificate that prepared it may decide it,
     * as may an admin. A repeat of the same decision succeeds again.
     *
     * @param id the id from {@link Session#prepare()}
     * @throws com.ratchetrelay.client.exception.ServerException with {@code TXN_ABORTED} when it was
     *         rolled back, {@code TXN_UNKNOWN} when the server does not know the id;
     *         {@code BUSY} (retryable) when the leader cannot write now, for example during a leader
     *         transfer: nothing was decided; commit again with the same id
     * @throws com.ratchetrelay.client.exception.ConnectionException when no reply came: the outcome is
     *                                                               unknown; commit again
     */
    void commitPrepared(TransactionId id);

    /**
     * Rolls back a prepared transaction. A repeat of the same decision succeeds again.
     *
     * @param id the id from {@link Session#prepare()}
     * @throws com.ratchetrelay.client.exception.ServerException with {@code TXN_COMMITTED} when it was
     *         committed, {@code TXN_UNKNOWN} when the server does not know the id;
     *         {@code BUSY} (retryable) when the leader cannot write now, for example during a leader
     *         transfer: nothing was decided; roll back again with the same id
     * @throws com.ratchetrelay.client.exception.ConnectionException when no reply came: the outcome is
     *                                                               unknown; roll back again
     */
    void rollbackPrepared(TransactionId id);

    /**
     * The limits the server sent when this client connected.
     *
     * @return the limits
     */
    ServerLimits serverLimits();

    /**
     * Administration: topics and ACL rules. The caller needs the {@code admin} action for changes.
     *
     * @return the admin calls
     */
    Admin admin();

    /**
     * The cluster: its data groups. Reading needs {@code monitor} or {@code admin} on {@code *}.
     *
     * @return the cluster calls
     */
    Cluster cluster();

    /**
     * Closes the open subscriptions and the connections. Does nothing when the client is already
     * closed.
     */
    @Override
    void close();

    /**
     * Builds a {@link RatchetClient}. Not thread-safe.
     */
    final class Builder {

        private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
        private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);
        private static final int DEFAULT_MAX_REDIRECTS = 5;

        private final List<NodeAddress> nodes = new ArrayList<>();
        private TlsConfig tls;
        private ServerIdentity serverIdentity = ServerIdentity.anyNode();
        private AddressResolver addressResolver = AddressResolver.identity();
        private ConnectionListener connectionListener;
        private Duration connectTimeout = DEFAULT_CONNECT_TIMEOUT;
        private Duration requestTimeout = DEFAULT_REQUEST_TIMEOUT;
        private int maxRedirects = DEFAULT_MAX_REDIRECTS;

        private Builder() {}

        /**
         * Adds a node to connect to. Any node can answer: redirects find the right one. More than one
         * helps when a node is down, and when the node in use answers {@code NO_LEADER}, or {@code
         * BUSY} to a request for a topic (for example a node that lost its saved state, or one that
         * does not have the topic's data group open): the request still throws, as retryable, and
         * the next node in the order given takes the next one.
         *
         * @param hostPort {@code host:port}, or {@code [ipv6]:port}
         * @return this builder
         * @throws IllegalArgumentException when the text is not an address
         */
        public Builder node(String hostPort) {
            nodes.add(NodeAddress.parse(hostPort));
            return this;
        }

        /**
         * Adds a node to connect to.
         *
         * @param host the host
         * @param port the port, 1 to 65535
         * @return this builder
         * @throws IllegalArgumentException when the host or port is not valid
         */
        public Builder node(String host, int port) {
            nodes.add(NodeAddress.of(host, port));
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
         * Sets the server identity to accept: a SPIFFE ID, or a prefix that ends in {@code *}. The
         * default takes any SPIFFE ID whose path starts with {@code /node/};
         * {@code spiffe://example.org/node/*} also pins the trust domain.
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
         * Sets how addresses named by the server are mapped to addresses to dial. Default:
         * {@link AddressResolver#identity()}.
         *
         * @param resolver the resolver
         * @return this builder
         */
        public Builder addressResolver(AddressResolver resolver) {
            this.addressResolver = Objects.requireNonNull(resolver, "resolver");
            return this;
        }

        /**
         * Sets a listener that hears of every connection the client opens or fails to open, with
         * the address the server or the caller named and the address that was dialed. The first
         * calls come during {@link #build()}, for the nodes of this builder. Default: none.
         *
         * @param listener the listener; see {@link ConnectionListener} for its threading rule
         * @return this builder
         */
        public Builder connectionListener(ConnectionListener listener) {
            this.connectionListener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Sets the time to connect to a node: TCP, TLS and the hello. Default 10 seconds.
         *
         * @param timeout a positive duration
         * @return this builder
         */
        public Builder connectTimeout(Duration timeout) {
            this.connectTimeout = positive(timeout, "connectTimeout");
            return this;
        }

        /**
         * Sets the time to wait for the reply to a request. Default 30 seconds.
         *
         * @param timeout a positive duration
         * @return this builder
         */
        public Builder requestTimeout(Duration timeout) {
            this.requestTimeout = positive(timeout, "requestTimeout");
            return this;
        }

        /**
         * Sets how many redirects one request may follow. Default 5.
         *
         * @param maxRedirects 0 or more
         * @return this builder
         */
        public Builder maxRedirects(int maxRedirects) {
            if (maxRedirects < 0) {
                throw new IllegalArgumentException(
                        "maxRedirects must be 0 or more: " + maxRedirects);
            }

            this.maxRedirects = maxRedirects;
            return this;
        }

        /**
         * Connects to the first node that answers. A TLS failure or a refusal the server marks as
         * final ends the attempt at once, since the other nodes would give the same answer.
         *
         * @return the connected client
         * @throws IllegalStateException when no node or no TLS configuration is set
         * @throws com.ratchetrelay.client.exception.ConnectionException when no node can be reached
         * @throws com.ratchetrelay.client.exception.TlsException        when TLS fails
         * @throws com.ratchetrelay.client.exception.ServerException     when the server refuses the client
         */
        public RatchetClient build() {
            if (nodes.isEmpty()) {
                throw new IllegalStateException("no node: call node(\"host:port\") at least once");
            }

            if (tls == null) {
                throw new IllegalStateException("no TLS configuration: call tls(TlsConfig)");
            }

            return ClientImpl.connect(
                    new ArrayList<>(nodes),
                    tls.sslContext(),
                    serverIdentity,
                    addressResolver,
                    connectionListener,
                    connectTimeout,
                    requestTimeout,
                    maxRedirects);
        }

        private static Duration positive(Duration d, String name) {
            Objects.requireNonNull(d, name);

            if (d.isNegative() || d.isZero()) {
                throw new IllegalArgumentException(name + " must be positive: " + d);
            }

            return d;
        }
    }
}
