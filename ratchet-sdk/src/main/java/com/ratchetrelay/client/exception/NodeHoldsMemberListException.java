package com.ratchetrelay.client.exception;

import com.ratchetrelay.client.NodeAddress;

import java.util.Objects;

/**
 * A node to add is not forming: it saved a member list, from a failed earlier add, a removal from
 * this cluster, or another cluster. It cannot be added until it forms again: stop it, wipe its data
 * folder and start it again. A node whose earlier add failed has no data yet, so the wipe loses
 * nothing. Nothing was changed. Thrown by the client, never sent by a server. Not retryable.
 */
public final class NodeHoldsMemberListException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /** As text, since {@link NodeAddress} is not serializable. */
    private final String node;

    /**
     * Makes an exception.
     *
     * @param message what was found
     * @param node    the node, as named to the add
     * @param cause   the refusal of the node, or {@code null}
     */
    public NodeHoldsMemberListException(String message, NodeAddress node, Throwable cause) {
        super(message, cause);
        this.node = Objects.requireNonNull(node, "node").toString();
    }

    /**
     * The node that holds a member list: wipe its data folder.
     *
     * @return the node, as named to the add
     */
    public NodeAddress node() {
        return NodeAddress.parse(node);
    }

    /**
     * Always {@code false}: the node keeps its list until its data folder is wiped.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
