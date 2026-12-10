package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.messaging.MessageId;

/**
 * Publishing to Ratchet. Each send is fire and forget: it returns no outcome. Outside a transaction it is
 * the client's {@code send} (no reply; the server drops a message it refuses without a word, and a message
 * can be lost). Inside a transaction it is published in the transaction's session, and the commit confirms
 * it: use a transaction when the outcome matters.
 *
 * <p>A send joins, in this order: the transaction of {@link #executeInTransaction(OperationsCallback)} on
 * this thread; one of a {@link RatchetTransactionManager} with the same session factory; any other active
 * Spring transaction (JDBC, JPA), for which a session is opened and committed after that transaction
 * commits, or rolled back after it rolls back. The last is best effort: when the Ratchet commit fails
 * after the other transaction committed, the exception reaches the caller of that commit.
 *
 * <p>The message id is the server's idempotency key: give a stable one ({@code MessageId.fromParts(...)}) to
 * make a repeat harmless; the methods without one use {@link MessageId#random()}.
 */
public interface RatchetOperations {

    /**
     * Sends a value with a random message id.
     *
     * @param topic the topic
     * @param value the value, converted by the message converter
     */
    void send(String topic, Object value);

    /**
     * Sends a value with a message id.
     *
     * @param topic     the topic
     * @param messageId the message id
     * @param value     the value, converted by the message converter
     */
    void send(String topic, MessageId messageId, Object value);

    /**
     * Sends a value to the default topic with a random message id.
     *
     * @param value the value, converted by the message converter
     * @throws IllegalStateException when no default topic is set
     */
    void sendDefault(Object value);

    /**
     * Sends a value to the default topic with a message id.
     *
     * @param messageId the message id
     * @param value     the value, converted by the message converter
     * @throws IllegalStateException when no default topic is set
     */
    void sendDefault(MessageId messageId, Object value);

    /**
     * Runs a callback in a transaction of its own: begin, run, commit. When the callback throws, the
     * transaction is rolled back and the exception rethrown. It does not join a Spring transaction that is
     * active on the thread: it commits on its own.
     *
     * @param callback the callback; its sends (through the operations it gets or this one) go in the
     *                 transaction
     * @param <T>      the result type
     * @return what the callback returned
     * @throws IllegalStateException when called inside another {@code executeInTransaction} on this thread
     */
    <T> T executeInTransaction(OperationsCallback<T> callback);

    /**
     * Tells whether a send on this thread goes in a transaction.
     *
     * @return {@code true} inside {@link #executeInTransaction(OperationsCallback)} or an active Spring
     *         transaction
     */
    boolean inTransaction();

    /**
     * The work of {@link #executeInTransaction(OperationsCallback)}.
     *
     * @param <T> the result type
     */
    @FunctionalInterface
    interface OperationsCallback<T> {

        /**
         * Does the work.
         *
         * @param operations the operations; sends go in the transaction
         * @return the result
         */
        T doInOperations(RatchetOperations operations);
    }
}
