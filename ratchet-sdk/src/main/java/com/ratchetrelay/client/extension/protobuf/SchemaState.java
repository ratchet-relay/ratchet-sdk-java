package com.ratchetrelay.client.extension.protobuf;

/**
 * The state of a schema version of a topic.
 */
public enum SchemaState {
    /** Messages are checked against it. */
    ACTIVE,
    /** Still accepted, but on its way out. */
    DEPRECATED,
    /** No longer accepted; it cannot come back. A purged version stays retired, without its text. */
    RETIRED
}
