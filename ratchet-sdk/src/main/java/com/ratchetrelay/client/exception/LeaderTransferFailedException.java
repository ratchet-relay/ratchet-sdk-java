package com.ratchetrelay.client.exception;

import com.ratchetrelay.client.cluster.NodeInfo;

import java.util.Objects;
import java.util.Optional;

/**
 * A leader transfer started but ended with another node leading: another voter won the election, or
 * the transfer timed out on the server and the old leader kept the lead. Asking again can work.
 * Thrown by the client, never sent by a server. Retryable.
 */
public final class LeaderTransferFailedException extends RatchetException {

    private static final long serialVersionUID = 1L;

    private final String group;
    /** Not serialized: {@link NodeInfo} is not serializable. */
    private final transient NodeInfo leader;

    /**
     * Makes an exception.
     *
     * @param message what happened
     * @param group   the group
     * @param leader  the node that leads now, or {@code null} when unknown
     */
    public LeaderTransferFailedException(String message, String group, NodeInfo leader) {
        super(message);
        this.group = Objects.requireNonNull(group, "group");
        this.leader = leader;
    }

    /**
     * The group whose leader was to move.
     *
     * @return the group name
     */
    public String group() {
        return group;
    }

    /**
     * The node that leads the group now, as the node that started the transfer saw it. Empty when
     * unknown, and after the exception was serialized.
     *
     * @return the leader
     */
    public Optional<NodeInfo> leader() {
        return Optional.ofNullable(leader);
    }

    /**
     * Always {@code true}: the same transfer may succeed when asked again.
     *
     * @return {@code true}
     */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
