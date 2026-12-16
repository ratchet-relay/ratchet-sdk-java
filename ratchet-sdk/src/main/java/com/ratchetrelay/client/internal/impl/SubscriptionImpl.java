package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.internal.net.Connection;
import com.ratchetrelay.client.internal.protocol.BatchFrame;
import com.ratchetrelay.client.internal.protocol.ConsumeFrames;
import com.ratchetrelay.client.internal.protocol.ErrorFrame;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.SubscribeFrame;
import com.ratchetrelay.client.internal.protocol.WireErrorCodes;
import com.ratchetrelay.client.internal.routing.Router;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SeekPosition;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.client.messaging.Subscription;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * A subscription on a connection of its own: the server ties a subscription to its connection and
 * ends it when the connection closes. The reader thread of the connection decodes pushed
 * {@code BATCH} frames into a queue that {@link #take()} empties; the server's window bounds the
 * queue.
 *
 * <p>Each connection is an epoch. A lost connection starts a reconnect thread that subscribes again,
 * with backoff, until it works, the server refuses for good, or {@link #close()}. Batches of an
 * earlier epoch are dropped and their acks do nothing: their messages come again.
 *
 * <p>The start byte: the first {@code SUBSCRIBE} sends the start of the options. A reconnect sends
 * EARLIEST for EARLIEST (on a usable cursor it is RESUME), else RESUME: LATEST again would move an
 * unused cursor (a topic empty at the open) past messages delivered and not acked. With LATEST a
 * reconnect refused with {@code CURSOR_BEHIND_RETENTION} is sent again at once with LATEST. With
 * EARLIEST or LATEST a pushed {@code CURSOR_BEHIND_RETENTION} drops the connection, so the
 * reconnect moves the cursor; with RESUME it ends the subscription.
 *
 * <p>Inside an epoch the generation filters stale batches: a {@code SEEK} raises it, and batches of
 * a lower generation are dropped. The server also restarts delivery from the cursor in the same
 * generation when this consumer gets the lease back; a batch whose first sequence is not above the
 * last one queued shows that, and the queue is cleared.
 */
final class SubscriptionImpl implements Subscription {

    private static final System.Logger LOG = System.getLogger(SubscriptionImpl.class.getName());
    private static final long BACKOFF_FIRST_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long BACKOFF_MAX_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final long UNKNOWN = -1;

    private final Router router;
    private final String topic;
    private final String name;
    private final SubscribeOptions options;

    /** Told once when the subscription is closed or ends. */
    private final Consumer<SubscriptionImpl> onDone;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    // Guarded by lock.
    private final Deque<Queued> queue = new ArrayDeque<>();
    private long epoch;
    // The epoch whose connection was told to drop before it was installed; 0 for none.
    private long droppedEpoch;
    private Connection connection;
    private long subscriptionId = UNKNOWN;
    private long generation = UNKNOWN;
    private long lastQueued = UNKNOWN;
    private boolean reconnecting;
    private boolean closed;
    private SubscriptionEndedException ended;

    private SubscriptionImpl(
            Router router,
            String topic,
            String name,
            SubscribeOptions options,
            Consumer<SubscriptionImpl> onDone) {
        this.router = router;
        this.topic = topic;
        this.name = name;
        this.options = options;
        this.onDone = onDone;
    }

    /**
     * Opens a subscription: connects and subscribes before it returns. A refusal with
     * {@code NO_LEADER} or {@code BUSY} (a node that cannot answer from current state yet), or
     * {@code STOPPING} (on another node), is tried again with backoff until the request timeout has
     * passed.
     *
     * @param onDone told once when the subscription is closed or ends; not told when this throws
     * @throws ServerException     when the server refuses, or still refuses with {@code NO_LEADER},
     *                             {@code BUSY} or {@code STOPPING} after the request timeout
     * @throws ConnectionException when no node answers
     */
    static SubscriptionImpl open(
            Router router,
            String topic,
            String name,
            SubscribeOptions options,
            Consumer<SubscriptionImpl> onDone) {
        SubscriptionImpl s = new SubscriptionImpl(router, topic, name, options, onDone);
        long deadline = System.nanoTime() + router.requestTimeout().toNanos();
        long backoff = BACKOFF_FIRST_NANOS;

        for (; ; ) {
            try {
                s.subscribe(startByte(options.start()));
                return s;
            } catch (ServerException e) {
                long left = deadline - System.nanoTime();

                if (!triedAgainAtOpen(e.errorCode()) || left <= 0) {
                    throw e;
                }

                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} cannot subscribe yet: {1}",
                        s,
                        e.getMessage());

                try {
                    TimeUnit.NANOSECONDS.sleep(Math.min(backoff, left));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }

                backoff = Math.min(backoff * 2, BACKOFF_MAX_NANOS);
            }
        }
    }

    /** The start byte of the first {@code SUBSCRIBE}. */
    private static int startByte(SubscribeStart start) {
        switch (start) {
            case EARLIEST:
                return SubscribeFrame.START_EARLIEST;
            case LATEST:
                return SubscribeFrame.START_LATEST;
            default:
                return SubscribeFrame.START_RESUME;
        }
    }

    /** True when the options move a cursor behind retention instead of ending. */
    private boolean movesBehindRetention() {
        return options.start() != SubscribeStart.RESUME;
    }

    /** The refusals of the first {@code SUBSCRIBE} that {@link #open} tries again. */
    private static boolean triedAgainAtOpen(ErrorCode code) {
        return code == ErrorCode.NO_LEADER || code == ErrorCode.BUSY || code == ErrorCode.STOPPING;
    }

    /** True once closed or ended. */
    boolean isDone() {
        lock.lock();

        try {
            return closed || ended != null;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Batch take() {
        lock.lock();

        try {
            for (; ; ) {
                Batch b = next();

                if (b != null) {
                    return b;
                }

                changed.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted while waiting for a batch of " + this, e);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<Batch> poll(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long left = timeout.isNegative() ? 0 : saturatedNanos(timeout);
        lock.lock();

        try {
            for (; ; ) {
                Batch b = next();

                if (b != null) {
                    return Optional.of(b);
                }

                if (left <= 0) {
                    return Optional.empty();
                }

                left = changed.awaitNanos(left);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted while waiting for a batch of " + this, e);
        } finally {
            lock.unlock();
        }
    }

    /** The next batch, or null to wait. Holds the lock. */
    private Batch next() {
        if (ended != null) {
            throw new SubscriptionEndedException(ended.getMessage(), ended.getCause());
        }

        Queued q = queue.poll();
        return q == null ? null : q.batch;
    }

    @Override
    public void seek(SeekPosition position) {
        Objects.requireNonNull(position, "position");
        int kind = Values.seekPosition().kind(position);
        long value = Values.seekPosition().value(position);
        Connection c;
        long sub;
        long e;
        lock.lock();

        try {
            if (ended != null) {
                throw new SubscriptionEndedException(ended.getMessage(), ended.getCause());
            }

            c = connection;
            sub = subscriptionId;
            e = epoch;
        } finally {
            lock.unlock();
        }

        String what = "seek " + this + " to " + position;

        if (c == null || !c.isOpen()) {
            throw new ConnectionException("cannot " + what + ": the subscription is reconnecting");
        }

        Router.Reply r =
                router.exchangeOn(
                        c, what, FrameType.SEEK, id -> ConsumeFrames.seek(id, sub, kind, value));

        switch (r.type()) {
            case FrameType.SEEK_OK:
                long gen = ConsumeFrames.seekOkGeneration(r.body());
                lock.lock();

                try {
                    if (epoch == e && after(gen, generation)) {
                        raiseGeneration(gen);
                        lastQueued = UNKNOWN;
                    }
                } finally {
                    lock.unlock();
                }

                return;
            case FrameType.ERROR:
                throw Router.refusal(r.node(), what, r.body());
            default:
                throw c.failure(
                        "protocol error: server "
                                + r.node()
                                + " answered "
                                + what
                                + " with "
                                + FrameType.name(r.type()),
                        null,
                        ConnectionException.Failure.PROTOCOL);
        }
    }

    @Override
    public String topic() {
        return topic;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void close() {
        Connection c;
        boolean first;
        lock.lock();

        try {
            if (closed) {
                return;
            }

            closed = true;
            first = ended == null;

            if (first) {
                ended = new SubscriptionEndedException(this + " is closed", null);
            }

            queue.clear();
            c = connection;
            connection = null;
            changed.signalAll();
        } finally {
            lock.unlock();
        }

        if (c != null) {
            c.close();
        }

        if (first) {
            onDone.accept(this);
        }
    }

    @Override
    public String toString() {
        return "subscription '" + name + "' to topic '" + topic + "'";
    }

    // ---- subscribing
    /**
     * Connects and subscribes, following redirects. Starts a new epoch first, so batches that come
     * right after {@code SUBSCRIBE_OK} are kept.
     *
     * @param start the start byte of {@code SUBSCRIBE}
     */
    private void subscribe(int start) {
        String what = "subscribe " + this;
        NodeAddress node = null;

        for (int redirects = 0; ; redirects++) {
            Listener listener = newEpoch();
            Connection c = router.openSubscriptionConnection(node, listener);
            Router.Reply r;

            try {
                r =
                        router.exchangeOn(
                                c,
                                what,
                                FrameType.SUBSCRIBE,
                                id ->
                                        SubscribeFrame.encodeRequest(
                                                id,
                                                start,
                                                name,
                                                topic,
                                                options.batchMaxMessages(),
                                                options.batchMaxBytes()));
            } catch (RuntimeException ex) {
                c.close();
                throw ex;
            }

            switch (r.type()) {
                case FrameType.SUBSCRIBE_OK:
                    SubscribeFrame ok;

                    try {
                        ok = SubscribeFrame.decode(r.body());
                    } catch (RuntimeException ex) {
                        c.close();
                        throw ex;
                    }

                    switch (install(listener, c, ok)) {
                        case CURRENT:
                            return;
                        case LOST:
                            // The reconnect thread subscribes again.
                            c.close();
                            return;
                        default:
                            c.close();
                            throw new SubscriptionEndedException(this + " is closed", null);
                    }

                case FrameType.REDIRECT:
                    if (redirects == router.maxRedirects()) {
                        c.close();
                        throw new ConnectionException(
                                "cannot "
                                        + what
                                        + ": redirected more than "
                                        + router.maxRedirects()
                                        + " times");
                    }

                    try {
                        node = router.redirectTarget(c, r.body());
                    } finally {
                        c.close();
                    }

                    break;
                case FrameType.ERROR:
                    c.close();

                    ErrorCode code = WireErrorCodes.fromWire(ErrorFrame.decode(r.body()).code());

                    if (code == ErrorCode.STOPPING) {
                        // The node stops: the next try asks another node.
                        router.stoppingAt(c.address());
                    } else if (node == null && code == ErrorCode.NO_LEADER) {
                        // Opened to the primary node first: the next try asks another node.
                        router.noLeaderAt(c.address());
                    } else if (code == ErrorCode.BUSY) {
                        // The node may not have the topic's group open: when it is the primary,
                        // the next try asks another node.
                        router.busyAt(c.address());
                    }

                    throw Router.refusal(r.node(), what, r.body());
                default:
                    c.close();
                    throw c.failure(
                            "protocol error: server "
                                    + r.node()
                                    + " answered "
                                    + what
                                    + " with "
                                    + FrameType.name(r.type()),
                            null,
                            ConnectionException.Failure.PROTOCOL);
            }
        }
    }

    private Listener newEpoch() {
        lock.lock();

        try {
            if (closed) {
                throw new SubscriptionEndedException(this + " is closed", null);
            }

            epoch++;
            queue.clear();
            subscriptionId = UNKNOWN;
            generation = UNKNOWN;
            lastQueued = UNKNOWN;
            return new Listener(epoch);
        } finally {
            lock.unlock();
        }
    }

    /** What {@link #install} did with a connection. */
    private enum Installed {
        /** It is the subscription's connection. */
        CURRENT,
        /** It was lost or told to drop before it was current: the reconnect thread takes over. */
        LOST,
        /** The subscription was closed meanwhile. */
        CLOSED
    }

    /** Makes the connection current, unless it was lost or the subscription closed meanwhile. */
    private Installed install(Listener listener, Connection c, SubscribeFrame ok) {
        lock.lock();

        try {
            if (closed || listener.epoch != epoch) {
                return Installed.CLOSED;
            }

            connection = c;
            subscriptionId = ok.subscriptionId();

            if (generation == UNKNOWN || after(ok.generation(), generation)) {
                raiseGeneration(ok.generation());
            }

            // Drop batches of another subscription id that came before the answer.
            queue.removeIf(q -> q.subscriptionId != subscriptionId);

            if (!c.isOpen() || droppedEpoch == epoch) {
                // Lost before it was current, and its listener ignored the close; or a frame
                // pushed right after the answer told it to drop, when there was nothing to close.
                startReconnect();
                return Installed.LOST;
            }

            return Installed.CURRENT;
        } finally {
            lock.unlock();
        }
    }

    /** Starts the reconnect thread unless it runs. Holds the lock. */
    private void startReconnect() {
        connection = null;

        if (reconnecting || closed || ended != null) {
            return;
        }

        reconnecting = true;
        Thread t = new Thread(this::reconnectLoop, "ratchet-subscription " + topic + "/" + name);
        t.setDaemon(true);
        t.start();
    }

    private void reconnectLoop() {
        long backoff = BACKOFF_FIRST_NANOS;
        int start =
                options.start() == SubscribeStart.EARLIEST
                        ? SubscribeFrame.START_EARLIEST
                        : SubscribeFrame.START_RESUME;

        for (; ; ) {
            lock.lock();

            try {
                if (closed || ended != null) {
                    reconnecting = false;
                    return;
                }
            } finally {
                lock.unlock();
            }

            try {
                subscribe(start);
                lock.lock();

                try {
                    reconnecting = false;

                    if (connection == null && !closed && ended == null) {
                        // Lost again while it was being installed.
                        startReconnect();
                    }
                } finally {
                    lock.unlock();
                }

                LOG.log(System.Logger.Level.DEBUG, "{0} subscribed again", this);
                return;
            } catch (IllegalStateException e) {
                end(new SubscriptionEndedException(this + " ended: the client is closed", null));
                return;
            } catch (SubscriptionEndedException e) {
                end(e);
                return;
            } catch (ServerException e) {
                if (e.errorCode() == ErrorCode.CURSOR_BEHIND_RETENTION
                        && options.start() == SubscribeStart.LATEST
                        && start != SubscribeFrame.START_LATEST) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "{0} fell behind retention: it moves after the last message, and the"
                                    + " messages retention deleted are skipped",
                            this);
                    start = SubscribeFrame.START_LATEST;
                    continue;
                }

                if (endsForGood(e.errorCode())) {
                    end(new SubscriptionEndedException(this + " ended: " + e.getMessage(), e));
                    return;
                }

                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} cannot subscribe again yet: {1}",
                        this,
                        e.getMessage());
            } catch (RatchetException e) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} cannot subscribe again yet: {1}",
                        this,
                        e.getMessage());
            }

            lock.lock();

            try {
                long left = backoff;

                while (left > 0 && !closed && ended == null) {
                    left = changed.awaitNanos(left);
                }
            } catch (InterruptedException e) {
                reconnecting = false;
                return;
            } finally {
                lock.unlock();
            }

            backoff = Math.min(backoff * 2, BACKOFF_MAX_NANOS);
        }
    }

    /**
     * The codes after which subscribing again cannot help: the topic is gone, access is gone, or the
     * cursor fell behind retention with RESUME (a {@code seek} needs a live subscription; the caller
     * opens it again with EARLIEST or LATEST). {@code BAD_REQUEST} too: it would repeat.
     */
    private static boolean endsForGood(ErrorCode code) {
        switch (code) {
            case TOPIC_DELETED:
            case UNKNOWN_TOPIC:
            case DENIED:
            case CURSOR_BEHIND_RETENTION:
            case BAD_REQUEST:
                return true;
            default:
                return false;
        }
    }

    private void end(SubscriptionEndedException e) {
        Connection c;
        boolean first;
        lock.lock();

        try {
            reconnecting = false;
            first = ended == null;

            if (first) {
                ended = e;
            }

            queue.clear();
            c = connection;
            connection = null;
            changed.signalAll();
        } finally {
            lock.unlock();
        }

        LOG.log(System.Logger.Level.DEBUG, "{0}", e.getMessage());

        if (c != null) {
            c.close();
        }

        if (first) {
            onDone.accept(this);
        }
    }

    // ---- pushed frames
    private final class Listener implements Router.PushListener {

        private final long epoch;

        Listener(long epoch) {
            this.epoch = epoch;
        }

        @Override
        public void onPush(int type, byte[] body) {
            switch (type) {
                case FrameType.BATCH:
                    onBatch(this, body);
                    break;
                case FrameType.ERROR:
                    onEnd(this, body);
                    break;
                default:
                    LOG.log(
                            System.Logger.Level.DEBUG,
                            "{0} dropped a pushed {1} frame",
                            SubscriptionImpl.this,
                            FrameType.name(type));
            }
        }

        @Override
        public void onClosed(RatchetException cause) {
            lock.lock();

            try {
                if (epoch != SubscriptionImpl.this.epoch || closed || ended != null) {
                    return;
                }

                if (connection == null && !reconnecting) {
                    // Not installed yet: install() sees the closed connection.
                    return;
                }

                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} lost its connection: {1}",
                        SubscriptionImpl.this,
                        cause == null ? "closed" : cause.getMessage());
                startReconnect();
            } finally {
                lock.unlock();
            }
        }
    }

    private void onBatch(Listener l, byte[] body) {
        BatchFrame f;
        List<IncomingMessage> deliveries;

        try {
            f = BatchFrame.decode(body);
            deliveries = deliveries(f);
        } catch (ConnectionException e) {
            dropConnection(l, e.getMessage());
            return;
        }

        lock.lock();

        try {
            if (l.epoch != epoch || closed || ended != null) {
                return;
            }

            if (subscriptionId != UNKNOWN && f.subscriptionId() != subscriptionId) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} dropped a batch for subscription id {1}",
                        this,
                        f.subscriptionId());
                return;
            }

            long gen = f.generation();

            if (generation != UNKNOWN && after(generation, gen)) {
                return; // sent before a seek
            }

            if (generation == UNKNOWN || after(gen, generation)) {
                raiseGeneration(gen);
                lastQueued = UNKNOWN;
            }

            long first = f.entries().get(0).sequence();

            if (lastQueued != UNKNOWN && first <= lastQueued) {
                // Delivery restarted from the cursor: what is queued comes again.
                queue.removeIf(q -> q.generation == gen);
            }

            lastQueued = f.lastSequence();
            long e = epoch;
            long sub = f.subscriptionId();
            Batch b = Values.batch().create(deliveries, sequence -> ack(e, sub, gen, sequence));
            queue.add(new Queued(b, sub, gen));
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Drops queued batches of a lower generation. Holds the lock. */
    private void raiseGeneration(long gen) {
        generation = gen;
        Iterator<Queued> it = queue.iterator();

        while (it.hasNext()) {
            if (after(gen, it.next().generation)) {
                it.remove();
            }
        }
    }

    private List<IncomingMessage> deliveries(BatchFrame f) {
        List<IncomingMessage> out = new ArrayList<>(f.entries().size());

        for (BatchFrame.Entry e : f.entries()) {
            MessageId id;

            try {
                id = MessageId.fromBytes(e.id());
            } catch (IllegalArgumentException ex) {
                throw new ConnectionException(
                        "protocol error: a delivered message with id " + ex.getMessage(),
                        null,
                        ConnectionException.Failure.PROTOCOL,
                        null,
                        null);
            }

            long ts = e.commitTimeMicros();

            if (ts < 0) {
                throw new ConnectionException(
                        "protocol error: a commit time of " + Long.toUnsignedString(ts) + " us",
                        null,
                        ConnectionException.Failure.PROTOCOL,
                        null,
                        null);
            }

            Instant commitTime = Instant.ofEpochSecond(ts / 1_000_000L, (ts % 1_000_000L) * 1_000L);
            out.add(
                    Values.delivery()
                            .create(
                                    e.sequence(),
                                    commitTime,
                                    id,
                                    e.value(),
                                    e.headers(),
                                    e.schemaVersion(),
                                    (e.flags() & BatchFrame.REDELIVERED) != 0,
                                    (e.flags() & BatchFrame.TXN_FIRST) != 0,
                                    (e.flags() & BatchFrame.TXN_LAST) != 0));
        }

        return Collections.unmodifiableList(out);
    }

    /** An ERROR with request id 0: the server stopped this subscription. */
    private void onEnd(Listener l, byte[] body) {
        ErrorFrame e;

        try {
            e = ErrorFrame.decode(body);
        } catch (ConnectionException ex) {
            dropConnection(l, ex.getMessage());
            return;
        }

        lock.lock();

        try {
            if (l.epoch != epoch || closed || ended != null) {
                return;
            }
        } finally {
            lock.unlock();
        }

        ErrorCode code = WireErrorCodes.fromWire(e.code());

        if (code == ErrorCode.CURSOR_BEHIND_RETENTION && movesBehindRetention()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "{0} fell behind retention: it subscribes again with start {1}, and the"
                            + " messages retention deleted are skipped",
                    this,
                    options.start());
            dropConnection(l, "the server stopped it with " + code + " (" + e.code() + ")");
        } else if (endsForGood(code)) {
            end(
                    new SubscriptionEndedException(
                            this
                                    + " ended: the server stopped it with "
                                    + code
                                    + " ("
                                    + e.code()
                                    + ")",
                            new ServerException(code, e.code(), "the server stopped " + this)));
        } else {
            // STOPPING too: the router moved off the node, so it subscribes again elsewhere.
            dropConnection(l, "the server stopped it with " + code + " (" + e.code() + ")");
        }
    }

    /** Closes the connection of an epoch, which subscribes again. */
    private void dropConnection(Listener l, String why) {
        Connection c;
        lock.lock();

        try {
            if (l.epoch != epoch) {
                return;
            }

            c = connection;

            if (c == null) {
                // Not installed yet: install() sees this and subscribes again.
                droppedEpoch = epoch;
            }
        } finally {
            lock.unlock();
        }

        LOG.log(System.Logger.Level.WARNING, "{0} drops its connection: {1}", this, why);

        if (c != null) {
            c.close();
        }
    }

    private void ack(long e, long sub, long gen, long sequence) {
        Connection c;
        lock.lock();

        try {
            if (closed || ended != null || e != epoch || gen != generation) {
                return;
            }

            c = connection;
        } finally {
            lock.unlock();
        }

        if (c == null) {
            return;
        }

        try {
            router.sendOn(c, FrameType.ACK, id -> ConsumeFrames.ack(id, sub, gen, sequence));
        } catch (ConnectionException ex) {
            // The messages come again after the reconnect.
            LOG.log(
                    System.Logger.Level.DEBUG,
                    "{0} could not ack sequence {1}: {2}",
                    this,
                    sequence,
                    ex.getMessage());
        }
    }

    /** True when generation {@code a} is after {@code b}; they are 32-bit and may wrap. */
    private static boolean after(long a, long b) {
        return (int) (a - b) > 0;
    }

    private static long saturatedNanos(Duration d) {
        try {
            return d.toNanos();
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    private static final class Queued {
        private final Batch batch;
        private final long subscriptionId;
        private final long generation;

        Queued(Batch batch, long subscriptionId, long generation) {
            this.batch = batch;
            this.subscriptionId = subscriptionId;
            this.generation = generation;
        }
    }
}
