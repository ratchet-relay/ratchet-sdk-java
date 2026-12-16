package com.ratchetrelay.client.messaging;

import java.time.Duration;
import java.util.Optional;

/**
 * A named subscription to a topic, opened with
 * {@link com.ratchetrelay.client.RatchetClient#subscribe(String, String)}. The server keeps its
 * cursor by name: a subscription opened again resumes after the last ack, and {@link
 * SubscribeOptions#start()} says where a name with no usable place starts. Of all consumers of one
 * name, one is active and gets the messages; the others wait as standbys and take over when it goes.
 *
 * <p>The SDK reads pushed batches on its own thread and buffers them; {@link #take()} hands them out.
 * When the connection is lost, the SDK connects and subscribes again by itself until
 * {@link #close()}: messages after the last ack come again, marked redelivered. When its place
 * falls behind retention it ends, unless the start is {@link SubscribeStart#EARLIEST} or {@link
 * SubscribeStart#LATEST}: then it moves on, skipping the messages retention deleted.
 *
 * <p>{@link #take()} and {@link #seek(SeekPosition)} are for one thread at a time;
 * {@link Batch#ack()} and {@link #close()} may be called from any thread.
 *
 * <pre>{@code
 * try (Subscription sub = client.subscribe("orders", "billing")) {
 *     while (running) {
 *         Batch batch = sub.take();
 *         for (IncomingMessage d : batch.messages()) {
 *             handle(d.value());
 *         }
 *         batch.ack();
 *     }
 * }
 * }</pre>
 */
public interface Subscription extends AutoCloseable {

    /**
     * Waits for the next batch.
     *
     * @return the batch
     * @throws com.ratchetrelay.client.exception.SubscriptionEndedException when the subscription was
     *                                                                     closed, its topic dropped,
     *                                                                     or it cannot go on
     * @throws com.ratchetrelay.client.exception.ConnectionException        when the thread was
     *                                                                     interrupted (its interrupt
     *                                                                     flag is set again)
     */
    Batch take();

    /**
     * Waits for the next batch, at most for a time.
     *
     * @param timeout how long to wait
     * @return the batch, or empty when none came in time
     * @throws com.ratchetrelay.client.exception.SubscriptionEndedException as {@link #take()}
     */
    Optional<Batch> poll(Duration timeout);

    /**
     * Moves the subscription: the next batch starts at the position. Batches taken or buffered before
     * are dropped and their acks do nothing. The new cursor is stored at once, as an ack would be.
     *
     * @param position where to go
     * @throws com.ratchetrelay.client.exception.ServerException with {@code BAD_REQUEST} while this
     *                                                           consumer is a standby (another one of
     *                                                           the name is active) or for a sequence
     *                                                           after the end;
     *                                                           {@code CURSOR_BEHIND_RETENTION} for a
     *                                                           sequence retention has removed;
     *                                                           {@code BUSY} (retryable) when another
     *                                                           change came first
     */
    void seek(SeekPosition position);

    /**
     * The topic.
     *
     * @return the topic name
     */
    String topic();

    /**
     * The subscription name.
     *
     * @return the name
     */
    String name();

    /**
     * Ends this consumer: closes its connection. The cursor stays on the server; a standby of the
     * name takes over. A {@link #take()} that waits throws
     * {@link com.ratchetrelay.client.exception.SubscriptionEndedException}.
     */
    @Override
    void close();
}
