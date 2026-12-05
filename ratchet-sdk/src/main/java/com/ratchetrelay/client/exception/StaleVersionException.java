package com.ratchetrelay.client.exception;

/**
 * A topic or ACL change was built from a snapshot that is no longer current: the server answered
 * {@code TOPIC_VERSION} or {@code ACL_VERSION}. Read the topic or the ACL table again and build the
 * change from the new snapshot.
 */
public final class StaleVersionException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what was refused
     */
    public StaleVersionException(String message) {
        super(message);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message what was refused
     * @param cause   the exception that caused it
     */
    public StaleVersionException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * Always {@code false}: the same change fails again. A change built from a new snapshot may
     * succeed.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
