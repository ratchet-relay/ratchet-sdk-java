package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.TransactionId;
import java.util.List;
import org.springframework.core.log.LogAccessor;

/** A session of {@link DefaultRatchetSessionFactory}: {@link #close()} gives it back instead of closing it. */
final class CachedSession implements Session {

    private static final LogAccessor LOG = new LogAccessor(CachedSession.class);

    private final DefaultRatchetSessionFactory factory;
    private final Session target;
    private boolean closed;

    CachedSession(DefaultRatchetSessionFactory factory, Session target) {
        this.factory = factory;
        this.target = target;
    }

    @Override
    public void begin() {
        checkOpen();
        target.begin();
    }

    @Override
    public PublishResult publish(String topic, OutgoingMessage message) {
        checkOpen();
        return target.publish(topic, message);
    }

    @Override
    public List<PublishResult> publish(String topic, List<OutgoingMessage> messages) {
        checkOpen();
        return target.publish(topic, messages);
    }

    @Override
    public void commit() {
        checkOpen();
        target.commit();
    }

    @Override
    public void rollback() {
        checkOpen();
        target.rollback();
    }

    @Override
    public TransactionId prepare() {
        checkOpen();
        return target.prepare();
    }

    @Override
    public boolean isInTransaction() {
        return !closed && target.isInTransaction();
    }

    /** Rolls back an open transaction, then gives the session back to the factory. */
    @Override
    public void close() {
        if (closed) {
            return;
        }

        closed = true;

        if (target.isInTransaction()) {
            try {
                target.rollback();
            } catch (RuntimeException e) {
                LOG.debug(e, "Could not roll back a Ratchet session given back; closing it");
                DefaultRatchetSessionFactory.closeQuietly(target);
                return;
            }
        }

        factory.release(target);
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("the session is closed");
        }
    }

    @Override
    public String toString() {
        return "CachedSession[" + target + "]";
    }
}
