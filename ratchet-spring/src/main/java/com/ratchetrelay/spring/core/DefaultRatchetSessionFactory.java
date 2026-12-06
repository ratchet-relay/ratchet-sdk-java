package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.Session;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.log.LogAccessor;

/**
 * A {@link RatchetSessionFactory} that keeps closed sessions for the next caller. Each session holds a
 * connection of its own, opened at its first publish, so a cache saves a connect and a TLS handshake per
 * transaction.
 *
 * <p>Closing a session from {@link #createSession()} rolls back a transaction still open in it, then
 * keeps it while fewer than {@link #getMaxIdleSessions()} sessions are idle; above that, or after
 * {@link #destroy()}, it is closed for real. A session whose transaction failed is kept too: the SDK opens
 * a new connection at its next transaction. Thread safe.
 */
public class DefaultRatchetSessionFactory implements RatchetSessionFactory, DisposableBean {

    private static final LogAccessor LOG = new LogAccessor(DefaultRatchetSessionFactory.class);

    private final RatchetClient client;
    private final ReentrantLock lock = new ReentrantLock();
    private final Deque<Session> idle = new ArrayDeque<>();
    private int maxIdleSessions = 8;
    private boolean destroyed;

    /**
     * A factory of sessions of a client.
     *
     * @param client the client
     */
    public DefaultRatchetSessionFactory(RatchetClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public RatchetClient getClient() {
        return client;
    }

    /**
     * Sets how many idle sessions are kept; 0 keeps none. Default 8.
     *
     * @param maxIdleSessions at least 0
     */
    public void setMaxIdleSessions(int maxIdleSessions) {
        if (maxIdleSessions < 0) {
            throw new IllegalArgumentException(
                    "maxIdleSessions must be at least 0: " + maxIdleSessions);
        }

        lock.lock();

        try {
            this.maxIdleSessions = maxIdleSessions;
        } finally {
            lock.unlock();
        }
    }

    /**
     * How many idle sessions are kept.
     *
     * @return the limit
     */
    public int getMaxIdleSessions() {
        lock.lock();

        try {
            return maxIdleSessions;
        } finally {
            lock.unlock();
        }
    }

    /**
     * A session, idle from the cache or new.
     *
     * @throws IllegalStateException when the factory was destroyed
     */
    @Override
    public Session createSession() {
        Session session;
        lock.lock();

        try {
            if (destroyed) {
                throw new IllegalStateException("the session factory was destroyed");
            }

            session = idle.pollFirst();
        } finally {
            lock.unlock();
        }

        if (session == null) {
            session = client.openSession();
        }

        return new CachedSession(this, session);
    }

    /** Closes the idle sessions; a session closed from now on is closed for real. */
    @Override
    public void destroy() {
        Deque<Session> toClose;
        lock.lock();

        try {
            destroyed = true;
            toClose = new ArrayDeque<>(idle);
            idle.clear();
        } finally {
            lock.unlock();
        }

        for (Session session : toClose) {
            closeQuietly(session);
        }
    }

    /** How many sessions are idle; for tests. */
    int idleCount() {
        lock.lock();

        try {
            return idle.size();
        } finally {
            lock.unlock();
        }
    }

    /** Takes back a session whose caller closed it; it has no open transaction. */
    void release(Session session) {
        lock.lock();

        try {
            if (!destroyed && idle.size() < maxIdleSessions) {
                idle.addFirst(session);
                return;
            }
        } finally {
            lock.unlock();
        }

        closeQuietly(session);
    }

    static void closeQuietly(Session session) {
        try {
            session.close();
        } catch (RuntimeException e) {
            LOG.debug(e, "Could not close a Ratchet session");
        }
    }
}
