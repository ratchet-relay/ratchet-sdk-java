package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.client.exception.ChangePendingException;
import com.ratchetrelay.client.exception.FoundingIncompleteException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.FoundFrames;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.NodeListing;
import com.ratchetrelay.client.internal.protocol.NodeRow;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import com.ratchetrelay.client.internal.routing.Router;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The founding flow behind {@link com.ratchetrelay.client.cluster.ClusterFounder}, as
 * {@code start_cluster} in {@code src/cli/rr_cluster.c} runs it: connect to every node (a failure:
 * nothing was sent); {@code FOUND_PREPARE} to every node (a refusal: {@code FOUND_ABORT} to every node);
 * {@code FOUND_COMMIT} in order (a failure of the first: abort the rest; a later one: report the
 * committed nodes); then read node lists until the leader has applied the founding member list (the
 * {@code FOUNDED} flag on its own row) and lists every node with a health report
 * ({@code rrc_found_wait}). Until it applied the list, the leader answers {@code MEMBER_ADD} with
 * {@code BUSY}. Every request goes to its node only ({@link Router#callNodeOnly}).
 */
public final class Founding {

    private static final System.Logger LOG = System.getLogger(Founding.class.getName());

    /** As {@code rrc_found_wait}: a short connect, so a node that restarts does not hold up a round. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final long POLL_MILLIS = 250;

    /** A founded node restarts as a member 300 ms after its commit ({@code rr_server_run}): poll after that. */
    private static final long RESTART_MILLIS = 500;

    private Founding() {}

    /**
     * Founds a cluster. The arguments were checked by the builder.
     *
     * @return the members as the leader lists them
     */
    public static List<NodeInfo> found(
            List<NodeAddress> nodes,
            int voters,
            ClusterSettings settings,
            TlsConfig tls,
            ServerIdentity identity,
            AddressResolver resolver,
            Duration wait) {
        List<NodeAddress> dial = new ArrayList<>(nodes.size());

        for (NodeAddress n : nodes) {
            NodeAddress d = resolver.resolve(n);

            if (d == null) {
                throw new NullPointerException("the AddressResolver returned null for " + n);
            }

            dial.add(d);
        }

        Router router =
                Router.connect(
                        dial,
                        Values.tlsConfig().sslContext(tls),
                        identity,
                        resolver,
                        null,
                        CONNECT_TIMEOUT,
                        REQUEST_TIMEOUT,
                        0);

        try {
            return found(router, nodes, voters, settings, wait);
        } finally {
            router.close();
        }
    }

    private static List<NodeInfo> found(
            Router router,
            List<NodeAddress> nodes,
            int voters,
            ClusterSettings settings,
            Duration wait) {
        // 1. Reach every node before anything is sent that changes one. A forming node answers most
        // requests with FORMING, NODE_LIST too: the connection and its hello are the check.
        RatchetException failed = null;

        for (NodeAddress n : nodes) {
            try {
                router.connectNode(n);
            } catch (RatchetException e) {
                failed = first(failed, e);
            }
        }

        if (failed != null) {
            throw failed;
        }

        // 2. Every node holds the list, or every node is told to drop it.
        List<FoundFrames.Node> list = new ArrayList<>(nodes.size());

        for (NodeAddress n : nodes) {
            list.add(new FoundFrames.Node(n.host(), n.port()));
        }

        SettingsBlock block =
                new SettingsBlock(
                        settings.maxFrameBytes(),
                        settings.maxInflightAppends(),
                        settings.minVoters(),
                        settings.maxGroups());
        int digest = FoundFrames.digest(FoundFrames.encodePrepare(0, voters, block, list));

        for (NodeAddress n : nodes) {
            try {
                FoundFrames.decodeOk(
                        router.callNodeOnly(
                                        n,
                                        "give " + n + " the member list",
                                        FrameType.FOUND_PREPARE,
                                        id -> FoundFrames.encodePrepare(id, voters, block, list),
                                        FrameType.FOUND_OK)
                                .body());
            } catch (RatchetException e) {
                failed = first(failed, e);
            }
        }

        if (failed != null) {
            abort(router, nodes, 0);
            throw failed;
        }

        // 3. Every node saves the list. After the first commit nothing can be undone.
        List<NodeAddress> committed = new ArrayList<>();

        for (int i = 0; i < nodes.size(); i++) {
            NodeAddress n = nodes.get(i);

            try {
                FoundFrames.decodeOk(
                        router.callNodeOnly(
                                        n,
                                        "make " + n + " save the member list",
                                        FrameType.FOUND_COMMIT,
                                        id -> FoundFrames.encodeCommit(id, digest),
                                        FrameType.FOUND_OK)
                                .body());
                committed.add(n);
                // The node restarts as a member about 300 ms after its commit and drops the
                // connection.
                router.disconnectNode(n);
            } catch (RatchetException e) {
                if (committed.isEmpty()) {
                    abort(router, nodes, i);
                    throw e;
                }

                failed = first(failed, e);
            }
        }

        if (failed != null) {
            throw new FoundingIncompleteException(
                    committed.size()
                            + " of "
                            + nodes.size()
                            + " nodes saved the member "
                            + "list and cannot go back to forming: stop every node, wipe the data folders of "
                            + committed
                            + " and found again. First failure: "
                            + failed.getMessage(),
                    committed,
                    failed);
        }

        // 4. Wait until the leader applied the founding list and lists every node with a health
        // report.
        return await(router, nodes, wait);
    }

    private static RatchetException first(RatchetException first, RatchetException e) {
        if (first == null) {
            return e;
        }

        first.addSuppressed(e);
        return first;
    }

    /** Best effort: a node that does not confirm drops the list by itself after its hold timeout. */
    private static void abort(Router router, List<NodeAddress> nodes, int from) {
        for (NodeAddress n : nodes.subList(from, nodes.size())) {
            try {
                FoundFrames.decodeOk(
                        router.callNodeOnly(
                                        n,
                                        "tell " + n + " to drop the member list",
                                        FrameType.FOUND_ABORT,
                                        FoundFrames::encodeAbort,
                                        FrameType.FOUND_OK)
                                .body());
            } catch (RatchetException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "{0} did not confirm the abort; it drops the member list by "
                                + "itself after prepare_hold_timeout: {1}",
                        n,
                        e.getMessage());
            }
        }
    }

    private static NodeListing nodeList(Router router, NodeAddress n) {
        return NodeListing.decode(
                router.callNodeOnly(
                                n,
                                "list the nodes of " + n,
                                FrameType.NODE_LIST,
                                NodeListing::encodeRequest,
                                FrameType.NODE_LIST_OK)
                        .body());
    }

    private static List<NodeInfo> await(Router router, List<NodeAddress> nodes, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        String missing = "no node knows a leader";

        if (!pause(Math.min(RESTART_MILLIS, wait.toMillis()))) {
            throw new ChangePendingException(
                    "interrupted while waiting for the cluster: " + missing);
        }

        for (; ; ) {
            missing = "no node knows a leader";

            for (NodeAddress n : nodes) {
                NodeListing view;

                try {
                    view = nodeList(router, n);
                } catch (RatchetException e) {
                    // A node restarts as a member right after its commit: ask again in the next
                    // round.
                    LOG.log(
                            System.Logger.Level.DEBUG,
                            "{0} gave no node list yet: {1}",
                            n,
                            e.getMessage());
                    continue;
                } finally {
                    // A connection per read, as rrc_found_wait does: one kept open would be cut by
                    // the restart.
                    router.disconnectNode(n);
                }

                if (!isLeaderView(view)) {
                    if (knowsLeader(view) && missing.startsWith("no node")) {
                        missing = "a leader is known but did not answer";
                    }

                    continue;
                }

                missing = missingAtLeader(view, nodes);

                if (missing == null) {
                    List<NodeInfo> out = new ArrayList<>(view.nodes().size());

                    for (NodeRow row : view.nodes()) {
                        out.add(NodeInfos.nodeInfo(n, row));
                    }

                    return Collections.unmodifiableList(out);
                }

                break;
            }

            long left = deadline - System.nanoTime();

            if (left <= 0) {
                throw new ChangePendingException(
                        "every node saved the member list, but the cluster was not healthy "
                                + "after "
                                + wait
                                + ": "
                                + missing
                                + ". The nodes keep running as members: read the node list, "
                                + "or stop them, wipe every data folder and found again");
            }

            if (!pause(Math.min(POLL_MILLIS, Math.max(1, left / 1_000_000)))) {
                throw new ChangePendingException(
                        "interrupted while waiting for the cluster: " + missing);
            }
        }
    }

    /** Sleeps; false when interrupted (the flag is set again). */
    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The answering node leads the cluster group. */
    private static boolean isLeaderView(NodeListing view) {
        for (NodeRow r : view.nodes()) {
            if (r.leader() && r.self()) {
                return true;
            }
        }

        return false;
    }

    private static boolean knowsLeader(NodeListing view) {
        for (NodeRow r : view.nodes()) {
            if (r.leader()) {
                return true;
            }
        }

        return false;
    }

    /**
     * What the leader does not show yet, or null when it applied the founding list and lists every
     * node with a report.
     */
    private static String missingAtLeader(NodeListing view, List<NodeAddress> nodes) {
        boolean founded = false;

        for (NodeRow r : view.nodes()) {
            if (r.self() && r.founded()) {
                founded = true;
            }
        }

        List<String> notListed = new ArrayList<>();
        List<String> noReport = new ArrayList<>();

        for (NodeAddress n : nodes) {
            NodeRow found = null;

            for (NodeRow r : view.nodes()) {
                if (r.port() == n.port() && r.host().equals(n.host())) {
                    found = r;
                }
            }

            if (found == null) {
                notListed.add(n.toString());
            } else if (found.state() == NodeRow.STATE_UNKNOWN) {
                noReport.add(n.toString());
            }
        }

        List<String> parts = new ArrayList<>();

        if (!founded) {
            parts.add("the leader has not applied the founding member list");
        }

        if (!notListed.isEmpty()) {
            parts.add("the leader does not list " + notListed);
        }

        if (!noReport.isEmpty()) {
            parts.add("the leader has no health report of " + noReport);
        }

        return parts.isEmpty() ? null : String.join(" and ", parts);
    }
}
