package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.RejectedException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TransactionLostException;
import com.ratchetrelay.client.internal.net.Connection;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.ExtRejected;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.internal.routing.Router;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.TransactionId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;

/**
 * {@link Session} over the transaction frames, on a connection of its own: the server keys the open
 * transaction to the connection. {@link #begin()} only marks the transaction; the first publish
 * sends {@code BEGIN} with its topic, which picks the data group, to the leader of that group
 * (following redirects, each to a new connection). Later requests of the transaction stay on that
 * connection: a {@code REDIRECT} for them means the staged messages are gone.
 *
 * <p>Whenever the transaction ends with the server's state unclear, the session closes its
 * connection: the server discards the open transaction of a closed connection.
 */
final class SessionImpl implements Session {

    private static final System.Logger LOG = System.getLogger("com.ratchetrelay.client");

    private enum State {
        /** No transaction. */
        NONE,
        /** {@code begin()} was called; {@code BEGIN} is not sent yet. */
        BEGUN,
        /** The server holds the open transaction. */
        OPEN
    }

    private final Router router;
    private final ServerLimits limits;
    private Connection connection;
    private State state = State.NONE;
    private boolean closed;

    SessionImpl(Router router, ServerLimits limits) {
        this.router = router;
        this.limits = limits;
    }

    @Override
    public void begin() {
        checkOpen();

        if (state != State.NONE) {
            throw new IllegalStateException(
                    "a transaction is already open: commit or roll it back first");
        }

        state = State.BEGUN;
    }

    @Override
    public PublishResult publish(String topic, OutgoingMessage message) {
        Objects.requireNonNull(message, "message");
        return publish(topic, Collections.singletonList(message)).get(0);
    }

    @Override
    public List<PublishResult> publish(String topic, List<OutgoingMessage> messages) {
        checkOpen();
        Names.topicName("topic name", topic);
        Objects.requireNonNull(messages, "messages");

        if (state == State.NONE) {
            throw new IllegalStateException(
                    "no transaction: call begin() first, or use RatchetClient.send()");
        }

        List<List<OutgoingMessage>> chunks = chunks(topic, messages, limits);

        if (chunks.isEmpty()) {
            return Collections.emptyList();
        }

        if (state == State.BEGUN) {
            sendBegin(topic);
        }

        List<PublishResult> results = new ArrayList<>(messages.size());

        for (List<OutgoingMessage> chunk : chunks) {
            results.addAll(publishChunk(topic, chunk));
        }

        return Collections.unmodifiableList(results);
    }

    /**
     * Splits messages into requests of at most {@link PublishFrame#COUNT_MAX} messages and the frame
     * size of the server. Checks every message first, so a bad one sends nothing.
     */
    static List<List<OutgoingMessage>> chunks(
            String topic, List<OutgoingMessage> messages, ServerLimits limits) {
        int topicBytes = topic.length();
        List<List<OutgoingMessage>> out = new ArrayList<>();
        List<OutgoingMessage> chunk = new ArrayList<>();
        long chunkBytes = PublishFrame.FIXED;

        for (int i = 0; i < messages.size(); i++) {
            OutgoingMessage m = messages.get(i);

            if (m == null) {
                throw new NullPointerException("message " + i + " is null");
            }

            long size = PublishFrame.messageBytes(topicBytes, m.value().length);
            checkSize(m, size, limits);

            if (chunk.size() == PublishFrame.COUNT_MAX
                    || chunkBytes + size > limits.maxFrameBytes()) {
                out.add(chunk);
                chunk = new ArrayList<>();
                chunkBytes = PublishFrame.FIXED;
            }

            chunk.add(m);
            chunkBytes += size;
        }

        if (!chunk.isEmpty()) {
            out.add(chunk);
        }

        return out;
    }

    /** A message the server would refuse for its size, or that does not fit a frame. */
    static void checkSize(OutgoingMessage m, long frameBytes, ServerLimits limits) {
        if (m.value().length > limits.maxMessageBytes()) {
            throw new IllegalArgumentException(
                    m
                            + " is larger than the "
                            + limits.maxMessageBytes()
                            + " bytes the server takes");
        }

        if (PublishFrame.FIXED + frameBytes > limits.maxFrameBytes()) {
            throw new IllegalArgumentException(
                    m + " does not fit in a frame of " + limits.maxFrameBytes() + " bytes");
        }
    }

