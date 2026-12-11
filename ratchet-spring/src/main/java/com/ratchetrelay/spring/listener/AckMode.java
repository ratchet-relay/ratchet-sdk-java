package com.ratchetrelay.spring.listener;

/**
 * When a listener container acks.
 * Acks are cumulative: an ack covers every message before it in the subscription.
 */
public enum AckMode {

    /** The container acks a batch once every delivery in it is handled or skipped. The default. */
    BATCH,

    /**
     * The listener acks through {@link Acknowledgment#acknowledge()}, or up to a message of the
     * batch through {@link Acknowledgment#acknowledgeTo(long)}. Batch listeners only: a single
     * listener with {@code MANUAL} fails at start.
     */
    MANUAL
}
