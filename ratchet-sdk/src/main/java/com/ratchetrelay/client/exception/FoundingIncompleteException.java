package com.ratchetrelay.client.exception;

import com.ratchetrelay.client.NodeAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Founding a cluster failed after some nodes saved the member list: they cannot go back to forming.
 * Stop every node, wipe the data folders of the nodes that committed, and found again. Thrown by the
 * client, never sent by a server; the failure of the first node that did not commit is the cause.
 */
public final class FoundingIncompleteException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /** As text, since {@link NodeAddress} is not serializable. */
    private final String[] committedNodes;

    /**
     * Makes an exception.
     *
     * @param message        what failed
     * @param committedNodes the nodes that saved the member list, as named to the founder
     * @param cause          the failure of the first node that did not commit
     */
    public FoundingIncompleteException(
            String message, List<NodeAddress> committedNodes, Throwable cause) {
        super(message, cause);
        Objects.requireNonNull(committedNodes, "committedNodes");
        this.committedNodes = new String[committedNodes.size()];

        for (int i = 0; i < this.committedNodes.length; i++) {
            this.committedNodes[i] = committedNodes.get(i).toString();
        }
    }

    /**
     * The nodes that saved the member list: wipe their data folders before founding again.
     *
     * @return the nodes, unmodifiable
     */
    public List<NodeAddress> committedNodes() {
        List<NodeAddress> out = new ArrayList<>(committedNodes.length);

        for (String n : committedNodes) {
            out.add(NodeAddress.parse(n));
        }

        return Collections.unmodifiableList(out);
    }

    /**
     * Always {@code false}: the committed nodes are no longer forming.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
