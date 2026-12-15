package com.ratchetrelay.client.exception;

/**
 * The code of an error the server sent. A code this client does not know is {@link #UNKNOWN}:
 * {@link ServerException#rawCode()} keeps its number.
 */
public enum ErrorCode {
    /** A code this client does not know. */
    UNKNOWN,
    /** A malformed or unsupported request. */
    BAD_REQUEST,
    /** The principal may not do this. */
    DENIED,
    /** The topic name or id is taken. */
    TOPIC_EXISTS,
    /** No leader is known: the node did not take the request. Retryable, after a wait. */
    NO_LEADER,
    /** The node is at its connection limit. */
    TOO_MANY_CONNECTIONS,
    /**
     * The node did not take the request: it was never logged, or a new leader cut its log entry.
     * Retryable: sending the same request again is always safe.
     */
    BUSY,
    /** The node failed: the outcome may be unknown. */
    INTERNAL,
    /** The ACL table changed: read it and try again. */
    ACL_VERSION,
    /** The rule does not exist. */
    NOT_FOUND,
    /** A fixed capacity is full. */
    LIMIT,
    /** The topic does not exist. */
    UNKNOWN_TOPIC,
    /** The message is above the topic limit. */
    MESSAGE_TOO_LARGE,
    /** The transaction passes a size or count limit. */
    TXN_TOO_LARGE,
    /** The transaction is gone: timeout or leader change. */
    TXN_ABORTED,
    /** No open transaction, or a transaction id the node does not know. */
    TXN_UNKNOWN,
    /** A rollback of a transaction that is already committed. */
    TXN_COMMITTED,
    /** The subscription is not open on this connection. */
    UNKNOWN_SUBSCRIPTION,
    /** The next message was deleted by retention. */
    CURSOR_BEHIND_RETENTION,
    /** The topic of the subscription was dropped. */
    TOPIC_DELETED,
    /** The topic settings changed: read them and try again. */
    TOPIC_VERSION,
    /** The change reduces something and was not confirmed. */
    CONFIRM_REQUIRED,
    /** A prepare holds a message id that is already taken. */
    CONFLICT,
    /** An extension is not loaded on a node. */
    EXT_MISSING,
    /** No such extension or op, or it is not enabled on the topic. */
    EXT_UNKNOWN_OP,
    /** An extension of the topic failed on this node: publishes are refused. */
    EXT_FAILED,
    /** This node takes no clients without admin or monitor. Retryable on another node. */
    NOT_ACCEPTING,
    /** The node is already a member. */
    MEMBER_EXISTS,
    /** The node is not a member. */
    NOT_MEMBER,
    /** The node has not caught up with the log. Retryable. */
    NOT_CAUGHT_UP,
    /**
     * The leader cannot be removed. Retryable after another node leads: move the leader with
     * {@link com.ratchetrelay.client.cluster.DataGroups#transferLeader(String)}.
     */
    MEMBER_IS_LEADER,
    /** Another member has the id of this address. */
    MEMBER_ID_CONFLICT,
    /** The node waits to be founded. Retryable. */
    FORMING,
    /** A founding request to a node that is already a member. */
    NOT_FORMING,
    /** The address of the node is not in the member list. */
    SELF_NOT_IN_LIST,
    /** A founding commit without a held list, or with another list. */
    FOUND_MISMATCH,
    /** The removal would leave fewer voters than the minimum. */
    MIN_VOTERS_FLOOR,
    /** The minimum voters is above the voters: add a node first. */
    MIN_VOTERS_ABOVE,
    /** The topics of a transaction are in two data groups. */
    TXN_GROUPS,
    /** The data group name is taken. */
    GROUP_EXISTS,
    /** The node is a member of the group without a vote: it cannot lead. */
    NOT_VOTER,
    /**
     * No other voter of the group is healthy and caught up: no node can take the lead now.
     * Retryable: a voter is often behind or without an ok health report only for a moment, after a
     * write or an election.
     */
    NO_CANDIDATE,
    /**
     * The node saved its member list and restarts as a member: it answers this between its founding
     * commit and the restart. Retryable.
     */
    FOUNDED,
    /**
     * The node is stopping and did not take the request. Retryable on another node: the client
     * sends its next request, and a subscription subscribes again, through another node.
     */
    STOPPING
}
