package com.ratchetrelay.client.admin;

/**
 * Administration of the cluster's topics, ACL rules and extensions. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#admin()}.
 */
public interface Admin {

    /**
     * Topics: create, read, update, delete and sample.
     *
     * @return the topic calls
     */
    Topics topics();

    /**
     * ACL rules: read and change.
     *
     * @return the ACL calls
     */
    Acls acls();

    /**
     * Extension ops, and the typed {@code rr_protobuf} schema calls.
     *
     * @return the extension calls
     */
    Extensions extensions();
}