    /** Sends {@code BEGIN} to the leader of the topic's group, on a connection to that node. */
    private void sendBegin(String topic) {
        String what = "begin a transaction on topic '" + topic + "'";
        NodeAddress target = router.topicLeader(topic);
        boolean fromHint = target != null;
        int redirects = 0;

        for (; ; ) {
            Connection c;

            try {
                c = connectionTo(target);
            } catch (ConnectionException | ServerException e) {
                if (fromHint && (e instanceof ConnectionException || Router.isStopping(e))) {
                    // The node last known to lead is gone or stopping: ask any node, which
                    // redirects.
                    router.topicLeader(topic, null);
                    fromHint = false;
                    target = null;
                    continue;
                }

                state = State.NONE;

                if (e instanceof ServerException) {
                    throw e;
                }

                throw new TransactionLostException("cannot " + what + ": " + e.getMessage(), e);
            } catch (RuntimeException e) {
                state = State.NONE;
                throw e;
            }

            fromHint = false;
            Router.Reply r =
                    exchange(c, what, FrameType.BEGIN, id -> TxnFrames.encodeBegin(id, topic));

            switch (r.type()) {
                case FrameType.BEGIN_OK:
                    TxnFrames.decodeBeginOk(r.body());
                    router.topicLeader(topic, c.address());
                    state = State.OPEN;
                    return;
                case FrameType.REDIRECT:
                    if (redirects == router.maxRedirects()) {
                        lose(c);
                        throw new TransactionLostException(
                                what
                                        + " was redirected more than "
                                        + router.maxRedirects()
                                        + " times; the last redirect was from "
                                        + c.address());
                    }

                    redirects++;

                    try {
                        target = router.redirectTarget(c, r.body());
                    } catch (ConnectionException e) {
                        lose(c);
                        throw new TransactionLostException(
                                "cannot " + what + ": " + e.getMessage(), e);
                    }

                    router.topicLeader(topic, target);
                    break;
                case FrameType.ERROR:
                    // Nothing is open on the server. Like any failed publish, it ends the
                    // transaction.
                    state = State.NONE;
                    ErrorCode code = WireErrorCodes.fromWire(ErrorFrame.decode(r.body()).code());

                    if (code == ErrorCode.STOPPING) {
                        // The node stops: the next BEGIN asks another node, on a new connection.
                        // Nothing was open yet, so nothing is lost.
                        router.stoppingAt(c.address());
                        lose(c);
                        throw Router.refusal(c.address(), what, r.body());
                    } else if (target == null && code == ErrorCode.NO_LEADER) {
                        // Sent to the primary node, or any node, with no leader known: the next
                        // BEGIN asks another node, on a new connection.
                        router.noLeaderAt(c.address());
                        lose(c);
                    } else if (code == ErrorCode.BUSY) {
                        // The node may not have the topic's group open: the next BEGIN asks the
                        // primary node, or the next node when this is the primary, on a new
                        // connection.
                        router.busyAt(topic, c.address());
                        lose(c);
                    }

                    throw refused(c, what, r.body());
                default:
                    throw protocolError(c, what, FrameType.BEGIN, r.type());
            }
        }
    }

    /** The session connection, to the node when one is named; another node replaces it. */
    private Connection connectionTo(NodeAddress node) {
        Connection c = connection;

        if (c != null && c.isOpen() && (node == null || c.address().equals(node))) {
            return c;
        }

        if (c != null) {
            c.close();
            connection = null;
        }

        connection = router.openSessionConnection(node);
        return connection;
    }

