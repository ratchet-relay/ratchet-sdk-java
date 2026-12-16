package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * A listener called once per delivery that finishes later, for a container made in code. Give it to
 * {@link RatchetListenerContainer#setupMessageListener(Object)}.
 *
 * <p>The container calls it on its consumer thread and treats the delivery as handled when the future
 * completes. At most {@linkplain ContainerProperties#setDeliveryConcurrency(int) delivery concurrency}
 * futures are in flight (default 1: the next delivery is called after the previous future completes).
 * A failed future, or an exception from the call, goes to the error handler on the consumer thread; a
 * retry calls the listener again.
 *
 * <p>A stop that outlasts the {@linkplain ContainerProperties#setShutdownTimeout(Duration) shutdown
 * timeout} cancels the returned future and does not ack, so the same delivery comes again at the next
 * start. Cancelling a {@code CompletableFuture} does not stop the work behind it: make that work safe
 * to repeat (for example, keyed on the message id), or stop it when the returned future is cancelled
 * ({@code whenComplete} and {@code isCancelled()}). The cancel reaches only the future returned here,
 * not the stages it was built from.
 */
@FunctionalInterface
public interface AsyncDeliveryListener {

    /**
     * Starts handling one delivery.
     *
     * @param delivery the delivery
     * @return completes when the delivery is handled; {@code null} counts as handled
     */
    CompletableFuture<?> onDelivery(IncomingMessage delivery);
}
