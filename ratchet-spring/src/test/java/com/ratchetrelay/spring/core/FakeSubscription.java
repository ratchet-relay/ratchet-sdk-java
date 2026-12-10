package com.ratchetrelay.spring.core;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.internal.impl.TestValues;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.Delivery;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SeekPosition;
import com.ratchetrelay.client.messaging.Subscription;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A {@link Subscription} for tests without a server: {@link #push} hands out batches, acks are
 * recorded by the last sequence of the batch, {@link #end()} ends it as a dropped topic would.
 */
public final class FakeSubscription implements Subscription {

    private static final Object CLOSED = new Object();
    private static final Object ENDED = new Object();

    /** The last sequence of each acked batch, in ack order. */
    public final List<Long> acks = Collections.synchronizedList(new ArrayList<>());

    private final String topic;
    private final String name;
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private volatile boolean closed;

    public FakeSubscription(String topic, String name) {
        this.topic = topic;
        this.name = name;
    }

    /** A delivery with a UTF-8 value and a stable message id. */
    public static Delivery delivery(long sequence, String value) {
        return TestValues.delivery(
                sequence,
                Instant.ofEpochSecond(1_700_000_000L, sequence * 1000),
                MessageId.fromParts("fake", Long.toString(sequence)),
                value.getBytes(StandardCharsets.UTF_8),
                0,
                false,
                true,
                true);
    }

    /** Queues a batch of UTF-8 values with sequences from {@code first}. */
    public Batch push(long first, String... values) {
        List<Delivery> deliveries = new ArrayList<>();

        for (int i = 0; i < values.length; i++) {
            deliveries.add(delivery(first + i, values[i]));
        }

        long last = first + values.length - 1;
        Batch batch =
                TestValues.batch(
                        Collections.unmodifiableList(deliveries),
                        () -> {
                            if (!closed) {
                                acks.add(last);
                            }
                        });
        queue.add(batch);
        return batch;
    }

    /** Ends the subscription as the server would for a dropped topic. */
    public void end() {
        queue.add(ENDED);
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public Batch take() {
        try {
            Object next = queue.take();
            return answer(next);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted");
        }
    }

    @Override
    public Optional<Batch> poll(Duration timeout) {
        try {
            Object next = queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return next == null ? Optional.empty() : Optional.of(answer(next));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted");
        }
    }

    private Batch answer(Object next) {
        if (next == CLOSED) {
            queue.add(CLOSED);
            throw new SubscriptionEndedException("closed", null);
        }

        if (next == ENDED) {
            queue.add(ENDED);
            throw new SubscriptionEndedException("the topic was dropped", null);
        }

        return (Batch) next;
    }

    @Override
    public void seek(SeekPosition position) {
        throw new UnsupportedOperationException("seek");
    }

    @Override
    public String topic() {
        return topic;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void close() {
        closed = true;
        queue.add(CLOSED);
    }

    @Override
    public String toString() {
        return "FakeSubscription{"
                + topic
                + "/"
                + name
                + ", acks "
                + Arrays.toString(acks.toArray())
                + "}";
    }
}
