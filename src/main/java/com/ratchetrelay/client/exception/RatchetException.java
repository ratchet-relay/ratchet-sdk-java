package com.ratchetrelay.client.exception;

/**
 * The base of every exception the client throws. All are unchecked.
 */
public abstract class RatchetException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what failed
     */
    protected RatchetException(String message) {
        super(message);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message what failed
     * @param cause   the exception that caused it
     */
    protected RatchetException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Tells whether the same call may succeed when it is made again.
     *
     * @return {@code true} when a retry may succeed
     */
    public abstract boolean isRetryable();
}
