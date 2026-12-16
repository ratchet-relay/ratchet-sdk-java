package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;
import java.util.List;
import java.util.Objects;

/**
 * A listener call that threw: what a {@link RatchetErrorHandler} and a {@link DeliveryRecoverer} decide
 * on.
 */
public final class ListenerFailure {

    private final Exception exception;
    private final List<IncomingMessage> deliveries;
    private final int attempts;
    private final boolean batch;
    private final RatchetListenerContainer container;

    ListenerFailure(
            Exception exception,
            List<IncomingMessage> deliveries,
            int attempts,
            boolean batch,
            RatchetListenerContainer container) {
        this.exception = Objects.requireNonNull(exception, "exception");
        this.deliveries = List.copyOf(deliveries);
        this.attempts = attempts;
        this.batch = batch;
        this.container = Objects.requireNonNull(container, "container");
    }

    /**
     * What the listener threw.
     *
     * @return the exception
     */
    public Exception exception() {
        return exception;
    }

    /**
     * The deliveries of the call: one for a single listener, the batch for a batch listener.
     *
     * @return the deliveries, unmodifiable
     */
    public List<IncomingMessage> deliveries() {
        return deliveries;
    }

    /**
     * How many times the listener was called with these deliveries.
     *
     * @return 1 at the first failure
     */
    public int attempts() {
        return attempts;
    }

    /**
     * Whether the listener is a batch listener.
     *
     * @return {@code true} for a batch listener
     */
    public boolean isBatch() {
        return batch;
    }

    /**
     * The container, which names the topic and the subscription.
     *
     * @return the container
     */
    public RatchetListenerContainer container() {
        return container;
    }

    @Override
    public String toString() {
        return "ListenerFailure{"
                + container.getListenerId()
                + ", attempt "
                + attempts
                + ", "
                + deliveries.size()
                + (deliveries.size() == 1 ? " delivery" : " deliveries")
                + ", "
                + exception
                + "}";
    }
}
