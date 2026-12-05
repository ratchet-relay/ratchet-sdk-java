package com.ratchetrelay.client.exception;

/**
 * A connect, read or write failed or timed out, or the server sent bytes that break the protocol.
 * The connection is closed. A retry on a new connection may succeed.
 */
public final class ConnectionException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what failed
     */
    public ConnectionException(String message) {
        super(message);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message what failed
     * @param cause   the exception that caused it
     */
    public ConnectionException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Always {@code true}: a new connection may succeed.
     *
     * @return {@code true}
     */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
