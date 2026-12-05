package com.ratchetrelay.client.exception;

/**
 * A list (topics or ACL rules) kept changing while the client read it, so the client gave up. The
 * server refused nothing: a list is read one item per request, and items came or went between the
 * requests of every attempt. Thrown by the client, never sent by a server.
 */
public final class ListChangedException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * Makes an exception with a message.
     *
     * @param message what was read and how often
     */
    public ListChangedException(String message) {
        super(message);
    }

    /**
     * Always {@code true}: a later read may find the list at rest.
     *
     * @return {@code true}
     */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
