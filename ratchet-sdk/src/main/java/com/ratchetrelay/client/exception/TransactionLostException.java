package com.ratchetrelay.client.exception;

/**
 * The open transaction of a session is gone, with everything it staged. The server aborted it
 * ({@code TXN_ABORTED}: it ran past the transaction timeout, or its data group changed leader), a
 * publish was redirected to another leader, or the connection was lost before the commit was sent.
 * Nothing of it was stored: publish the same messages, with the same ids, in a new transaction.
 */
public final class TransactionLostException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message why the transaction is gone
     */
    public TransactionLostException(String message) {
        super(message);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message why the transaction is gone
     * @param cause   the failure that lost it
     */
    public TransactionLostException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Always {@code true}: the transaction can be done again in a new one.
     *
     * @return {@code true}
     */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
