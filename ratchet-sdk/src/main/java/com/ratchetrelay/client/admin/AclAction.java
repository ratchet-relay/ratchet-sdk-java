package com.ratchetrelay.client.admin;

/**
 * What an ACL rule allows on the topics it names.
 */
public enum AclAction {
    /** Publish messages. */
    PUBLISH,
    /** Subscribe and sample. */
    CONSUME,
    /** Create, update and delete topics, and change ACL rules. */
    ADMIN,
    /** Read health and the node list. */
    MONITOR
}
