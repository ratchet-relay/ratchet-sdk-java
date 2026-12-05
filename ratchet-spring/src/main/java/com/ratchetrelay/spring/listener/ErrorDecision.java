package com.ratchetrelay.spring.listener;

/**
 * What a container does after a listener failed: the answer of a {@link RatchetErrorHandler}.
 */
public enum ErrorDecision {

    /** Call the listener again with the same deliveries. */
    RETRY,

    /** Count the deliveries as handled: the batch may be acked. */
    SKIP,

    /** Stop the container without acking: the batch comes again at the next start. */
    STOP
}