    private List<PublishResult> publishChunk(String topic, List<OutgoingMessage> chunk) {
        Connection c = connection;
        String what =
                "publish "
                        + chunk.size()
                        + (chunk.size() == 1 ? " message" : " messages")
                        + " to topic '"
                        + topic
                        + "'";
        Router.Reply r =
                exchange(
                        c,
                        what,
                        FrameType.PUBLISH,
                        id ->
                                PublishFrame.encode(
                                        id,
                                        PublishFrame.MODE_IN_TXN,
                                        PublishFrame.ACK_COMMIT,
                                        topic,
                                        chunk));

        switch (r.type()) {
            case FrameType.PUBLISH_OK:
                byte[] statuses = PublishFrame.decodeOk(r.body());

                if (statuses.length != chunk.size()) {
                    throw protocolError(
                            c,
                            what,
                            "answered "
                                    + chunk.size()
                                    + " messages with "
                                    + statuses.length
                                    + " statuses");
                }

                List<PublishResult> out = new ArrayList<>(statuses.length);

                for (byte s : statuses) {
                    if (s == PublishFrame.STATUS_OK) {
                        out.add(PublishResult.PUBLISHED);
                    } else if (s == PublishFrame.STATUS_CONFLICT) {
                        out.add(PublishResult.DUPLICATE);
                    } else {
                        throw protocolError(
                                c, what, "answered with the unknown status " + (s & 0xFF));
                    }
                }

                return out;
            case FrameType.ERROR:
                // The server aborted the transaction. BUSY needs no move here: the node had the
                // group open for the BEGIN, and the next BEGIN moves on if that has changed.
                state = State.NONE;
                throw refused(c, what, r.body());
            case FrameType.EXT_REJECTED:
                state = State.NONE;
                ExtRejected x = ExtRejected.decode(r.body());
                throw new RejectedException(
                        x.extension(),
                        x.code(),
                        x.text(),
                        "server "
                                + c.address()
                                + " refused to "
                                + what
                                + "; the transaction is rolled back");
            case FrameType.REDIRECT:
                lose(c);
                throw new TransactionLostException(
                        "cannot "
                                + what
                                + ": "
                                + c.address()
                                + " no longer leads the topic's data group, so the transaction is gone");
            default:
                throw protocolError(c, what, FrameType.PUBLISH, r.type());
        }
    }

    @Override
    public void commit() {
        checkOpen();

        if (state == State.NONE) {
            throw new IllegalStateException("no transaction: call begin() first");
        }

        if (state == State.BEGUN) {
            // Nothing was published: there is nothing to commit.
            state = State.NONE;
            return;
        }

        Connection c = connection;
        String what = "commit the transaction";
        Router.Reply r = decide(c, what, FrameType.COMMIT, id -> TxnFrames.encodeRef(id, null));
        state = State.NONE;

        switch (r.type()) {
            case FrameType.COMMIT_OK:
                TxnFrames.decodeCommitOk(r.body());
                return;
            case FrameType.ERROR:
                throw refusedDecision(c, what, r.body());
            default:
                throw protocolError(c, what, FrameType.COMMIT, r.type());
        }
    }

    @Override
    public TransactionId prepare() {
        checkOpen();

        if (state == State.NONE) {
            throw new IllegalStateException("no transaction: call begin() first");
        }

        if (state == State.BEGUN) {
            throw new IllegalStateException(
                    "nothing to prepare: publish a message in the transaction first");
        }

        Connection c = connection;
        String what = "prepare the transaction";
        Router.Reply r = decide(c, what, FrameType.PREPARE, TxnFrames::encodePrepare);
        state = State.NONE;

        switch (r.type()) {
            case FrameType.PREPARE_OK:
                byte[] id = TxnFrames.decodePrepareOk(r.body());

                try {
                    return Values.transactionId().fromWire(id);
                } catch (IllegalArgumentException e) {
                    throw protocolError(
                            c, what, "answered with a bad transaction id: " + e.getMessage());
                }
            case FrameType.REDIRECT:
                lose(c);
                throw new TransactionLostException(
                        "cannot "
                                + what
                                + ": "
                                + c.address()
                                + " no longer leads the topic's data group, so the transaction is gone");
            case FrameType.ERROR:
                throw refusedDecision(c, what, r.body());
            default:
                throw protocolError(c, what, FrameType.PREPARE, r.type());
        }
    }

    /**
     * Sends a commit or prepare. When no reply comes the outcome is unknown: the transaction ends
     * here and the connection is closed, which discards it on the server if it was not stored.
     */
    private Router.Reply decide(Connection c, String what, int type, IntFunction<byte[]> body) {
        try {
            return router.exchangeOn(c, what, type, body);
        } catch (ConnectionException e) {
            state = State.NONE;
            lose(c);
            throw new ConnectionException(
                    "cannot "
                            + what
                            + " on "
                            + c.address()
                            + ": "
                            + e.getMessage()
                            + "; the outcome is unknown",
                    e,
                    e.failure(),
                    c.advertised(),
                    c.address());
        }
    }

