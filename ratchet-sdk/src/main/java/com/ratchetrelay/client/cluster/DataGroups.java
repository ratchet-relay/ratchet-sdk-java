package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.NodeAddress;
import java.time.Duration;
import java.util.List;

/**
 * The data groups of the cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. Reading needs {@code monitor} or
 * {@code admin} on {@code *}; a leader transfer needs {@code admin} on {@code *}.
 */
public interface DataGroups {

    /**
     * Lists the groups as one node sees them: the cluster group first, then the default group, then
     * the others. The list is read one group per request, all from one node; when groups come or go
     * during the read, it starts again.
     *
     * @return the groups, unmodifiable
     * @throws com.ratchetrelay.client.exception.ListChangedException when groups kept coming or going
     *                                                                 during 5 reads
     * @throws com.ratchetrelay.client.exception.ServerException       {@code DENIED} without
     *                                                                 {@code monitor} or {@code admin}
     *                                                                 on {@code *}
     */
    List<DataGroupInfo> list();

    /**
     * Lists the groups as one node sees them, as {@link #list()} does. Every request goes to that
     * node only: the list is never read from another node in its place, and the client's primary
     * node does not change. The address is the one the node advertises (as in
     * {@link NodeInfo#address()}); the client's {@link com.ratchetrelay.client.AddressResolver} maps
     * it to the address to dial.
     *
     * <p>Use it to read the leader, the members and the txlog bytes of a group from a node that runs
     * it ({@link DataGroupInfo#isHostedByAnsweringNode()}).
     *
     * <p>A node that is in the member list but has not joined yet refuses with {@code FORMING} or
     * {@code FOUNDED} (both retryable).
     *
     * @param node the node to ask
     * @return the groups, unmodifiable
     * @throws com.ratchetrelay.client.exception.ListChangedException when groups kept coming or going
     *                                                                 during 5 reads
     * @throws com.ratchetrelay.client.exception.ServerException       {@code DENIED} without
     *                                                                 {@code monitor} or {@code admin}
     *                                                                 on {@code *}
     * @throws com.ratchetrelay.client.exception.ConnectionException   when the node cannot be reached
     *                                                                 or does not answer in time
     */
    List<DataGroupInfo> list(NodeAddress node);

    /**
     * Moves the lead of a group to the voter the leader picks, and waits up to 60 seconds. See
     * {@link #transferLeader(String, NodeAddress, Duration)}.
     *
     * @param group the group name, {@code cluster} for the cluster group
     * @return the new leader
     */
    NodeInfo transferLeader(String group);

    /**
     * Moves the lead of a group to the voter the leader picks: the one with an ok health report and
     * the most log, ties to the lowest id. See {@link #transferLeader(String, NodeAddress, Duration)}.
     *
     * @param group   the group name, {@code cluster} for the cluster group
     * @param timeout how long to wait after the transfer started; positive
     * @return the new leader
     * @throws com.ratchetrelay.client.exception.ServerException {@code NO_CANDIDATE} when no other
     *                                                           voter is healthy and caught up;
     *                                                           retryable, as that is often so
     *                                                           only for a moment after a write
     *                                                           or an election
     */
    NodeInfo transferLeader(String group, Duration timeout);

    /**
     * Moves the lead of a group to a voter, and waits up to 60 seconds. See
     * {@link #transferLeader(String, NodeAddress, Duration)}.
     *
     * @param group the group name, {@code cluster} for the cluster group
     * @param to    the voter, as in its certificate
     * @return the new leader
     */
    NodeInfo transferLeader(String group, NodeAddress to);

    /**
     * Moves the lead of a group to a voter, as {@code rr_cluster transfer-leader} does. The request
     * goes to the group's leader, which answers when the transfer started. While it runs the group
     * takes no publish, at most one election timeout. The call then waits, reading the group every
     * 50 ms from the node that started the transfer (only it knows that a transfer runs), until the
     * transfer is over; when the client reads from a node that hosts the group, also until that node
     * shows the new leader. A voter that already leads is no error. To remove a node that leads
     * ({@code MEMBER_IS_LEADER}), move the lead of every group it leads first, the cluster group and
     * data groups alike; {@link #list()} names the groups.
     *
     * @param group   the group name, {@code cluster} for the cluster group
     * @param to      the voter, as in its certificate; the voter must have an ok health report and
     *                every committed entry
     * @param timeout how long to wait after the transfer started; positive
     * @return the new leader, as the node that started the transfer lists it
     * @throws IllegalArgumentException                                     for a group name outside
     *                                                                      the name rule, a host
     *                                                                      outside the member host
     *                                                                      rule, or a timeout that is
     *                                                                      not positive
     * @throws com.ratchetrelay.client.exception.ServerException            {@code NOT_FOUND} (no
     *                                                                      such group),
     *                                                                      {@code NOT_MEMBER},
     *                                                                      {@code NOT_VOTER},
     *                                                                      {@code NOT_CAUGHT_UP}
     *                                                                      (retryable: no ok report
     *                                                                      or behind),
     *                                                                      {@code BUSY} (retryable: a
     *                                                                      transfer runs),
     *                                                                      {@code DENIED}
     * @throws com.ratchetrelay.client.exception.LeaderTransferFailedException when the transfer
     *                                                                      ended with another
     *                                                                      leader (retryable)
     * @throws com.ratchetrelay.client.exception.ChangePendingException      when the wait times out
     */
    NodeInfo transferLeader(String group, NodeAddress to, Duration timeout);
}
