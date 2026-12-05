package com.ratchetrelay.spring.listener;

/**
 * What to do with deliveries whose retries are used up.
 *
 * @see DeliveryRecoverers
 * @see DeadLetterPublishingRecoverer
 */
@FunctionalInterface
public interface DeliveryRecoverer {

    /**
     * Recovers the deliveries of a failure.
     *
     * @param failure the last failure
     * @return {@code SKIP} (the batch may be acked) or {@code STOP} (the container stops without
     *         acking); {@code RETRY} counts as {@code STOP}
     */
    ErrorDecision recover(ListenerFailure failure);
}
