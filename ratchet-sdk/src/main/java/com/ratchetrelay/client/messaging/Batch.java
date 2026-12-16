package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.List;
import java.util.function.LongConsumer;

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

    private final List<IncomingMessage> deliveries;
    private final LongConsumer ackTo;

    private Batch(List<IncomingMessage> deliveries, LongConsumer ackTo) {
        this.deliveries = deliveries;
        this.ackTo = ackTo;
    }

    /**
     * The messages, in topic sequence order.
     *
     * @return at least one message; unmodifiable
     */
    public List<IncomingMessage> messages() {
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
        ackTo.accept(lastSequence());
    }

    /**
     * Acks the messages of this batch up to and including {@code sequence}, and every message
     * before them in the subscription: the rest of the batch stays unacked. Use it to ack a batch
     * in parts, for example after each message that is handled; {@code ackTo} with the sequence
     * of the last message is {@link #ack()}. Acks are cumulative, so an ack of an earlier sequence
     * after a later one changes nothing.
     *
     * <p>Like {@link #ack()}, any thread may call it, it sends without waiting, and it is a quiet
     * no-op for a batch taken before a {@link Subscription#seek(SeekPosition)} or before the
     * subscription reconnected, and after {@link Subscription#close()}.
     *
     * @param sequence the {@link IncomingMessage#sequence()} of a message in this batch
     * @throws IllegalArgumentException when {@code sequence} is before the first message of this
     *     batch or after its last
     */
    public void ackTo(long sequence) {
        long first = deliveries.get(0).sequence();
        long last = lastSequence();

        if (sequence < first || sequence > last) {
            throw new IllegalArgumentException(
                    "sequence "
                            + sequence
                            + " is not in this batch ("
                            + first
                            + " to "
                            + last
                            + ")");
        }

        ackTo.accept(sequence);
    }

    private long lastSequence() {
        return deliveries.get(deliveries.size() - 1).sequence();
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
