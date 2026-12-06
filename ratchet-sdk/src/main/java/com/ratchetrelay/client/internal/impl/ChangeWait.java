package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.routing.Router;
import java.time.Duration;
import java.util.Objects;

/**
 * The wait after a membership or settings change: the leader answers when it accepted the change,
 * before it is committed, so the change is done when the node list shows it. Reads node lists every
 * {@link #POLL_MILLIS} ms (owner, 2026-12-04): see {@link #await}.
 */
final class ChangeWait {

    private static final System.Logger LOG = System.getLogger(ChangeWait.class.getName());

    /** The wait of a change called without a timeout (owner, 2026-12-05: as {@code rr_cluster --healthy-wait}). */
    static final Duration DEFAULT = Duration.ofSeconds(60);

    static final long POLL_MILLIS = 50;

    /** What a node list still lacks. */
    @FunctionalInterface
    interface Check {
        /**
         * @param view the node list
         * @return {@code null} when the list shows the change, else what it lacks, for the message,
         *         as a phrase after the node ("does not list x")
         */
        String missing(View view);
    }

    /** A node list and the node that sent it. */
    static final class View {
        private final NodeAddress node;
        private final NodeListing listing;

        View(NodeAddress node, NodeListing listing) {
            this.node = node;
            this.listing = listing;
        }

        /** The node that answered: the address that was dialled. */
        NodeAddress node() {
            return node;
        }

        NodeListing listing() {
            return listing;
        }
    }

    private ChangeWait() {}

    /**
     * Checks a timeout argument.
     *
     * @param timeout the timeout
     * @return the timeout
     * @throws NullPointerException     for {@code null}
     * @throws IllegalArgumentException when it is not positive
     */
    static Duration checkTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");

        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }

        return timeout;
    }

    /**
     * Waits until a node list shows a change: first the list of the node that accepted it, then the
     * list of the node this client reads from ({@code Route.ANY}), so that a read after the call
     * shows the change. A round in which the leader gives no list goes by the other node alone (a
     * follower shows only committed changes, so its view is no false positive).
     *
     * @param router  the router
     * @param leader  the node that accepted the change, as dialled
     * @param timeout how long to wait
     * @param change  what was changed, for the message ("add node x")
     * @param check   what the list must show
     * @return the leader's list that shows it, or the other node's when the leader gave none
     * @throws ChangePendingException when no list shows it in time, or the thread is interrupted
     *                                (its flag is set again)
     */
    static View await(
            Router router, NodeAddress leader, Duration timeout, String change, Check check) {
        long deadline = System.nanoTime() + timeout.toNanos();
        String what = "list the nodes after the change (" + change + ")";

        for (; ; ) {
            String missing;
            View atLeader = null;

            try {
                Router.Reply r =
                        router.callNode(
                                leader,
                                what,
                                FrameType.NODE_LIST,
                                NodeListing::encodeRequest,
                                FrameType.NODE_LIST_OK);
                atLeader = new View(r.node(), NodeListing.decode(r.body()));
            } catch (RatchetException e) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        "{0} gave no node list, asking any node: {1}",
                        leader,
                        e.getMessage());
            }

            String atLeaderMissing = atLeader == null ? null : check.missing(atLeader);

            if (atLeaderMissing != null) {
                missing = "the leader " + atLeaderMissing;
            } else {
                try {
                    Router.Reply r = NodesImpl.request(router, what);
                    View read = new View(r.node(), NodeListing.decode(r.body()));
                    String readMissing = check.missing(read);

                    if (readMissing == null) {
                        return atLeader != null ? atLeader : read;
                    }

                    missing =
                            "node "
                                    + read.node()
                                    + ", which this client reads from, "
                                    + readMissing;
                } catch (RatchetException e) {
                    if (atLeader != null) {
                        // The leader shows it; the node this client reads from gives no list at
                        // all.
                        return atLeader;
                    }

                    LOG.log(
                            System.Logger.Level.DEBUG,
                            "no node list this round: {0}",
                            e.getMessage());
                    missing = "no node gave a node list (last: " + e.getMessage() + ")";
                }
            }

            long left = deadline - System.nanoTime();

            if (left <= 0) {
                throw new ChangePendingException(
                        "the leader accepted the change ("
                                + change
                                + "), but after "
                                + timeout
                                + " "
                                + missing
                                + "; it may still finish: read the node list");
            }

            try {
                Thread.sleep(Math.min(POLL_MILLIS, Math.max(1, left / 1_000_000)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ChangePendingException(
                        "interrupted while waiting for the change ("
                                + change
                                + "): "
                                + missing
                                + "; it may still finish: read the node list");
            }
        }
    }
}
