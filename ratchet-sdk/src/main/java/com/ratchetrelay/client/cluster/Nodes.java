package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;

import java.util.List;

/**
 * The member nodes of the cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. The caller needs {@code monitor} or
 * {@code admin} on {@code *}.
 */
public interface Nodes {

    /**
     * Lists the members and the health of each, as one node knows them. Any node answers, from its
     * own view.
     *
     * @return the members in the order the server sent them, unmodifiable
     * @throws com.ratchetrelay.client.exception.ServerException {@code DENIED} without {@code monitor}
     *                                                           or {@code admin} on {@code *}
     */
    List<NodeInfo> list();

    /**
     * Asks one node for its own live health. The request goes to that node only: it is never sent
     * to another node in its place. The address is the one the node advertises (as in
     * {@link NodeInfo#address()}); the client's {@link com.ratchetrelay.client.AddressResolver} maps
     * it to the address to dial. The answer is never {@link HealthState#UNKNOWN}.
     *
     * <p>A node that cannot answer is not reported as a state: the call throws, and a probe treats
     * the exception as unhealthy.
     *
     * @param node the node
     * @return its health
     * @throws com.ratchetrelay.client.exception.ServerException     {@code BUSY} (retryable) when the
     *                                                               node's consensus thread is stuck;
     *                                                               {@code DENIED} without
     *                                                               {@code monitor} or {@code admin} on
     *                                                               {@code *}
     * @throws com.ratchetrelay.client.exception.ConnectionException when the node cannot be reached or
     *                                                               does not answer in time
     */
    NodeHealth health(NodeAddress node);
}
