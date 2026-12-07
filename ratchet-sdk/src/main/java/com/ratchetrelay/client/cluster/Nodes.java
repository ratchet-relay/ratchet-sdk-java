package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;
import java.time.Duration;
import java.util.List;

/**
 * The member nodes of the cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. Reading needs {@code monitor} or
 * {@code admin} on {@code *}; a change needs {@code admin} on {@code *}.
 *
 * <p>A node is named by its address as in its certificate and the member list (an IPv6 address in
 * brackets: {@code [::1]:7443}); the client's {@link com.ratchetrelay.client.AddressResolver} maps it
 * to the address to dial. A change goes to the leader of the cluster group, which answers when it
 * accepted the change, before the cluster saved it. So each change then waits, reading node lists
 * every 50 ms, until the leader's list shows the change and so does the list of the node this
 * client reads from (so {@link #list()} right after the call shows it): 60 seconds, or the given
 * timeout. The timeout covers only that wait; each request has the client's request timeout. A wait
 * that times out throws
 * {@link com.ratchetrelay.client.exception.ChangePendingException}: the change may still finish.
 * The client never retries a refused change.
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

    /**
     * Adds a node and waits until the leader lists it as a member. Same as
     * {@link #add(NodeAddress, WaitFor, Duration)} with {@link WaitFor#MEMBER} and the default wait.
     *
     * @param node the node, as in its certificate
     * @return the new member, as the leader lists it
     */
    NodeInfo add(NodeAddress node);

    /**
     * Adds a node and waits as asked, up to the default wait. Same as
     * {@link #add(NodeAddress, WaitFor, Duration)} with the default wait.
     *
     * @param node    the node, as in its certificate
     * @param waitFor how far to wait
     * @return the new member, as the leader lists it
     */
    NodeInfo add(NodeAddress node, WaitFor waitFor);

    /**
     * Adds a node, as {@code rr_cluster add-node} does. The node must be running and forming (started
     * with no saved member list). First the node gets the member list of the cluster and saves it;
     * then the leader adds it without a vote, and promotes it by itself once it has caught up. The
     * cluster must have 2 or more voters and fewer than 16 members.
     *
     * <p>A node that is not forming is refused, nothing changed:
     * {@link com.ratchetrelay.client.exception.NodeHoldsMemberListException} says to wipe its data
     * folder. That includes a node removed from this cluster, and a node whose earlier add failed
     * after it saved the list (when the leader refused it, or no leader answered): such a node has
     * no data yet, so the wipe loses nothing.
     *
     * <p>A node the cluster lists already gets no member list; this method then asks that node for
     * its node list, as {@code rr_cluster add-node} does. Right after {@link #remove(NodeAddress)}
     * of the same address every node lists it until the removal applies: a node started again as
     * forming then answers {@code FORMING}, and the add is refused with {@code BUSY} (retryable),
     * nothing changed. A listed node that cannot be reached fails the add with that error.
     *
     * @param node    the node, as in its certificate
     * @param waitFor {@link WaitFor#MEMBER} to return once the leader lists it, {@link WaitFor#VOTER}
     *                once it votes
     * @param timeout how long to wait after the leader accepted the node; positive
     * @return the new member, as the leader lists it
     * @throws IllegalArgumentException                                      for a host outside the
     *                                                                       member host rule or a
     *                                                                       timeout that is not
     *                                                                       positive
     * @throws IllegalStateException                                         when the cluster has fewer
     *                                                                       than 2 voters (a
     *                                                                       standalone node cannot
     *                                                                       grow) or already 16
     *                                                                       members; nothing was sent
     * @throws com.ratchetrelay.client.exception.NodeHoldsMemberListException when the node holds
     *                                                                       member list (not
     *                                                                       forming)
     * @throws com.ratchetrelay.client.exception.ServerException             when the node or the
     *                                                                       leader refuses:
     *                                                                       {@code MEMBER_EXISTS},
     *                                                                       {@code MEMBER_ID_CONFLICT},
     *                                                                       {@code LIMIT},
     *                                                                       {@code DENIED},
     *                                                                       {@code NO_LEADER}
     *                                                                       (retryable), or
     *                                                                       {@code BUSY} (retryable)
     *                                                                       when the cluster still
     *                                                                       lists a forming node
     * @throws com.ratchetrelay.client.exception.ChangePendingException       when the wait times out
     */
    NodeInfo add(NodeAddress node, WaitFor waitFor, Duration timeout);

    /**
     * Adds a node that does not vote until {@link #promote(NodeAddress)}, and waits until the leader
     * lists it, up to the default wait. Otherwise as {@link #add(NodeAddress, WaitFor, Duration)}.
     *
     * @param node the node, as in its certificate
     * @return the new member, as the leader lists it
     */
    NodeInfo addReadOnly(NodeAddress node);

    /**
     * Adds a node that does not vote until {@link #promote(NodeAddress)}, and waits until the leader
     * lists it. Otherwise as {@link #add(NodeAddress, WaitFor, Duration)}.
     *
     * @param node    the node, as in its certificate
     * @param timeout how long to wait after the leader accepted the node; positive
     * @return the new member, as the leader lists it
     */
    NodeInfo addReadOnly(NodeAddress node, Duration timeout);

    /**
     * Makes a member a voter and clears its read-only flag, and waits until the leader lists it as a
     * voter, up to the default wait. See {@link #promote(NodeAddress, Duration)}.
     *
     * @param node the member
     * @return the member, as the leader lists it
     */
    NodeInfo promote(NodeAddress node);

    /**
     * Makes a member a voter and clears its read-only flag, and waits until the leader lists it as a
     * voter. A voter is no error.
     *
     * @param node    the member
     * @param timeout how long to wait after the leader accepted the change; positive
     * @return the member, as the leader lists it
     * @throws IllegalArgumentException                                for a host outside the member
     *                                                                 host rule or a timeout that is
     *                                                                 not positive
     * @throws com.ratchetrelay.client.exception.ServerException       {@code NOT_CAUGHT_UP}
     *                                                                 (retryable: ask again later),
     *                                                                 {@code NOT_MEMBER},
     *                                                                 {@code DENIED}
     * @throws com.ratchetrelay.client.exception.ChangePendingException when the wait times out
     */
    NodeInfo promote(NodeAddress node, Duration timeout);

    /**
     * Removes a member and waits until the leader no longer lists it, up to the default wait. See
     * {@link #remove(NodeAddress, Duration)}.
     *
     * @param node the member
     */
    void remove(NodeAddress node);

    /**
     * Removes a member and waits until the leader no longer lists it.
     *
     * @param node    the member
     * @param timeout how long to wait after the leader accepted the change; positive
     * @throws IllegalArgumentException                                for a host outside the member
     *                                                                 host rule or a timeout that is
     *                                                                 not positive
     * @throws com.ratchetrelay.client.exception.ServerException       {@code MEMBER_IS_LEADER}
     *                                                                 (retryable: the node leads the
     *                                                                 cluster group or a data group;
     *                                                                 move each lead with
     *                                                                 {@link DataGroups#transferLeader(String)}
     *                                                                 and remove again),
     *                                                                 {@code MIN_VOTERS_FLOOR} (a
     *                                                                 voter, and fewer than
     *                                                                 {@code min_voters} would be
     *                                                                 left: add a node first, or
     *                                                                 lower the setting),
     *                                                                 {@code NOT_MEMBER},
     *                                                                 {@code DENIED}
     * @throws com.ratchetrelay.client.exception.ChangePendingException when the wait times out
     */
    void remove(NodeAddress node, Duration timeout);
}
