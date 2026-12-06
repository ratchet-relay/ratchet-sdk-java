package com.ratchetrelay.client.exception;

/**
 * A topic create succeeded, but the topic was gone when the client read it back: something dropped
 * it in between. The create is done; only its result could not be read. Thrown by the client, never
 * sent by a server.
 *
 * <p>Do not simply retry the create: it makes a second topic with a new id, or fails with
 * {@code TOPIC_EXISTS} when another one took the name.
 */
public final class CreatedButNotReadException extends RatchetException {

    private static final long serialVersionUID = 1L;

    private final String topicName;
    private final long topicId;

    /**
     * Makes an exception.
     *
     * @param topicName the name of the topic that was created
     * @param topicId   the id the server gave it
     * @param message   what happened
     */
    public CreatedButNotReadException(String topicName, long topicId, String message) {
        super(message);

        if (topicName == null) {
            throw new NullPointerException("topicName");
        }

        this.topicName = topicName;
        this.topicId = topicId;
    }

    /**
     * The name of the topic that was created.
     *
     * @return the topic name
     */
    public String topicName() {
        return topicName;
    }

    /**
     * The id the server gave the created topic.
     *
     * @return the topic id
     */
    public long topicId() {
        return topicId;
    }

    /**
     * Always {@code false}: the create already happened.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
