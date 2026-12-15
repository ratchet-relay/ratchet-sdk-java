package com.ratchetrelay.client.internal.routing;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.ConnectionListener;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ConnectionException.Failure;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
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
 * from redirects and answers), else to the primary node, which redirects them. When the primary
 * node answers {@code NO_LEADER} to a request sent to it as the primary ({@link #noLeaderAt}), the
 * next of the builder's nodes becomes the primary, so the caller's retry asks another node: a node
 * that lost its cluster group stays up and answers {@code NO_LEADER} to every such request.
 *
 * <p>{@code BUSY} to a request for a topic's data group ({@link #busyAt}) moves the primary in the
 * same way, and the node is forgotten as the leader of the topic's group: a node that lists the
 * group and does not have it open answers {@code BUSY} until an admin repairs it, when it can name
 * no other node. That covers {@code BEGIN}, {@code SUBSCRIBE}, {@code SAMPLE} and the previews of
 * a topic delete or update. A {@code PUBLISH} in a transaction follows a {@code BEGIN} that the
 * node took, and one with no reply gets no {@code ERROR}, so neither moves anything.
 *
 * <p>Publishes go to the leader of the topic's data group. The router remembers that node per topic
 * (learnt from redirects and answers) and else sends to the primary node, which redirects. A
 * publish with no reply ({@link #sendNoReply}) is kept in a {@link ResendBuffer} for a while: a
 * {@code REDIRECT} that names it sends it again, from a background thread, to the node it names.
 *
 * <p>A subscription also gets a connection of its own ({@link #openSubscriptionConnection}): the
 * server ties it to the connection, and closing the connection ends it. Its pushed frames go to its
 * {@link PushListener}.
 *
 * <p>A session gets connections of its own ({@link #openSessionConnection}), since the server keeps
 * one open transaction per connection. They are not shared and not used for other requests; the
 * router closes them when it closes.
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

    /**
     * Receives the frames a server pushes on a subscription connection: {@code MESSAGE},
     * {@code BATCH}, and an {@code ERROR} with request id 0, which ends the subscription. Called on
     * the reader thread: do not block.
     */
    public interface PushListener {
        /**
         * A pushed frame arrived.
         *
         * @param type the frame type
         * @param body the body
         */
        void onPush(int type, byte[] body);

        /**
         * The connection is closed. Called once.
         *
         * @param cause why, or {@code null} for a close by this client
         */
        void onClosed(RatchetException cause);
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

    /** Told of every dial; null for none. */
    private final ConnectionListener listener;

    /**
     * The advertised address a dialed address was resolved from, last: for the exceptions and the
     * listener, which name both. An address that was never resolved (a node of the builder) is its
     * own advertised address.
     */
    private final Map<NodeAddress, NodeAddress> advertisedOf = new ConcurrentHashMap<>();

    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final int maxRedirects;

    /** Most topics whose leader is remembered; the map is emptied when it passes this. */
    static final int TOPIC_LEADERS_MAX = 10_000;

    private final Map<NodeAddress, Connection> connections = new ConcurrentHashMap<>();
    private final Set<Connection> sessionConnections = ConcurrentHashMap.newKeySet();
    private final Map<Connection, PushListener> pushListeners = new ConcurrentHashMap<>();
    private final Map<String, NodeAddress> topicLeaders = new ConcurrentHashMap<>();
    private final ResendBuffer resendBuffer;

    /** Guards {@link #resender}; never held during network I/O, so a reader thread may take it. */
    private final ReentrantLock resenderLock = new ReentrantLock();

    /** Sends redirected no-reply publishes again; made at the first one. */
    private ExecutorService resender;

    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

    /** Held while a connection opens or the router closes: never {@code synchronized} (virtual threads). */
    private final ReentrantLock openLock = new ReentrantLock();

    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile NodeAddress primary;

    /** Where the builder's nodes are tried from: moved past a primary with no leader or busy. */
    private volatile int seedStart;

    private volatile NodeAddress clusterLeader;
    private volatile boolean closed;
    private volatile ServerHello firstHello;

    private Router(
            List<NodeAddress> seeds,
            SSLContext context,
            ServerIdentity identity,
            AddressResolver resolver,
            ConnectionListener listener,
            Duration connectTimeout,
            Duration requestTimeout,
            int maxRedirects) {
        this.seeds = new ArrayList<>(seeds);
        this.context = context;
        this.identity = identity;
        this.resolver = resolver;
        this.listener = listener;
        this.connectTimeout = connectTimeout;
        this.requestTimeout = requestTimeout;
        this.maxRedirects = maxRedirects;
        this.resendBuffer = new ResendBuffer(requestTimeout.toNanos());
    }

    /**
     * Connects to the first node of the list that answers. A TLS failure or a refusal the server
     * marks as final ends the attempt at once, since the other nodes would give the same answer.
     *
     * @param listener told of every dial, or {@code null}
     * @return the router, with its primary connection open
     * @throws ConnectionException when no node can be reached
     * @throws com.ratchetrelay.client.exception.TlsException when TLS fails
     * @throws ServerException     when the server refuses the client
     */
    public static Router connect(
            List<NodeAddress> seeds,
            SSLContext context,
            ServerIdentity identity,
            AddressResolver resolver,
            ConnectionListener listener,
            Duration connectTimeout,
            Duration requestTimeout,
            int maxRedirects) {
        Router router =
                new Router(
                        seeds,
                        context,
                        identity,
                        resolver,
                        listener,
                        connectTimeout,
                        requestTimeout,
                        maxRedirects);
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
        return send(null, route == Route.CLUSTER_LEADER, true, what, type, body, replyType);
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
    public Reply callNode(
            NodeAddress node, String what, int type, IntFunction<byte[]> body, int replyType) {
        return send(Objects.requireNonNull(node, "node"), false, true, what, type, body, replyType);
    }

    /**
     * Sends a request to one node only and waits for its reply. A {@code REDIRECT} is a protocol
     * error: the request is never sent to another node in its place. For requests about the node
     * itself, such as {@code HEALTH}, which the server never redirects.
     *
     * @param node      the node, as it advertises itself (the resolver maps it)
     * @param what      what the request does, for messages
     * @param type      the request frame type
     * @param body      makes the body for a request id
     * @param replyType the frame type of a successful reply
     * @return the reply
     * @see #call(Route, String, int, IntFunction, int)
     */
    public Reply callNodeOnly(
            NodeAddress node, String what, int type, IntFunction<byte[]> body, int replyType) {
        return send(
                resolve(Objects.requireNonNull(node, "node")),
                false,
                false,
                what,
                type,
                body,
                replyType);
    }

    /**
     * Opens the connection to one node, when none is open, and sends no request: the TLS handshake
     * and the hello prove that the node can be reached and is a node this client trusts.
     *
     * @param node the node, as it advertises itself (the resolver maps it)
     * @throws ConnectionException when the node cannot be reached
     * @throws com.ratchetrelay.client.exception.TlsException when TLS fails
     * @throws ServerException     when the node refuses the client
     */
    public void connectNode(NodeAddress node) {
        connectionTo(resolve(Objects.requireNonNull(node, "node")));
    }

    /**
     * Closes the connection to one node, if one is open, without a warning: for a node that is
     * known to close it soon (one that restarts after founding). A later request opens a new one.
     *
     * @param node the node, as it advertises itself (the resolver maps it)
     */
    public void disconnectNode(NodeAddress node) {
        Connection c = connections.get(resolve(Objects.requireNonNull(node, "node")));

        if (c != null) {
            c.close();
        }
    }

    private Reply send(
            NodeAddress pinned,
            boolean toLeader,
            boolean followRedirects,
            String what,
            int type,
            IntFunction<byte[]> body,
            int replyType) {
        long deadline = System.nanoTime() + requestTimeout.toNanos();
        NodeAddress target = pinned != null ? pinned : toLeader ? clusterLeader : null;
        boolean fromHint = pinned == null && target != null;
        int redirects = 0;

        for (; ; ) {
            Connection c;
            boolean toPrimary = target == null;

            try {
                c = toPrimary ? primaryConnection() : connectionTo(target);
            } catch (ConnectionException | ServerException e) {
                if (!fromHint || !(e instanceof ConnectionException || isStopping(e))) {
                    throw e;
                }

                // The node last known to lead is gone: ask the primary node, which redirects.
                LOG.log(
                        System.Logger.Level.DEBUG,
                        "cannot reach {0}, the last known leader: {1}",
                        target,
                        e.getMessage());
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
                    if (!followRedirects) {
                        c.close();
                        throw c.failure(
                                "protocol error: "
                                        + c.address()
                                        + " redirected "
                                        + what
                                        + " ("
                                        + FrameType.name(type)
                                        + "), which only that node answers",
                                null,
                                Failure.PROTOCOL);
                    }

                    if (redirects == maxRedirects) {
                        throw new ConnectionException(
                                what
                                        + " was redirected more than "
                                        + maxRedirects
                                        + " times; the last redirect was from "
                                        + c.address());
                    }

                    redirects++;
                    target = follow(c, Redirect.decode(r.body));

                    if (toLeader) {
                        clusterLeader = target;
                    }

                    break;
                case FrameType.ERROR:
                    ErrorFrame error = ErrorFrame.decode(r.body);

                    ErrorCode code = WireErrorCodes.fromWire(error.code());

                    if (code == ErrorCode.STOPPING) {
                        stoppingAt(c.address());
                    } else if (toPrimary && code == ErrorCode.NO_LEADER) {
                        noLeaderAt(c.address());
                    } else if (toPrimary && !toLeader && code == ErrorCode.BUSY && forGroup(type)) {
                        busyAt(c.address());
                    }

                    throw refused(c.address(), what, error);
                default:
                    c.close();
                    throw c.failure(
                            "protocol error: "
                                    + c.address()
                                    + " answered "
                                    + what
                                    + " ("
                                    + FrameType.name(type)
                                    + ") with "
                                    + FrameType.name(r.type),
                            null,
                            Failure.PROTOCOL);
            }
        }
    }

    /**
     * Sends a request on one connection and waits for its reply, whatever its type: the caller
     * handles {@code REDIRECT}, {@code ERROR} and the rest. Sessions use it on their own connection.
     *
     * @param c    the connection
     * @param what what the request does, for messages
     * @param type the request frame type
     * @param body makes the body for a request id
     * @return the reply
     * @throws ConnectionException when no reply comes in the request timeout or the connection is lost
     */
    public Reply exchangeOn(Connection c, String what, int type, IntFunction<byte[]> body) {
        return exchange(c, what, type, body, System.nanoTime() + requestTimeout.toNanos());
    }

    /**
     * Sends a request that gets no reply, such as an {@code ACK}, on one connection.
     *
     * @param c    the connection
     * @param type the frame type
     * @param body makes the body for a request id
     * @throws ConnectionException when the write fails
     */
    public void sendOn(Connection c, int type, IntFunction<byte[]> body) {
        c.send(type, body.apply(nextRequestId()));
    }

    /**
     * Where a {@code REDIRECT} points, mapped by the {@link AddressResolver}.
     *
     * @param from the connection it came on; closed when the address is malformed
     * @param body the body of the {@code REDIRECT}
     * @return the address to dial
     * @throws ConnectionException when the redirect is malformed
     */
    public NodeAddress redirectTarget(Connection from, byte[] body) {
        return follow(from, Redirect.decode(body));
    }

    /**
     * The exception for an {@code ERROR} reply.
     *
     * @param node the node that sent it
     * @param what what was refused
     * @param body the body of the {@code ERROR}
     * @return a {@link ServerException}, or a {@link StaleVersionException} for a version code
     */
    public static RatchetException refusal(NodeAddress node, String what, byte[] body) {
        return refused(node, what, ErrorFrame.decode(body));
    }

    /**
     * The most redirects one request may follow.
     *
     * @return the limit from the builder
     */
    public int maxRedirects() {
        return maxRedirects;
    }

    /**
     * Tells the router that a node answered {@code NO_LEADER} to a request sent to it as the primary
     * node, or on a connection opened to it first ({@link #openSessionConnection} with no node).
     * When that node is the primary and the builder named more than one node, the next of the
     * builder's nodes becomes the primary: the next request that any node answers goes there, and
     * it connects when first needed. Nothing is sent again here.
     *
     * @param node the node that answered
     */
    public void noLeaderAt(NodeAddress node) {
        moveOn(node, "has no leader");
    }

    /**
     * Tells the router that a node answered {@code BUSY} to a request for a topic's data group. The
     * node may list the group and not have it open, which lasts until an admin repairs the node.
     * When the node is the primary, the next of the builder's nodes becomes the primary, as in
     * {@link #noLeaderAt}. Nothing is sent again here.
     *
     * @param node the node that answered
     */
    public void busyAt(NodeAddress node) {
        moveOn(node, "is busy");
    }

    /**
     * As {@link #busyAt(NodeAddress)}, for a request that names a topic: the node is also forgotten
     * as the leader of the topic's group, so the next request for the topic asks the primary node.
     *
     * @param topic the topic of the request
     * @param node  the node that answered
     */
    public void busyAt(String topic, NodeAddress node) {
        topicLeaders.remove(topic, node);
        busyAt(node);
    }

    /**
     * Tells the router that a node answered {@code STOPPING}, to a request or to the hello: it is
     * stopping and took nothing. It is forgotten as the leader of the cluster group and of every
     * topic's group, and when it is the primary, the next of the builder's nodes becomes the
     * primary, as in {@link #noLeaderAt}. Its connections stay open: what it took before still gets
     * its answer while it drains, and it closes them when it stops. Nothing is sent again here.
     *
     * @param node the node that answered
     */
    public void stoppingAt(NodeAddress node) {
        if (node.equals(clusterLeader)) {
            clusterLeader = null;
        }

        topicLeaders.values().removeIf(node::equals);
        moveOn(node, "is stopping");
    }

    /**
     * Tells whether a failure is a {@code STOPPING} refusal.
     *
     * @param e the failure
     * @return {@code true} for a {@link ServerException} with {@link ErrorCode#STOPPING}
     */
    public static boolean isStopping(RatchetException e) {
        return e instanceof ServerException
                && ((ServerException) e).errorCode() == ErrorCode.STOPPING;
    }

    /** The requests that any node takes for a topic's data group, apart from the session's. */
    private static boolean forGroup(int type) {
        return type == FrameType.SAMPLE
                || type == FrameType.TOPIC_DROP
                || type == FrameType.TOPIC_ALTER;
    }

    private void moveOn(NodeAddress node, String why) {
        if (seeds.size() < 2) {
            return;
        }

        openLock.lock();

        try {
            if (!node.equals(currentPrimary())) {
                return;
            }

            int next = (seeds.indexOf(node) + 1) % seeds.size();
            seedStart = next;
            primary = null;
            LOG.log(
                    System.Logger.Level.INFO,
                    "{0} {1}: the primary node is now the next one, {2}",
                    node,
                    why,
                    seeds.get(next));
        } finally {
            openLock.unlock();
        }
    }

    /**
     * The time to wait for the reply to a request.
     *
     * @return the timeout from the builder
     */
    public Duration requestTimeout() {
        return requestTimeout;
    }

    /**
     * The node last known to lead the data group of a topic.
     *
     * @param topic the topic
     * @return the node, or null when not known
     */
    public NodeAddress topicLeader(String topic) {
        return topicLeaders.get(topic);
    }

    /**
     * Remembers the node that leads the data group of a topic, or forgets it.
     *
     * @param topic the topic
     * @param node  the node, or null to forget
     */
    public void topicLeader(String topic, NodeAddress node) {
        if (node == null) {
            topicLeaders.remove(topic);
            return;
        }

        if (topicLeaders.size() >= TOPIC_LEADERS_MAX && !topicLeaders.containsKey(topic)) {
            topicLeaders.clear();
        }

        topicLeaders.put(topic, node);
    }

    /**
     * Sends a {@code PUBLISH} that has no reply to the leader of the topic's group, or to the primary
     * node when the leader is not known. A {@code REDIRECT} for it sends it again later, from a
     * background thread; when that fails the message is lost and a warning is logged.
     *
     * @param topic the topic
     * @param what  what the request does, for log messages
     * @param body  makes the body for a request id; called again for each redirect
     * @param bytes the size of the value, which the resend buffer counts
     * @throws ConnectionException when no node can be reached or the write fails
     */
    public void sendNoReply(String topic, String what, IntFunction<byte[]> body, long bytes) {
        NodeAddress hint = topicLeaders.get(topic);
        Connection c = null;

        if (hint != null) {
            try {
                c = connectionTo(hint);
            } catch (ConnectionException | ServerException e) {
                if (!(e instanceof ConnectionException || isStopping(e))) {
                    throw e;
                }

                LOG.log(
                        System.Logger.Level.DEBUG,
                        "cannot reach {0}, the last known leader of topic {1}: {2}",
                        hint,
                        topic,
                        e.getMessage());
                topicLeaders.remove(topic, hint);
            }
        }

        if (c == null) {
            c = primaryConnection();
        }

        sendBuffered(c, new ResendBuffer.Entry(topic, what, body, bytes, c, 0));
    }

    private void sendBuffered(Connection c, ResendBuffer.Entry e) {
        int id = nextRequestId();
        resendBuffer.add(id, e);

        try {
            c.send(FrameType.PUBLISH, e.body.apply(id));
        } catch (RuntimeException failure) {
            resendBuffer.remove(id);
            throw failure;
        }
    }

    /** Called on a reader thread for a {@code REDIRECT} that no caller waits for. */
    private boolean redirectNoReply(Connection from, int id, byte[] body) {
        ResendBuffer.Entry e = resendBuffer.take(id, from);

        if (e == null) {
            return false;
        }

        if (e.redirects >= maxRedirects) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "lost a message: {0} was redirected more than {1} times",
                    e.what,
                    maxRedirects);
            return true;
        }

        NodeAddress target;

        try {
            target = redirectTarget(from, body);
        } catch (ConnectionException failure) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "lost a message: {0}: {1}",
                    e.what,
                    failure.getMessage());
            return true;
        }

        topicLeader(e.topic, target);
        ExecutorService r = resender();

        if (r == null) {
            LOG.log(System.Logger.Level.DEBUG, "lost a message: {0}: the client is closed", e.what);
            return true;
        }

        try {
            r.execute(() -> resend(e, target));
        } catch (RejectedExecutionException closed) {
            LOG.log(System.Logger.Level.DEBUG, "lost a message: {0}: the client is closed", e.what);
        }

        return true;
    }

    private void resend(ResendBuffer.Entry e, NodeAddress target) {
        try {
            Connection c = connectionTo(target);
            sendBuffered(c, e.resentOn(c));
        } catch (RuntimeException failure) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "lost a message: {0}, redirected to {1}: {2}",
                    e.what,
                    target,
                    failure.getMessage());
        }
    }

    private ExecutorService resender() {
        resenderLock.lock();

        try {
            if (closed) {
                return null;
            }

            if (resender == null) {
                resender =
                        Executors.newSingleThreadExecutor(task -> {
                            Thread t = new Thread(task, "ratchet-resend");
                            t.setDaemon(true);
                            return t;
                        });
            }

            return resender;
        } finally {
            resenderLock.unlock();
        }
    }

    /**
     * Opens a connection for a session: not shared, not kept for other requests. It goes to the node,
     * or else to the primary node, or else to the first seed that answers.
     *
     * @param node the node, or null for the primary node
     * @return the open connection
     * @throws ConnectionException   when the node cannot be reached
     * @throws IllegalStateException when the router is closed
     */
    public Connection openSessionConnection(NodeAddress node) {
        checkOpen();
        Connection c;

        if (node != null) {
            c = dial(node);
        } else {
            c = openFirstAnswering();
        }

        openLock.lock();

        try {
            if (closed) {
                c.close();
                throw new IllegalStateException("the client is closed");
            }

            sessionConnections.add(c);
        } finally {
            openLock.unlock();
        }

        if (!c.isOpen()) {
            // Lost before it was added: onClosed found nothing to remove.
            sessionConnections.remove(c);
        }

        return c;
    }

    /**
     * Opens a connection for a subscription, as {@link #openSessionConnection(NodeAddress)} does,
     * whose pushed frames and close go to a listener. The listener is set before any frame can
     * arrive for a subscription, since the subscription is opened on the connection afterwards.
     *
     * @param node     the node, or null for the primary node
     * @param listener receives pushed frames and the close
     * @return the open connection
     * @throws ConnectionException   when the node cannot be reached
     * @throws IllegalStateException when the router is closed
     */
    public Connection openSubscriptionConnection(NodeAddress node, PushListener listener) {
        Objects.requireNonNull(listener, "listener");
        Connection c = openSessionConnection(node);
        pushListeners.put(c, listener);

        if (!c.isOpen() && pushListeners.remove(c) != null) {
            // Lost before the listener was set: tell it now.
            listener.onClosed(
                    c.failure(
                            "the connection to " + c.address() + " was lost",
                            null,
                            Failure.CLOSED));
        }

        return c;
    }

    private Connection openFirstAnswering() {
        List<NodeAddress> order = new ArrayList<>();
        NodeAddress p = primary;

        if (p != null) {
            order.add(p);
        }

        for (NodeAddress s : seedOrder()) {
            if (!s.equals(p)) {
                order.add(s);
            }
        }

        List<RatchetException> failures = new ArrayList<>();
        ConnectionException last = null;

        for (NodeAddress node : order) {
            try {
                return dial(node);
            } catch (ConnectionException e) {
                failures.add(e);
                last = e;
            } catch (RatchetException e) {
                if (!e.isRetryable() || order.size() < 2) {
                    // TLS failures and final refusals are the same on every node.
                    throw e;
                }

                // A node that refused the hello for now, as one that stops: try the next.
                failures.add(e);
            }
        }

        if (last == null) {
            throw noNodeTook(order, failures);
        }

        throw noneOf(order, failures, last);
    }

    /** Every node of a list refused the hello for now: each refusal is a suppressed exception. */
    private static ConnectionException noNodeTook(
            List<NodeAddress> nodes, List<RatchetException> failures) {
        ConnectionException none =
                new ConnectionException("no node of " + nodes + " took the connection");

        for (RatchetException e : failures) {
            none.addSuppressed(e);
        }

        return none;
    }

    /**
     * The failure of a list of nodes: the one failure of a list of one, else a failure that names
     * no node, with the last connection failure as its cause and every node's failure, in the
     * order they were dialed, as its suppressed exceptions.
     */
    private static ConnectionException noneOf(
            List<NodeAddress> nodes,
            List<? extends RatchetException> failures,
            ConnectionException last) {
        if (nodes.size() == 1) {
            return last;
        }

        ConnectionException all =
                new ConnectionException(
                        "cannot connect to any node of " + nodes + ": " + last.getMessage(), last);

        for (RatchetException e : failures) {
            all.addSuppressed(e);
        }

        return all;
    }

    /**
     * Opens a connection to a dialed address and tells the listener how it went. The listener runs
     * on this thread; what it throws is logged and dropped.
     */
    private Connection dial(NodeAddress node) {
        NodeAddress advertised = advertisedOf.getOrDefault(node, node);
        Connection c;

        try {
            c = Connection.open(advertised, node, context, identity, connectTimeout, this);
        } catch (RatchetException e) {
            if (isStopping(e)) {
                stoppingAt(node);
            }

            if (listener != null) {
                try {
                    listener.failed(advertised, node, e);
                } catch (RuntimeException thrown) {
                    listenerThrew("failed", node, thrown);
                }
            }

            throw e;
        }

        if (listener != null) {
            try {
                listener.connected(advertised, node);
            } catch (RuntimeException thrown) {
                listenerThrew("connected", node, thrown);
            }
        }

        return c;
    }

    private static void listenerThrew(String method, NodeAddress node, RuntimeException thrown) {
        LOG.log(
                System.Logger.Level.WARNING,
                "the connection listener threw from " + method + " for " + node,
                thrown);
    }

    private NodeAddress follow(Connection from, Redirect redirect) {
        NodeAddress advertised;

        try {
            advertised = NodeAddress.of(redirect.host(), redirect.port());
        } catch (IllegalArgumentException e) {
            from.close();
            throw from.failure(
                    "protocol error: "
                            + from.address()
                            + " redirected to a bad address: "
                            + e.getMessage(),
                    e,
                    Failure.PROTOCOL);
        }

        NodeAddress dial = resolve(advertised);
        LOG.log(
                System.Logger.Level.DEBUG,
                "{0} redirected to {1} (dial {2}, term {3})",
                from.address(),
                advertised,
                dial,
                Long.toUnsignedString(redirect.term()));
        return dial;
    }

    /** The address to dial for an address a node advertises. */
    private NodeAddress resolve(NodeAddress advertised) {
        NodeAddress dial = resolver.resolve(advertised);

        if (dial == null) {
            throw new NullPointerException("the AddressResolver returned null for " + advertised);
        }

        advertisedOf.put(dial, advertised);
        return dial;
    }

    private static RatchetException refused(NodeAddress node, String what, ErrorFrame e) {
        ErrorCode code = WireErrorCodes.fromWire(e.code());
        String message = "server " + node + " refused to " + what;

        if (code == ErrorCode.ACL_VERSION || code == ErrorCode.TOPIC_VERSION) {
            return new StaleVersionException(
                    message
                            + ": "
                            + code
                            + " ("
                            + e.code()
                            + "): it changed since the snapshot the change was built from; read it again and rebuild the change");
        }

        return new ServerException(code, e.code(), message);
    }

    private int nextRequestId() {
        int id = nextId.getAndIncrement();

        if (id == 0) {
            id = nextId.getAndIncrement();
        }

        return id;
    }

    private Reply exchange(
            Connection c, String what, int type, IntFunction<byte[]> body, long deadline) {
        int id = nextRequestId();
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
            throw c.failure(
                    "no reply from "
                            + c.address()
                            + " to "
                            + what
                            + " in "
                            + requestTimeout.toMillis()
                            + " ms; the outcome is unknown",
                    e,
                    Failure.TIMED_OUT);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();

            if (cause instanceof RatchetException) {
                throw (RatchetException) cause;
            }

            throw c.failure(
                    what + " on " + c.address() + " failed: " + cause, cause, Failure.OTHER);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw c.failure(
                    "interrupted while waiting for " + c.address() + " to " + what,
                    e,
                    Failure.OTHER);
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

    /** The primary node, or before it connects again after a move, the node that it will try first. */
    private NodeAddress currentPrimary() {
        NodeAddress p = primary;
        return p != null ? p : seeds.get(seedStart);
    }

    /** The builder's nodes, from the one after a primary that was moved past, around to the rest. */
    private List<NodeAddress> seedOrder() {
        int start = seedStart;
        List<NodeAddress> order = new ArrayList<>(seeds.size());

        for (int i = 0; i < seeds.size(); i++) {
            order.add(seeds.get((start + i) % seeds.size()));
        }

        return order;
    }

    /** Called with the open lock held. */
    private Connection connectSeeds() {
        List<RatchetException> failures = new ArrayList<>();
        ConnectionException last = null;

        for (NodeAddress node : seedOrder()) {
            Connection open = connections.get(node);

            if (open != null && open.isOpen()) {
                // Already connected, for example as the cluster leader.
                primary = node;
                return open;
            }

            try {
                Connection c = open(node);
                primary = node;
                return c;
            } catch (ConnectionException e) {
                failures.add(e);
                last = e;
                LOG.log(
                        System.Logger.Level.DEBUG,
                        "cannot connect to {0}: {1}",
                        node,
                        e.getMessage());
            } catch (RatchetException e) {
                if (e.isRetryable() && seeds.size() > 1) {
                    failures.add(e);
                    LOG.log(System.Logger.Level.DEBUG, "{0} refused: {1}", node, e.getMessage());
                    continue;
                }

                // TLS failures and final refusals are the same on every node.
                throw e;
            }
        }

        if (last == null) {
            throw noNodeTook(seeds, failures);
        }

        throw noneOf(seeds, failures, last);
    }

    /** Called with the open lock held. */
    private Connection open(NodeAddress node) {
        Connection c = dial(node);
        connections.put(node, c);
        LOG.log(System.Logger.Level.INFO, "connected to {0}", node);
        return c;
    }

    /**
     * Tells whether {@link #close()} was called.
     *
     * @return {@code true} once closed
     */
    public boolean isClosed() {
        return closed;
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("the client is closed");
        }
    }

    @Override
    public void onFrame(Connection connection, int type, byte[] body) {
        if (type == FrameType.MESSAGE || type == FrameType.BATCH) {
            // These start with a subscription id, not a request id.
            push(connection, type, body);
            return;
        }

        int id;

        try {
            id = Protocol.requestId(body);
        } catch (ConnectionException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "dropped a {0} frame from {1}: {2}",
                    FrameType.name(type),
                    connection.address(),
                    e.getMessage());
            return;
        }

        if (id == 0 && type == FrameType.ERROR) {
            // Request id 0 is never used: the server ends a subscription. With STOPPING, at the end
            // of a drain, the node is passed over first, so the subscription subscribes again
            // through another node.
            if (pushedStopping(body)) {
                stoppingAt(connection.address());
            }

            push(connection, type, body);
            return;
        }

        Pending p = pending.get(id);

        if ((p == null || p.connection != connection)
                && type == FrameType.REDIRECT
                && redirectNoReply(connection, id, body)) {
            return;
        }

        if (p == null || p.connection != connection) {
            // A reply that came after its request timed out, or a frame this client does not use
            // yet.
            LOG.log(
                    System.Logger.Level.DEBUG,
                    "dropped a {0} frame for request {1} from {2}: nobody waits for it",
                    FrameType.name(type),
                    Integer.toUnsignedString(id),
                    connection.address());
            return;
        }

        p.reply.complete(new Reply(connection.address(), type, body));
    }

    /** Tells whether a pushed {@code ERROR} is {@code STOPPING}; a corrupt one is the listener's. */
    private static boolean pushedStopping(byte[] body) {
        try {
            return WireErrorCodes.fromWire(ErrorFrame.decode(body).code()) == ErrorCode.STOPPING;
        } catch (ConnectionException e) {
            return false;
        }
    }

    private void push(Connection connection, int type, byte[] body) {
        PushListener l = pushListeners.get(connection);

        if (l == null) {
            LOG.log(
                    System.Logger.Level.DEBUG,
                    "dropped a pushed {0} frame from {1}: no subscription on the connection",
                    FrameType.name(type),
                    connection.address());
            return;
        }

        l.onPush(type, body);
    }

    @Override
    public void onClosed(Connection connection, RatchetException cause) {
        connections.remove(connection.address(), connection);
        sessionConnections.remove(connection);
        PushListener l = pushListeners.remove(connection);
        RatchetException failure =
                cause != null
                        ? cause
                        : connection.failure(
                                "the connection to " + connection.address() + " is closed",
                                null,
                                Failure.CLOSED);

        for (Pending p : pending.values()) {
            if (p.connection == connection) {
                p.reply.completeExceptionally(failure);
            }
        }

        if (l != null) {
            l.onClosed(cause);
        }
    }

    /**
     * Closes every connection. Requests that wait fail with a {@link ConnectionException}; later ones
     * throw {@link IllegalStateException}.
     */
    public void close() {
        List<Connection> open;
        ExecutorService r;
        openLock.lock();

        try {
            if (closed) {
                return;
            }

            closed = true;
            open = new ArrayList<>(connections.values());
            open.addAll(sessionConnections);
        } finally {
            openLock.unlock();
        }

        resenderLock.lock();

        try {
            r = resender;
        } finally {
            resenderLock.unlock();
        }

        if (r != null) {
            r.shutdownNow();
        }

        for (Connection c : open) {
            c.close();
        }
    }
}
