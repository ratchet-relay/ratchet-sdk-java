package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.messaging.Session;
import java.util.Objects;
import org.springframework.transaction.InvalidIsolationLevelException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.ResourceTransactionManager;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs Spring transactions ({@code @Transactional}, {@code TransactionTemplate}) in Ratchet
 * {@link Session}s: it takes a session from the {@link RatchetSessionFactory}, begins a transaction in it
 * and binds it to the thread, so the sends of a {@link RatchetTemplate} with the same factory are
 * published in it and committed or rolled back together. Not created by the auto-configuration: declare
 * it as a bean when wanted.
 *
 * <p>Every message of a transaction must go to topics of one data group (the first publish picks it).
 * {@code REQUIRES_NEW} suspends the outer transaction and runs another session. Only the default
 * isolation level is taken. A Spring timeout is not applied: the server's transaction timeout is.
 *
 * <p>The SDK's exceptions are thrown as they are, not wrapped, so {@code isRetryable()} still answers: a
 * {@code TransactionLostException} or a retryable {@code ServerException} (such as {@code BUSY} during a
 * leader transfer) means the whole transaction can run again with the same message ids. A commit with no
 * reply throws a {@code ConnectionException}: the outcome is unknown.
 */
public class RatchetTransactionManager extends AbstractPlatformTransactionManager
        implements ResourceTransactionManager {

    private static final long serialVersionUID = 1L;

    private final transient RatchetSessionFactory sessionFactory;

    /**
     * A transaction manager over a session factory; give the same factory to the template.
     *
     * @param sessionFactory the session factory
     */
    public RatchetTransactionManager(RatchetSessionFactory sessionFactory) {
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
     * The key the session of a transaction is bound under: the session factory.
     *
     * @return the session factory
     */
    @Override
    public Object getResourceFactory() {
        return sessionFactory;
    }

    @Override
    protected Object doGetTransaction() {
        TransactionObject transaction = new TransactionObject();
        transaction.holder =
                (RatchetResourceHolder)
                        TransactionSynchronizationManager.getResource(sessionFactory);
        return transaction;
    }

    @Override
    protected boolean isExistingTransaction(Object transaction) {
        return ((TransactionObject) transaction).holder != null;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        if (definition.getIsolationLevel() != TransactionDefinition.ISOLATION_DEFAULT) {
            throw new InvalidIsolationLevelException(
                    "Ratchet transactions take only the default isolation level");
        }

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
        ((TransactionObject) transaction).holder = holder;
    }

    @Override
    protected Object doSuspend(Object transaction) {
        ((TransactionObject) transaction).holder = null;
        return TransactionSynchronizationManager.unbindResource(sessionFactory);
    }

    @Override
    protected void doResume(Object transaction, Object suspendedResources) {
        TransactionSynchronizationManager.bindResource(sessionFactory, suspendedResources);
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        ((TransactionObject) status.getTransaction()).holder.session().commit();
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        ((TransactionObject) status.getTransaction()).holder.session().rollback();
    }

    @Override
    protected void doSetRollbackOnly(DefaultTransactionStatus status) {
        ((TransactionObject) status.getTransaction()).holder.setRollbackOnly();
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
        TransactionObject tx = (TransactionObject) transaction;
        TransactionSynchronizationManager.unbindResourceIfPossible(sessionFactory);
        tx.holder.close();
        tx.holder.clear();
        tx.holder = null;
    }

    /** The transaction object: the holder of the bound session. */
    private static final class TransactionObject implements SmartTransactionObject {

        RatchetResourceHolder holder;

        @Override
        public boolean isRollbackOnly() {
            return holder != null && holder.isRollbackOnly();
        }

        @Override
        public void flush() {
            // Nothing is buffered: each publish is sent when made.
        }
    }
}
