package com.ratchetrelay.spring.listener;

/**
 * Acks a batch from a listener, with the {@link AckMode#MANUAL} ack mode: all of it, or its messages
 * up to a sequence.
 */
public interface Acknowledgment {

    /**
     * Acks the batch, and with it every message before it in the subscription. Sends without waiting.
     * A batch taken before the subscription reconnected is not acked: its messages come again.
     */
    void acknowledge();

    /**
     * Acks the messages of the batch up to and including {@code sequence}, and every message before
     * them in the subscription: the rest of the batch stays unacked. Sends without waiting, and is
     * not sent for a batch taken before the subscription reconnected, as {@link #acknowledge()}.
     *
     * @param sequence the {@link com.ratchetrelay.client.messaging.IncomingMessage#sequence()} of a message
     *     in the batch
     * @throws IllegalArgumentException when {@code sequence} is before the first message of the
     *     batch or after its last
     */
    void acknowledgeTo(long sequence);
}
