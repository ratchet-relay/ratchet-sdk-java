package com.ratchetrelay.client.admin;

/**
 * A topic setting that {@link Topics#update(TopicChange)} can change.
 */
public enum TopicSetting {
    /** How long messages are kept. */
    RETENTION,
    /** The largest message the topic takes. */
    MAX_MESSAGE_BYTES,
    /** The size of a segment file. */
    SEGMENT_BYTES
}
