package com.ratchetrelay.client.messaging;

/**
 * What the server did with one message of {@link Session#publish(String, OutgoingMessage)}.
 */
public enum PublishResult {

    /** The message is staged in the transaction. */
    PUBLISHED,

    /**
     * The transaction already holds a message with this id: this one is dropped. A message whose id
     * was committed before is dropped at commit, which still succeeds: the id makes a resend safe.
     */
    DUPLICATE
}
