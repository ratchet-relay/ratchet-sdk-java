package com.ratchetrelay.spring.listener;

/**
 * Decides what a container does when its listener throws. Retries run in place: the handler is called
 * on the thread that called the listener, and nothing is acked or taken until it answers. It may block
 * for a backoff; a handler that sleeps should wake when {@link ListenerFailure#container()} stops
 * running.
 *
 * <p>Under {@code delivery-concurrency} above 1 it is called from several workers at once.
 *
 * @see DefaultRatchetErrorHandler
 */
@FunctionalInterface
public interface RatchetErrorHandler {

    /**
     * Decides after a failure.
     *
     * @param failure the failure, with the attempt count
     * @return {@code RETRY}, {@code SKIP} or {@code STOP}
     */
    ErrorDecision handle(ListenerFailure failure);
}
