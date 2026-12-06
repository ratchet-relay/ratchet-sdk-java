package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.List;

/**
 * Messages a subscription delivered together, taken with {@link Subscription#take()}. Ack it once its
 * messages are handled: the server keeps sending only while fewer than its window of messages (1,000
 * by default) are unacked, and after a reconnect or a takeover it sends again every message after
 * the last ack.
 */
public final class Batch {

    static {
        Values.registerBatch(Batch::new);
    }

    private final List<Delivery> deliveries;
    private final Runnable ack;

    private Batch(List<Delivery> deliveries, Runnable ack) {
        this.deliveries = deliveries;
        this.ack = ack;
    }

    /**
     * The messages, in topic sequence order.
     *
     * @return at least one message; unmodifiable
     */
    public List<Delivery> deliveries() {
        return deliveries;
    }

    /**
     * Acks this batch and every message before it in the subscription: today the server's ack is
     * cumulative, so ack batches in the order they were taken. Any thread may call it; it sends
     * without waiting for an answer, and the server sends none.
     *
     * <p>A quiet no-op for a batch taken before a {@link Subscription#seek(SeekPosition)} or before
     * the subscription reconnected (its messages come again), and after
     * {@link Subscription#close()}.
     */
    public void ack() {
        ack.run();
    }

    @Override
    public String toString() {
        return "Batch{"
                + deliveries.size()
                + " messages, sequences "
                + deliveries.get(0).sequence()
                + " to "
                + deliveries.get(deliveries.size() - 1).sequence()
                + "}";
    }
}
