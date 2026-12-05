package com.ratchetrelay.client.internal.routing;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.StaleVersionException;
import com.ratchetrelay.client.internal.net.Connection;
import com.ratchetrelay.client.internal.net.FrameHandler;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Redirect;
import com.ratchetrelay.client.internal.protocol.ServerHello;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntFunction;

import javax.net.ssl.SSLContext;

/**
 * Sends requests and waits for their replies. Each request gets a request id; the reader thread of a
 * connection hands the reply with that id back to the waiting caller. A {@code REDIRECT} sends the
 * request again, with a new id, to the node it names (mapped by the {@link AddressResolver}), at most
 * {@code maxRedirects} times. An {@code ERROR} becomes a {@link ServerException}, or a
 * {@link StaleVersionException} for {@code ACL_VERSION} and {@code TOPIC_VERSION}.
 *
 * <p>One connection is kept per node and opened when first needed, also again after it was lost.
 * Requests that any node answers go to the primary node: the first of the builder's nodes that took
 * a connection. Requests for the cluster group leader go to the last node known to lead it (learnt
 * from redirects and answers), else to the primary node, which redirects them.
 *
 * <p>The reference is the server's {@code src/client/client_request.c}. Unlike it, a
 * {@code NO_LEADER} is thrown (retryable), not retried here.
 */
public final class Router implements FrameHandler {

    private static final System.Logger LOG = System.getLogger("com.ratchetrelay.client");

    /** Where a request goes first. */
    public enum Route {
        /** Any node answers: the primary node. */
        ANY,
        /** The leader of the cluster group: topic and ACL changes. */
        CLUSTER_LEADER
    }

    /** A reply that matched its request. */
    public static final class Reply {
        private final NodeAddress node;
        private final int type;
        private final byte[] body;

        Reply(NodeAddress node, int type, byte[] body) {
            this.node = node;
            this.type = type;
            this.body = body;
        }

        /** The node that answered: the address that was dialled. */
        public NodeAddress node() {
            return node;
        }

        public int type() {
            return type;
        }

        public byte[] body() {
            return body;
        }
    }

    /** A request that waits for its reply on one connection. */
    private static final class Pending {
        final Connection connection;
        final CompletableFuture<Reply> reply = new CompletableFuture<>();

        Pending(Connection connection) {
            this.connection = connection;
        }
    }

    private final List<NodeAddress> seeds;
    private final SSLContext context;
    private final ServerIdentity identity;
    private final AddressResolver resolver;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final int maxRedirects;

    private final Map<NodeAddress, Connection> connections = new ConcurrentHashMap<>();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    /** Held while a connection opens or the router closes: never {@code synchronized} (virtual threads). */
    private final ReentrantLock openLock = new ReentrantLock();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile NodeAddress primary;
    private volatile NodeAddress clusterLeader;
    private volatile boolean closed;
    private volatile ServerHello firstHello;

    private Router(List<NodeAddress> seeds, SSLContext context, ServerIdentity identity, AddressResolver resolver,
                   Duration connectTimeout, Duration requestTimeout, int maxRedirects) {
        this.seeds = new ArrayList<>(seeds);
        this.context = context;
        this.identity = identity;
        this.resolver = resolver;
        this.connectTimeout = connectTimeout;
        this.requestTimeout = requestTimeout;
        this.maxRedirects = maxRedirects;
    }

    /**
     * Connects to the first node of the list that answers. A TLS failure or a refusal the server
     * marks as final ends the attempt at once, since the other nodes would give the same answer.
     *
     * @return the router, with its primary connection open
     * @throws ConnectionException when no node can be reached
     * @throws com.ratchetrelay.client.exception.TlsException when TLS fails
     * @throws ServerException     when the server refuses the client
     */
    public static Router connect(List<NodeAddress> seeds, SSLContext context, ServerIdentity identity,
                                 AddressResolver resolver, Duration connectTimeout, Duration requestTimeout,
                                 int maxRedirects) {
        Router router = new Router(seeds, context, identity, resolver, connectTimeout, requestTimeout, maxRedirects);
        router.openLock.lock();
        try {
            router.firstHello = router.connectSeeds().serverHello();
        } finally {
            router.openLock.unlock();
        }
        return router;
    }

    /**
     * The hello of the first connection.
     *
     * @return the server hello
     */
    public ServerHello firstHello() {
        return firstHello;
    }

