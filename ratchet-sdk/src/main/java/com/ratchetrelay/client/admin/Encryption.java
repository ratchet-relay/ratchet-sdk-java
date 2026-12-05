package com.ratchetrelay.client.admin;

/**
 * Whether a new topic encrypts its files at rest.
 */
public enum Encryption {
    /** As the server's {@code file_encryption_enabled} setting says. */
    SERVER_DEFAULT,
    /** Encrypted. */
    ON,
    /** Not encrypted. */
    OFF
}
