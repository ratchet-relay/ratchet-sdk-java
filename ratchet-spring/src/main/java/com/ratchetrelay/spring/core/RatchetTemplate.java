package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.messaging.Message;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.spring.support.MessagingRatchetMessageConverter;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import java.util.Objects;
import org.springframework.core.log.LogAccessor;
import org.springframework.transaction.support.ResourceHolderSynchronization;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The default {@link RatchetOperations}. Values go through a {@link RatchetMessageConverter} (by default a
 * {@link MessagingRatchetMessageConverter}: {@code byte[]} as is, {@code String} as UTF-8, other types as
 * JSON with Jackson 3). Transactions use the sessions of its {@link RatchetSessionFactory}; give a
 * {@link RatchetTransactionManager} the same factory. Thread safe once configured.
 */
public class RatchetTemplate implements RatchetOperations {

    private static final LogAccessor LOG = new LogAccessor(RatchetTemplate.class);

    private final RatchetSessionFactory sessionFactory;
    private final ThreadLocal<Session> localSession = new ThreadLocal<>();
    private volatile RatchetMessageConverter messageConverter =
            new MessagingRatchetMessageConverter();
    private volatile String defaultTopic;

    /**
     * A template over a session factory.
     *
     * @param sessionFactory the session factory; its client sends outside a transaction
     */
    public RatchetTemplate(RatchetSessionFactory sessionFactory) {
        this.sessionFactory = Objects.requireNonNull(sessionFactory, "sessionFactory");
    }

    /**
     * The session factory.
     *
     * @return the factory
     */
    public RatchetSessionFactory getSessionFactory() {
        return sessionFactory;
    }

    /**
     * Sets the topic of {@code sendDefault}.
     *
     * @param defaultTopic the topic, or {@code null} for none
     */
    public void setDefaultTopic(String defaultTopic) {
        this.defaultTopic = defaultTopic;
    }

    /**
     * The topic of {@code sendDefault}.
     *
     * @return the topic, or {@code null} when none is set
     */
    public String getDefaultTopic() {
        return defaultTopic;
    }

    /**
     * Sets the converter of values.
     *
     * @param messageConverter the converter
     */
    public void setMessageConverter(RatchetMessageConverter messageConverter) {
        this.messageConverter = Objects.requireNonNull(messageConverter, "messageConverter");
    }

    /**
     * The converter of values.
     *
     * @return the converter
     */
    public RatchetMessageConverter getMessageConverter() {
        return messageConverter;
    }

    @Override
    public void send(String topic, Object value) {
        send(topic, MessageId.random(), value);
    }

    @Override
    public void send(String topic, MessageId messageId, Object value) {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(value, "value");
        Message message = Message.of(messageId, messageConverter.toValue(topic, value));
        Session session = transactionSession();

        if (session == null) {
            sessionFactory.getClient().send(topic, message);
            return;
        }

        PublishResult result = session.publish(topic, message);

        if (result == PublishResult.DUPLICATE) {
            LOG.debug(() ->
                    "Message id "
                            + messageId
                            + " to "
                            + topic
                            + " is already in the transaction: not staged again");
        }
    }

    @Override
    public void sendDefault(Object value) {
        send(requireDefaultTopic(), value);
    }

    @Override
    public void sendDefault(MessageId messageId, Object value) {
        send(requireDefaultTopic(), messageId, value);
    }

    @Override
    public <T> T executeInTransaction(OperationsCallback<T> callback) {
        Objects.requireNonNull(callback, "callback");

        if (localSession.get() != null) {
            throw new IllegalStateException("executeInTransaction cannot be nested on one thread");
        }

        Session session = sessionFactory.createSession();

        try {
            session.begin();
            localSession.set(session);
            T result = callback.doInOperations(this);
            session.commit();
            return result;
        } catch (RuntimeException | Error e) {
            rollbackAfter(session, e);
            throw e;
        } finally {
            localSession.remove();
            session.close();
        }
    }

    @Override
    public boolean inTransaction() {
        return localSession.get() != null
                || TransactionSynchronizationManager.getResource(sessionFactory) != null
                || (TransactionSynchronizationManager.isSynchronizationActive()
                        && TransactionSynchronizationManager.isActualTransactionActive());
    }

    /** The session a send on this thread goes in, or {@code null} for none. */
    private Session transactionSession() {
        Session local = localSession.get();

        if (local != null) {
            return local;
        }

        RatchetResourceHolder holder =
                (RatchetResourceHolder)
                        TransactionSynchronizationManager.getResource(sessionFactory);

        if (holder != null) {
            return holder.session();
        }

        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            return joinActiveTransaction();
        }

        return null;
    }

    /** Opens a session for another manager's transaction, to commit or roll back when it completes. */
    private Session joinActiveTransaction() {
        Session session = sessionFactory.createSession();

        try {
            session.begin();
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }

        RatchetResourceHolder holder = new RatchetResourceHolder(session);
        holder.setSynchronizedWithTransaction(true);
        TransactionSynchronizationManager.bindResource(sessionFactory, holder);
        TransactionSynchronizationManager.registerSynchronization(
                new SessionSynchronization(holder, sessionFactory));
        return session;
    }

    private String requireDefaultTopic() {
        String topic = defaultTopic;

        if (topic == null) {
            throw new IllegalStateException(
                    "No default topic: set one (ratchet.template.default-topic) or name the topic");
        }

        return topic;
    }

    private static void rollbackAfter(Session session, Throwable cause) {
        if (!session.inTransaction()) {
            return;
        }

        try {
            session.rollback();
        } catch (RuntimeException e) {
            cause.addSuppressed(e);
        }
    }

    /**
     * Ends a session opened for another manager's transaction: commits it after that transaction
     * commits (a failure reaches the caller of that commit), rolls it back after it rolls back.
     */
    private static final class SessionSynchronization
            extends ResourceHolderSynchronization<RatchetResourceHolder, Object> {

        private final RatchetResourceHolder holder;

        SessionSynchronization(RatchetResourceHolder holder, Object key) {
            super(holder, key);
            this.holder = holder;
        }

        @Override
        protected boolean shouldReleaseBeforeCompletion() {
            return false;
        }

        @Override
        protected void processResourceAfterCommit(RatchetResourceHolder resourceHolder) {
            Session session = resourceHolder.session();

            if (!session.inTransaction()) {
                return;
            }

            if (resourceHolder.isRollbackOnly()) {
                session.rollback();
                return;
            }

            session.commit();
        }

        @Override
        public void afterCompletion(int status) {
            try {
                Session session = holder.session();

                if (session.inTransaction()) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED
                            && !holder.isRollbackOnly()) {
                        // Another synchronization's afterCommit failed before this one ran.
                        try {
                            session.commit();
                        } catch (RuntimeException e) {
                            LOG.error(
                                    e,
                                    "Could not commit the Ratchet transaction after the outer transaction committed");
                        }
                    } else {
                        session.rollback();
                    }
                }
            } finally {
                super.afterCompletion(status);
            }
        }

        @Override
        protected void releaseResource(RatchetResourceHolder resourceHolder, Object resourceKey) {
            resourceHolder.close();
        }
    }
}