    /**
     * Sends a request along a route and waits for its reply.
     *
     * @param route     where it goes first
     * @param what      what the request does, for messages ("create topic 'x'")
     * @param type      the request frame type
     * @param body      makes the body for a request id; called again for each redirect
     * @param replyType the frame type of a successful reply
     * @return the reply
     * @throws ServerException       when the server refuses the request
     * @throws StaleVersionException when the request was built from an old snapshot
     * @throws ConnectionException   when no reply comes in the request timeout, the connection is lost,
     *                               or the redirects pass the limit
     */
    public Reply call(Route route, String what, int type, IntFunction<byte[]> body, int replyType) {
        return send(null, route == Route.CLUSTER_LEADER, what, type, body, replyType);
    }

    /**
     * Sends a request to one node and waits for its reply. A redirect is still followed.
     *
     * @param node      the node
     * @param what      what the request does, for messages
     * @param type      the request frame type
     * @param body      makes the body for a request id
     * @param replyType the frame type of a successful reply
     * @return the reply
     * @see #call(Route, String, int, IntFunction, int)
     */
    public Reply callNode(NodeAddress node, String what, int type, IntFunction<byte[]> body, int replyType) {
        return send(Objects.requireNonNull(node, "node"), false, what, type, body, replyType);
    }

    private Reply send(NodeAddress pinned, boolean toLeader, String what, int type, IntFunction<byte[]> body,
                       int replyType) {
        long deadline = System.nanoTime() + requestTimeout.toNanos();
        NodeAddress target = pinned != null ? pinned : toLeader ? clusterLeader : null;
        boolean fromHint = pinned == null && target != null;
        int redirects = 0;
        for (;;) {
            Connection c;
            try {
                c = target == null ? primaryConnection() : connectionTo(target);
            } catch (ConnectionException e) {
                if (!fromHint) {
                    throw e;
                }
                // The node last known to lead is gone: ask the primary node, which redirects.
                LOG.log(System.Logger.Level.DEBUG, "cannot reach {0}, the last known leader: {1}", target, e.getMessage());
                clusterLeader = null;
                fromHint = false;
                target = null;
                continue;
            }
            fromHint = false;
            Reply r = exchange(c, what, type, body, deadline);
            if (r.type == replyType) {
                if (toLeader) {
                    clusterLeader = c.address();
                }
                return r;
            }
            switch (r.type) {
                case FrameType.REDIRECT:
                    if (redirects == maxRedirects) {
                        throw new ConnectionException(what + " was redirected more than " + maxRedirects
                            + " times; the last redirect was from " + c.address());
                    }
                    redirects++;
                    target = follow(c, Redirect.decode(r.body));
                    if (toLeader) {
                        clusterLeader = target;
                    }
                    break;
                case FrameType.ERROR:
                    throw refused(c.address(), what, ErrorFrame.decode(r.body));
                default:
                    c.close();
                    throw new ConnectionException("protocol error: " + c.address() + " answered " + what + " ("
                        + FrameType.name(type) + ") with " + FrameType.name(r.type));
            }
        }
    }

    private NodeAddress follow(Connection from, Redirect redirect) {
        NodeAddress advertised;
        try {
            advertised = NodeAddress.of(redirect.host(), redirect.port());
        } catch (IllegalArgumentException e) {
            from.close();
            throw new ConnectionException("protocol error: " + from.address() + " redirected to a bad address: "
                + e.getMessage(), e);
        }
        NodeAddress dial = resolver.resolve(advertised);
        if (dial == null) {
            throw new NullPointerException("the AddressResolver returned null for " + advertised);
        }
        LOG.log(System.Logger.Level.DEBUG, "{0} redirected to {1} (dial {2}, term {3})", from.address(), advertised,
            dial, Long.toUnsignedString(redirect.term()));
        return dial;
    }

    private static RatchetException refused(NodeAddress node, String what, ErrorFrame e) {
        ErrorCode code = WireErrorCodes.fromWire(e.code());
        String message = "server " + node + " refused to " + what;
        if (code == ErrorCode.ACL_VERSION || code == ErrorCode.TOPIC_VERSION) {
            return new StaleVersionException(message + ": " + code + " (" + e.code()
                + "): it changed since the snapshot the change was built from; read it again and rebuild the change");
        }
        return new ServerException(code, e.code(), message);
    }

