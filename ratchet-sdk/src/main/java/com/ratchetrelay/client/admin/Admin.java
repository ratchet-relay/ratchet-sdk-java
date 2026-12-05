package com.ratchetrelay.client.admin;

/**
 * Administration of the cluster's topics and ACL rules. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#admin()}.
 */
public interface Admin {

    /**
     * Topics: create, read and drop.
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
}
