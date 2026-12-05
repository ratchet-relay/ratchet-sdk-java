package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.messaging.Session;
import org.springframework.transaction.support.ResourceHolderSupport;

/**
 * The session of a transaction, bound to the thread under its {@link RatchetSessionFactory}: by
 * {@link RatchetTransactionManager}, or by {@link RatchetTemplate} when it joins another manager's
 * transaction.
 */
final class RatchetResourceHolder extends ResourceHolderSupport {

    private final Session session;
    private boolean closed;

    RatchetResourceHolder(Session session) {
        this.session = session;
    }

    Session session() {
        return session;
    }

    /** Gives the session back to its factory, rolling back a transaction still open in it. */
    void close() {
        if (!closed) {
            closed = true;
            session.close();
        }
    }
}
