package com.ratchetrelay.client.messaging;

import java.util.List;

/**
 * Publishes messages in transactions, like a JDBC connection: {@link #begin()}, then
 * {@link #publish(String, OutgoingMessage)}, then {@link #commit()}, {@link #rollback()} or
 * {@link #prepare()}. Made by {@link com.ratchetrelay.client.RatchetClient#openSession()}. Use it
 * from one thread at a time. It has its own connection, opened at the first publish of a
 * transaction, because the server keeps one open transaction per connection; close it when done.
 *
 * <p>Every message of a transaction goes to topics of one data group: the first publish picks it.
 * A message for a topic of another group fails with a
 * {@link com.ratchetrelay.client.exception.ServerException} ({@code TXN_GROUPS}) until the server
 * commits across groups.
 *
 * <p>A publish that fails ends the transaction: the server dropped what it staged, and
 * {@link #isInTransaction()} is {@code false}. A
 * {@link com.ratchetrelay.client.exception.TransactionLostException} says it was lost (a timeout, a
 * leader change, or the connection); publish the same messages, with the same ids, in a new
 * transaction. A commit or prepare whose reply does not come throws a
 * {@link com.ratchetrelay.client.exception.ConnectionException}: the outcome is unknown, and the
 * transaction is ended. Sending the same message ids again is safe, since the server drops ids it
 * already has.
 *
 * <pre>{@code
 * try (Session session = client.openSession()) {
 *     session.begin();
 *     session.publish("orders", OutgoingMessage.of(MessageId.fromParts("order", orderNo, "created"), bytes));
 *     session.commit();
 * }
 * }</pre>
 */
public interface Session extends AutoCloseable {

    /**
     * Opens a transaction. Nothing is sent until the first publish.
     *
     * @throws IllegalStateException when a transaction is open or the session is closed
     */
    void begin();

    /**
     * Publishes a message in the open transaction.
     *
     * @param topic   the topic
     * @param message the message
     * @return whether it was staged or is a duplicate
     * @throws IllegalStateException    when no transaction is open
     * @throws IllegalArgumentException when the topic name is not valid, or the message is larger than
     *                                  the server takes
     * @throws com.ratchetrelay.client.exception.TransactionLostException when the transaction is gone
     * @throws com.ratchetrelay.client.exception.RejectedException        when an extension refused the
     *                                                                    message; the transaction ends
     * @throws com.ratchetrelay.client.exception.ServerException          when the server refused; the
     *                                                                    transaction ends
     */
    PublishResult publish(String topic, OutgoingMessage message);

    /**
     * Publishes messages in the open transaction, in requests of at most 512 messages.
     *
     * @param topic    the topic
     * @param messages the messages, in order
     * @return one result per message, in the same order
     * @see #publish(String, OutgoingMessage)
     */
    List<PublishResult> publish(String topic, List<OutgoingMessage> messages);

    /**
     * Commits the open transaction and waits until it is stored. A transaction with no publish
     * commits without a request.
     *
     * @throws IllegalStateException when no transaction is open
     * @throws com.ratchetrelay.client.exception.TransactionLostException when the transaction is gone
     * @throws com.ratchetrelay.client.exception.ConnectionException      when no reply came: the outcome
     *                                                                    is unknown
     * @throws com.ratchetrelay.client.exception.ServerException          when the server refused; the
     *                                                                    session rolled the transaction
     *                                                                    back. {@code BUSY} (a leader
     *                                                                    transfer runs, for example) is
     *                                                                    retryable: run the transaction
     *                                                                    again from {@link #begin()} with
     *                                                                    the same message ids
     */
    void commit();

    /**
     * Discards the open transaction. Does nothing when none is open. When the server cannot be
     * asked, the session closes its connection, which discards the transaction too.
     *
     * @throws IllegalStateException when the session is closed
     */
    void rollback();

    /**
     * Makes the open transaction durable without deciding it. Store the id, then decide with
     * {@link com.ratchetrelay.client.RatchetClient#commitPrepared(TransactionId)} or
     * {@link com.ratchetrelay.client.RatchetClient#rollbackPrepared(TransactionId)}. The transaction
     * of this session ends. When no reply comes, publish the same message ids in a new transaction
     * and prepare again: while the first one is undecided, the reply names it.
     *
     * @return the id of the prepared transaction
     * @throws IllegalStateException when no transaction is open, or it has no message yet
     * @throws com.ratchetrelay.client.exception.TransactionLostException when the transaction is gone
     * @throws com.ratchetrelay.client.exception.ConnectionException      when no reply came: it may be
     *                                                                    prepared
     * @throws com.ratchetrelay.client.exception.ServerException          when the server refused; the
     *                                                                    session rolled the transaction
     *                                                                    back. {@code BUSY} is retryable:
     *                                                                    run it again from {@link #begin()}
     *                                                                    with the same message ids
     */
    TransactionId prepare();

    /**
     * Tells whether a transaction is open.
     *
     * @return {@code true} from {@link #begin()} until it ends
     */
    boolean isInTransaction();

    /**
     * Rolls back an open transaction and closes the connection of the session. Does nothing when the
     * session is already closed.
     */
    @Override
    void close();
}
