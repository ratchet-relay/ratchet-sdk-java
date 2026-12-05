package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.PublishFrame;
import com.ratchetrelay.client.internal.protocol.TxnFrames;
import com.ratchetrelay.client.internal.routing.Router;
import com.ratchetrelay.client.messaging.Message;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.TransactionId;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import javax.net.ssl.SSLContext;

/**
 * The {@link RatchetClient} behind the builder: publishes with no reply, sessions, decisions of
 * prepared transactions, the server limits, admin calls, and close.
 */
public final class ClientImpl implements RatchetClient {

    private final Router router;
    private final ServerLimits limits;
    private final Admin admin;

    private ClientImpl(Router router) {
        this.router = router;
        this.limits = Values.serverLimits(router.firstHello());
        this.admin = new AdminImpl(router);
    }

    /**
     * Connects to the first node of the list that answers.
     *
     * @return the client
     */
    public static ClientImpl connect(List<NodeAddress> nodes, SSLContext context, ServerIdentity identity,
                                     AddressResolver addressResolver, Duration connectTimeout,
                                     Duration requestTimeout, int maxRedirects) {
        return new ClientImpl(Router.connect(nodes, context, identity, addressResolver, connectTimeout,
            requestTimeout, maxRedirects));
    }

    @Override
    public void send(String topic, Message message) {
        Names.topicName("topic name", topic);
        Objects.requireNonNull(message, "message");
        SessionImpl.checkSize(message, PublishFrame.messageBytes(topic.length(), message.value().length), limits);
        List<Message> one = Collections.singletonList(message);
        router.sendNoReply(topic, "send " + message.id() + " to topic '" + topic + "'",
            id -> PublishFrame.encode(id, PublishFrame.MODE_ALONE, PublishFrame.ACK_NONE, topic, one),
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
        Router.Reply reply = router.call(Router.Route.ANY,
            (commit ? "commit" : "roll back") + " prepared transaction " + id,
            commit ? FrameType.COMMIT : FrameType.ROLLBACK, rid -> TxnFrames.encodeRef(rid, wire),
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
    public void close() {
        router.close();
    }
}
