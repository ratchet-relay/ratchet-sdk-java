package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A listener called once per batch that finishes later, for a container made in code. Give it to
 * {@link RatchetListenerContainer#setupMessageListener(Object)}.
 *
 * <p>The container calls it on its consumer thread and treats the batch as handled when the future
 * completes. A failed future, or an exception from the call, goes to the error handler on the consumer
 * thread, which retries the whole batch.
 *
 * <p>A stop that outlasts the {@linkplain ContainerProperties#setShutdownTimeout(Duration) shutdown
 * timeout} cancels the returned future and does not ack, so the same batch comes again at the next
 * start. Cancelling a {@code CompletableFuture} does not stop the work behind it: make that work safe
 * to repeat (for example, keyed on the message id), or stop it when the returned future is cancelled
 * ({@code whenComplete} and {@code isCancelled()}). The cancel reaches only the future returned here,
 * not the stages it was built from.
 */
@FunctionalInterface
public interface AsyncBatchListener {

    /**
     * Starts handling one batch.
     *
     * @param deliveries     the deliveries, in sequence order
     * @param acknowledgment acks the batch; {@code null} unless the ack mode is {@link AckMode#MANUAL}
     * @return completes when the batch is handled; {@code null} counts as handled
     */
    CompletableFuture<?> onBatch(List<IncomingMessage> deliveries, Acknowledgment acknowledgment);
}
