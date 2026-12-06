package com.ratchetrelay.spring.listener;

import java.util.Optional;

/**
 * A listener container: one {@code Subscription} (topic and subscription name) and one consumer
 * thread that takes batches, calls the listener and acks.
 *
 * @see DefaultRatchetListenerContainer
 */
public interface RatchetListenerContainer {

    /**
     * Subscribes and starts taking batches. Does nothing when running. Clears an earlier stop cause.
     *
     * @throws IllegalStateException when no listener is set
     */
    void start();

    /**
     * Stops taking batches; the deliveries in hand may finish within the shutdown timeout, then the
     * subscription is closed. A batch not finished is not acked and comes again. Blocks until stopped.
     */
    void stop();

    /**
     * Whether the container runs: from {@link #start()} until {@link #stop()}, or until it stopped by
     * itself.
     *
     * @return {@code true} while running
     */
    boolean isRunning();

    /**
     * The id: the registry key, and part of the thread names.
     *
     * @return the id
     */
    String getListenerId();

    /**
     * The topic.
     *
     * @return the topic name
     */
    String getTopic();

    /**
     * The subscription name.
     *
     * @return the name
     */
    String getSubscription();

    /**
     * Sets the listener: a {@link DeliveryListener}, {@link BatchListener},
     * {@link AsyncDeliveryListener} or {@link AsyncBatchListener}.
     *
     * @param listener the listener
     * @throws IllegalArgumentException when it is none of them, or several
     * @throws IllegalStateException    when the settings do not suit it (a {@code MANUAL} ack mode on a
     *                                  single listener, a delivery concurrency above 1 on a batch
     *                                  listener), or the container runs
     */
    void setupMessageListener(Object listener);

    /**
     * Why the container stopped by itself: an error the error handler would not get past, a failed
     * subscribe, or an ended subscription. For health.
     *
     * @return the cause; empty while running, and after a {@link #stop()}
     */
    Optional<Throwable> getStopCause();
}
