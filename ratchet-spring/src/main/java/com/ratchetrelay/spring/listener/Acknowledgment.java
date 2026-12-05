package com.ratchetrelay.spring.listener;

/**
 * Acks a batch from a listener, with the {@link AckMode#MANUAL} ack mode.
 */
public interface Acknowledgment {

    /**
     * Acks the batch, and with it every message before it in the subscription. Sends without waiting.
     * A batch taken before the subscription reconnected is not acked: its messages come again.
     */
    void acknowledge();
}