    @Override
    public void rollback() {
        checkOpen();

        if (state != State.OPEN) {
            state = State.NONE;
            return;
        }

        state = State.NONE;
        discard(connection);
    }

    @Override
    public boolean isInTransaction() {
        return state != State.NONE;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }

        if (state == State.OPEN) {
            discard(connection);
        }

        state = State.NONE;
        closed = true;
        Connection c = connection;
        connection = null;

        if (c != null) {
            c.close();
        }
    }

    /**
     * Sends {@code ROLLBACK} for the open transaction. When it fails the connection is closed, which
     * discards the transaction as well.
     */
    private void discard(Connection c) {
        try {
            Router.Reply r =
                    router.exchangeOn(
                            c,
                            "roll back the transaction",
                            FrameType.ROLLBACK,
                            id -> TxnFrames.encodeRef(id, null));

            if (r.type() == FrameType.ROLLBACK_OK) {
                TxnFrames.decodeRollbackOk(r.body());
                return;
            }

            LOG.log(
                    System.Logger.Level.DEBUG,
                    "{0} answered ROLLBACK with {1}: closing the session connection",
                    c.address(),
                    FrameType.name(r.type()));
        } catch (RatchetException e) {
            LOG.log(
                    System.Logger.Level.DEBUG,
                    "rollback on {0} failed: {1}: closing the session connection",
                    c.address(),
                    e.getMessage());
        }

        lose(c);
    }

    /**
     * A request of the open transaction. A lost connection or a timeout loses the transaction: the
     * connection is closed, so the server discards it.
     */
    private Router.Reply exchange(Connection c, String what, int type, IntFunction<byte[]> body) {
        try {
            return router.exchangeOn(c, what, type, body);
        } catch (ConnectionException e) {
            lose(c);
            throw new TransactionLostException(
                    "cannot " + what + ": " + e.getMessage() + "; the transaction is gone", e);
        }
    }

    /** Ends the transaction and closes the connection, so the server discards what it staged. */
    private void lose(Connection c) {
        state = State.NONE;
        c.close();

        if (connection == c) {
            connection = null;
        }
    }

    /**
     * An {@code ERROR} during the transaction: {@code TXN_ABORTED} means it is gone, and so does
     * {@code STOPPING}, since the node that holds it stops.
     */
    private RatchetException refused(Connection c, String what, byte[] body) {
        ErrorFrame e = ErrorFrame.decode(body);
        ErrorCode code = WireErrorCodes.fromWire(e.code());

        if (code == ErrorCode.STOPPING) {
            router.stoppingAt(c.address());
            lose(c);
            return new TransactionLostException(
                    "server "
                            + c.address()
                            + " refused to "
                            + what
                            + ": it is stopping, so the transaction is gone",
                    Router.refusal(c.address(), what, body));
        }

        if (code == ErrorCode.TXN_ABORTED) {
            state = State.NONE;
            return new TransactionLostException(
                    "server "
                            + c.address()
                            + " refused to "
                            + what
                            + ": the transaction is gone (it ran past the transaction timeout, or its data group changed leader)");
        }

        return Router.refusal(c.address(), what, body);
    }

    /**
     * An {@code ERROR} to a commit or prepare. The transaction ends here; when the server may still
     * hold it ({@code BUSY}, {@code LIMIT}), a rollback discards it, so the next {@code BEGIN} works.
     */
    private RatchetException refusedDecision(Connection c, String what, byte[] body) {
        RatchetException e = refused(c, what, body);

        if (!(e instanceof TransactionLostException)) {
            discard(c);
        }

        return e;
    }

    private ConnectionException protocolError(Connection c, String what, int sent, int got) {
        return protocolError(
                c, what, "answered " + FrameType.name(sent) + " with " + FrameType.name(got));
    }

    private ConnectionException protocolError(Connection c, String what, String detail) {
        lose(c);
        return c.failure(
                "protocol error: "
                        + c.address()
                        + " "
                        + detail
                        + " ("
                        + what
                        + "); the transaction is gone",
                null,
                ConnectionException.Failure.PROTOCOL);
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("the session is closed");
        }
    }
}
