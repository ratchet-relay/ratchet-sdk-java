package com.ratchetrelay.client.exception;

/**
 * A wait for a cluster change timed out: the change was accepted, but the cluster did not show it
 * in time. It may still finish: read the node list to see where it stands. Thrown by the client,
 * never sent by a server. Not retryable: the same call would ask for a change that is already on
 * its way.
 */
public final class ChangePendingException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what was waited for and what was missing at the end
     */
    public ChangePendingException(String message) {
        super(message);
    }

    /**
     * Always {@code false}: the change may still finish.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
