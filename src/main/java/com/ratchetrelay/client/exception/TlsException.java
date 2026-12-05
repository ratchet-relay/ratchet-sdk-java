package com.ratchetrelay.client.exception;

/**
 * A TLS failure: the certificate or key files, the handshake, or a server identity that does not
 * match. A retry does not help until the configuration changes.
 */
public final class TlsException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what failed
     */
    public TlsException(String message) {
        super(message);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message what failed
     * @param cause   the exception that caused it
     */
    public TlsException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Always {@code false}.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
