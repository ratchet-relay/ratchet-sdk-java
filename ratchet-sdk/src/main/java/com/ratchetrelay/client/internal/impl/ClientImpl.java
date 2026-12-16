package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.ConnectionListener;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.cluster.Cluster;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.SubscribeFrame;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.routing.Router;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.client.messaging.TransactionId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLContext;

/**
 * The {@link RatchetClient} behind the builder: publishes with no reply, sessions, subscriptions,
 * decisions of prepared transactions, the server limits, admin and cluster calls, and close.
 */
public final class ClientImpl implements RatchetClient {

    private final Router router;
    private final ServerLimits limits;
    private final Admin admin;
    private final Cluster cluster;

    /** Open subscriptions, closed with the client. */
    private final Set<SubscriptionImpl> subscriptions = ConcurrentHashMap.newKeySet();

    private ClientImpl(Router router) {
        this.router = router;
        this.limits = Values.serverLimits(router.firstHello());
        this.admin = new AdminImpl(router);
        this.cluster = new ClusterImpl(router);
    }

    /**
     * Connects to the first node of the list that answers.
     *
     * @return the client
     */
    public static ClientImpl connect(
            List<NodeAddress> nodes,
            SSLContext context,
            ServerIdentity identity,
            AddressResolver addressResolver,
            ConnectionListener connectionListener,
            Duration connectTimeout,
            Duration requestTimeout,
            int maxRedirects) {
        return new ClientImpl(
                Router.connect(
                        nodes,
                        context,
                        identity,
                        addressResolver,
                        connectionListener,
                        connectTimeout,
                        requestTimeout,
                        maxRedirects));
    }

    @Override
    public void send(String topic, OutgoingMessage message) {
        Names.topicName("topic name", topic);
        Objects.requireNonNull(message, "message");
        SessionImpl.checkSize(
                message, PublishFrame.messageBytes(topic.length(), message.value().length), limits);
        List<OutgoingMessage> one = Collections.singletonList(message);
        router.sendNoReply(
                topic,
                "send " + message.id() + " to topic '" + topic + "'",
                id ->
                        PublishFrame.encode(
                                id, PublishFrame.MODE_ALONE, PublishFrame.ACK_NONE, topic, one),
                message.value().length);
    }

    @Override
    public Session openSession() {
        if (router.isClosed()) {
            throw new IllegalStateException("the client is closed");
        }

        return new SessionImpl(router, limits);
    }

    @Override
    public Subscription subscribe(String topic, String name) {
        return subscribe(topic, name, SubscribeOptions.defaults());
    }

    @Override
    public Subscription subscribe(String topic, String name, SubscribeOptions options) {
        Names.topicName("topic name", topic);
        Names.topicName("subscription name", name);

        if (name.length() > SubscribeFrame.NAME_MAX) {
            throw new IllegalArgumentException(
                    "subscription name must have at most "
                            + SubscribeFrame.NAME_MAX
                            + " characters: '"
                            + name
                            + "'");
        }

        Objects.requireNonNull(options, "options");

        if (router.isClosed()) {
            throw new IllegalStateException("the client is closed");
        }

        SubscriptionImpl s =
                SubscriptionImpl.open(router, topic, name, options, subscriptions::remove);
        subscriptions.add(s);

        if (s.isDone()) {
            // Closed or ended before it was added: onDone came first.
            subscriptions.remove(s);
        }

        return s;
    }

    @Override
    public void commitPrepared(TransactionId id) {
        decide(id, true);
    }

    @Override
    public void rollbackPrepared(TransactionId id) {
        decide(id, false);
    }

    /** Goes to any node: the id names the data group, and its leader answers through redirects. */
    private void decide(TransactionId id, boolean commit) {
        Objects.requireNonNull(id, "id");
        byte[] wire = Values.transactionId().toWire(id);
        Router.Reply reply =
                router.call(
                        Router.Route.ANY,
                        (commit ? "commit" : "roll back") + " prepared transaction " + id,
                        commit ? FrameType.COMMIT : FrameType.ROLLBACK,
                        rid -> TxnFrames.encodeRef(rid, wire),
                        commit ? FrameType.COMMIT_OK : FrameType.ROLLBACK_OK);

        if (commit) {
            TxnFrames.decodeCommitOk(reply.body());
        } else {
            TxnFrames.decodeRollbackOk(reply.body());
        }
    }

    @Override
    public ServerLimits serverLimits() {
        return limits;
    }

    @Override
    public Admin admin() {
        return admin;
    }

    @Override
    public Cluster cluster() {
        return cluster;
    }

    @Override
    public void close() {
        for (SubscriptionImpl s : new ArrayList<>(subscriptions)) {
            s.close();
        }

        router.close();
    }
}