    private Reply exchange(Connection c, String what, int type, IntFunction<byte[]> body, long deadline) {
        int id = nextId.getAndIncrement();
        if (id == 0) {
            id = nextId.getAndIncrement();
        }
        Pending p = new Pending(c);
        pending.put(id, p);
        try {
            c.send(type, body.apply(id));
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw new TimeoutException();
            }
            return p.reply.get(left, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new ConnectionException("no reply from " + c.address() + " to " + what + " in "
                + requestTimeout.toMillis() + " ms; the outcome is unknown", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RatchetException) {
                throw (RatchetException) cause;
            }
            throw new ConnectionException(what + " on " + c.address() + " failed: " + cause, cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted while waiting for " + c.address() + " to " + what, e);
        } finally {
            pending.remove(id);
        }
    }

    /** The connection to the primary node; after a loss, to the first seed that answers. */
    private Connection primaryConnection() {
        NodeAddress p = primary;
        Connection c = p == null ? null : connections.get(p);
        if (c != null && c.isOpen()) {
            return c;
        }
        openLock.lock();
        try {
            checkOpen();
            p = primary;
            c = p == null ? null : connections.get(p);
            if (c != null && c.isOpen()) {
                return c;
            }
            return connectSeeds();
        } finally {
            openLock.unlock();
        }
    }

    /** The connection to a node, opened when there is none. */
    private Connection connectionTo(NodeAddress node) {
        Connection c = connections.get(node);
        if (c != null && c.isOpen()) {
            return c;
        }
        openLock.lock();
        try {
            checkOpen();
            c = connections.get(node);
            if (c != null && c.isOpen()) {
                return c;
            }
            return open(node);
        } finally {
            openLock.unlock();
        }
    }

    /** Called with the open lock held. */
    private Connection connectSeeds() {
        ConnectionException last = null;
        for (NodeAddress node : seeds) {
            try {
                Connection c = open(node);
                primary = node;
                return c;
            } catch (ConnectionException e) {
                if (last != null) {
                    e.addSuppressed(last);
                }
                last = e;
                LOG.log(System.Logger.Level.DEBUG, "cannot connect to {0}: {1}", node, e.getMessage());
            } catch (RatchetException e) {
                if (e.isRetryable() && seeds.size() > 1) {
                    LOG.log(System.Logger.Level.DEBUG, "{0} refused: {1}", node, e.getMessage());
                    continue;
                }
                // TLS failures and final refusals are the same on every node.
                throw e;
            }
        }
        if (last == null) {
            throw new ConnectionException("no node of " + seeds + " took the connection");
        }
        if (seeds.size() == 1) {
            throw last;
        }
        throw new ConnectionException("cannot connect to any node of " + seeds + ": " + last.getMessage(), last);
    }

    /** Called with the open lock held. */
    private Connection open(NodeAddress node) {
        Connection c = Connection.open(node, context, identity, connectTimeout, this);
        connections.put(node, c);
        LOG.log(System.Logger.Level.INFO, "connected to {0}", node);
        return c;
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("the client is closed");
        }
    }

    @Override
    public void onFrame(Connection connection, int type, byte[] body) {
        int id;
        try {
            id = Protocol.requestId(body);
        } catch (ConnectionException e) {
            LOG.log(System.Logger.Level.WARNING, "dropped a {0} frame from {1}: {2}", FrameType.name(type),
                connection.address(), e.getMessage());
            return;
        }
        Pending p = pending.get(id);
        if (p == null || p.connection != connection) {
            // A reply that came after its request timed out, or a frame this client does not use yet.
            LOG.log(System.Logger.Level.DEBUG, "dropped a {0} frame for request {1} from {2}: nobody waits for it",
                FrameType.name(type), Integer.toUnsignedString(id), connection.address());
            return;
        }
        p.reply.complete(new Reply(connection.address(), type, body));
    }

    @Override
    public void onClosed(Connection connection, RatchetException cause) {
        connections.remove(connection.address(), connection);
        RatchetException failure = cause != null ? cause
            : new ConnectionException("the connection to " + connection.address() + " is closed");
        for (Pending p : pending.values()) {
            if (p.connection == connection) {
                p.reply.completeExceptionally(failure);
            }
        }
    }

    /**
     * Closes every connection. Requests that wait fail with a {@link ConnectionException}; later ones
     * throw {@link IllegalStateException}.
     */
    public void close() {
        List<Connection> open;
        openLock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            open = new ArrayList<>(connections.values());
        } finally {
            openLock.unlock();
        }
        for (Connection c : open) {
            c.close();
        }
    }
}
