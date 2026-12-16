package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.cluster.Cluster;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.client.messaging.TransactionId;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.core.log.LogAccessor;

/**
 * The auto-configured client: an application starts even when no Ratchet node answers (owner,
 * 2026-12-05; as Spring Boot's Redis support). The SDK's {@code build()} connects at once, so this
 * builds the SDK client at start and, when that fails, logs the failure at ERROR and builds it again
 * at the next call, at most once a second. Until then each call throws the failure, a
 * {@link ConnectionException} (retryable) or a {@code TlsException}. Once built, the SDK client
 * reconnects by itself.
 */
final class LazyRatchetClient implements RatchetClient {

    private static final LogAccessor LOG = new LogAccessor(LazyRatchetClient.class);
    private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final Supplier<RatchetClient> connect;
    private final String nodes;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile RatchetClient delegate;
    private boolean closed;
    private RatchetException lastFailure;
    private long lastAttempt;
    private int failures;

    /**
     * @param connect builds and connects the SDK client
     * @param nodes the node addresses, for messages
     */
    LazyRatchetClient(Supplier<RatchetClient> connect, String nodes) {
        this.connect = connect;
        this.nodes = nodes;
    }

    /**
     * Connects once. A failure to reach Ratchet is thrown when {@code failFast}, else logged; any other
     * failure is thrown.
     */
    void connectAtStart(boolean failFast) {
        try {
            client();
        } catch (RatchetException e) {
            if (failFast) {
                throw e;
            }

            LOG.error(
                    e,
                    () ->
                            "COULD NOT CONNECT TO RATCHET at "
                                    + nodes
                                    + ". The application starts without it:"
                                    + " Ratchet calls throw until a node answers, and each call tries to connect again (at most once a"
                                    + " second). Check that the nodes run and that ratchet.nodes and the SSL bundle are right."
                                    + " Set ratchet.fail-fast=true to stop the start instead.");
        }
    }

    /** Whether the SDK client is built and connected (it may be reconnecting). */
    boolean isConnected() {
        return delegate != null;
    }

    private RatchetClient client() {
        RatchetClient current = delegate;

        if (current != null) {
            return current;
        }

        lock.lock();

        try {
            if (closed) {
                throw new IllegalStateException("the Ratchet client is closed");
            }

            if (delegate != null) {
                return delegate;
            }

            long now = System.nanoTime();

            if (lastFailure != null && now - lastAttempt < RETRY_NANOS) {
                throw new ConnectionException(
                        "not connected to Ratchet at "
                                + nodes
                                + "; the last try failed: "
                                + lastFailure.getMessage(),
                        lastFailure);
            }

            lastAttempt = now;
            RatchetClient built;

            try {
                built = connect.get();
            } catch (RatchetException e) {
                lastFailure = e;
                failures++;
                throw e;
            }

            if (failures > 0) {
                int failed = failures;
                LOG.info(() ->
                        "Connected to Ratchet at " + nodes + " after " + failed + " failed tries");
            }

            lastFailure = null;
            delegate = built;
            return built;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void send(String topic, OutgoingMessage message) {
        client().send(topic, message);
    }

    @Override
    public Session openSession() {
        return client().openSession();
    }

    @Override
    public Subscription subscribe(String topic, String name) {
        return client().subscribe(topic, name);
    }

    @Override
    public Subscription subscribe(String topic, String name, SubscribeOptions options) {
        return client().subscribe(topic, name, options);
    }

    @Override
    public void commitPrepared(TransactionId id) {
        client().commitPrepared(id);
    }

    @Override
    public void rollbackPrepared(TransactionId id) {
        client().rollbackPrepared(id);
    }

    @Override
    public ServerLimits serverLimits() {
        return client().serverLimits();
    }

    @Override
    public Admin admin() {
        return client().admin();
    }

    @Override
    public Cluster cluster() {
        return client().cluster();
    }

    @Override
    public void close() {
        lock.lock();

        try {
            closed = true;

            if (delegate != null) {
                delegate.close();
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String toString() {
        return "RatchetClient[" + nodes + (delegate == null ? ", not connected" : "") + "]";
    }
}
