package com.ratchetrelay.client.exception;

/**
 * A subscription ended for good: it was closed, its client closed, its topic dropped, or the server
 * refused to go on (for example its cursor fell behind retention, with the start {@code RESUME}).
 * Opening it again may work where the cause allows, but taking from this one never will.
 */
public final class SubscriptionEndedException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes one.
     *
     * @param message why it ended
     * @param cause   the server's refusal, or {@code null}
     */
    public SubscriptionEndedException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Always {@code false}: the subscription will not deliver again.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
