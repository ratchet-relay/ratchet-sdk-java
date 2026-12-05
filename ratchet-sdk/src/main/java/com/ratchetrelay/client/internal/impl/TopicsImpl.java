package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.admin.DropImpact;
import com.ratchetrelay.client.admin.Encryption;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.CreatedButNotReadException;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.TopicCreate;
import com.ratchetrelay.client.internal.protocol.TopicDrop;
import com.ratchetrelay.client.internal.protocol.TopicListing;
import com.ratchetrelay.client.internal.routing.Router;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link Topics} over the topic frames. A list is read one topic per request, all from one node; a
 * pass whose count or order moves under it starts again, at most {@link #LIST_ATTEMPTS} times (as
 * {@code rrc_topic_list} does), then {@link ListChangedException}.
 */
final class TopicsImpl implements Topics {

    /** Passes of a list before it gives up. */
    static final int LIST_ATTEMPTS = 5;

    private final Router router;

    TopicsImpl(Router router) {
        this.router = router;
    }

    @Override
    public TopicInfo create(String name, TopicOptions options) {
        Names.topicName("topic name", name);
        Objects.requireNonNull(options, "options");
        String what = "create topic '" + name + "'";
        Router.Reply reply = router.call(Router.Route.CLUSTER_LEADER, what, FrameType.TOPIC_CREATE,
            id -> TopicCreate.encode(id, name, options.partitions(), options.segmentBytes(), options.maxMessageBytes(),
                retentionMs(options.retention()), encryption(options.encryption()), options.group().orElse(""),
                options.createsGroup(), options.extensions()),
            FrameType.TOPIC_CREATE_OK);
        long topicId = TopicCreate.decodeOkTopicId(reply.body());
        // Read it back from the node that made it: it has applied the create.
        for (TopicInfo t : read(reply.node(), name, "read topic '" + name + "'")) {
            if (t.name().equals(name)) {
                return t;
            }
        }
        throw new CreatedButNotReadException(name, topicId, "topic '" + name + "' (id " + topicId
            + ") was created on " + reply.node() + ", but it was gone when read back: something dropped it");
    }

    @Override
    public Optional<TopicInfo> get(String name) {
        Names.topicName("topic name", name);
        for (TopicInfo t : read(null, name, "read topic '" + name + "'")) {
            if (t.name().equals(name)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    @Override
    public List<TopicInfo> list() {
        return read(null, "", "list topics");
    }

    @Override
    public List<TopicInfo> list(String pattern) {
        Names.topicPattern(pattern);
        return read(null, pattern, "list topics '" + pattern + "'");
    }

    @Override
    public DropImpact drop(String name) {
        return drop(name, false);
    }

    @Override
    public DropImpact previewDrop(String name) {
        return drop(name, true);
    }

    private DropImpact drop(String name, boolean dryRun) {
        Names.topicName("topic name", name);
        String what = dryRun ? "preview the drop of topic '" + name + "'" : "drop topic '" + name + "'";
        Router.Reply reply = router.call(Router.Route.CLUSTER_LEADER, what, FrameType.TOPIC_DROP,
            id -> TopicDrop.encodeRequest(id, name, dryRun), FrameType.TOPIC_DROP_OK);
        TopicDrop d = TopicDrop.decode(reply.body());
        if (d.dryRun() != dryRun) {
            throw protocolError(reply.node(), "answered " + what + " with dry run " + d.dryRun());
        }
        return Values.dropImpact().create(d.topicId(), partitions(reply.node(), d.partitions()), d.messages(), d.bytes(),
            d.aclRules(), d.activeConsumers(), d.cursors(), d.stagedTransactions(), d.preparedTransactions(), d.group(),
            d.groupBytes());
    }

    /**
     * Reads a list, again when it moved during a pass.
     *
     * @param pinned  the node to read from, or null for any node
     * @param pattern the pattern, empty for every topic
     */
    private List<TopicInfo> read(NodeAddress pinned, String pattern, String what) {
        for (int attempt = 0; attempt < LIST_ATTEMPTS; attempt++) {
            List<TopicInfo> topics = pass(pinned, pattern, what);
            if (topics != null) {
                return topics;
            }
        }
        throw new ListChangedException("gave up after " + LIST_ATTEMPTS + " attempts to " + what
            + ": topics came or went during each one");
    }

    /** One pass, all from one node. Null when the list moved under it. */
    private List<TopicInfo> pass(NodeAddress pinned, String pattern, String what) {
        Router.Reply first = pinned == null
            ? router.call(Router.Route.ANY, what, FrameType.TOPIC_LIST,
                id -> TopicListing.encodeRequest(id, 0, pattern), FrameType.TOPIC_INFO)
            : router.callNode(pinned, what, FrameType.TOPIC_LIST,
                id -> TopicListing.encodeRequest(id, 0, pattern), FrameType.TOPIC_INFO);
        NodeAddress node = first.node();
        TopicListing r = TopicListing.decode(first.body());
        long total = r.total();
        List<TopicInfo> out = new ArrayList<>((int) Math.min(total, 1024));
        long lastId = 0;
        for (long i = 0; i < total; i++) {
            if (i > 0) {
                long index = i;
                r = TopicListing.decode(router.callNode(node, what, FrameType.TOPIC_LIST,
                    id -> TopicListing.encodeRequest(id, index, pattern), FrameType.TOPIC_INFO).body());
            }
            if (r.total() != total || r.topicId() == 0 || r.topicId() <= lastId) {
                // A topic came or went: the indexes moved.
                return null;
            }
            if (r.index() != i) {
                throw protocolError(node, "answered topic index " + i + " with index " + r.index());
            }
            lastId = r.topicId();
            out.add(info(node, r));
        }
        return Collections.unmodifiableList(out);
    }

    private static TopicInfo info(NodeAddress node, TopicListing r) {
        if (r.retentionMs() < 0) {
            throw protocolError(node, "sent topic '" + r.name() + "' with a retention of "
                + Long.toUnsignedString(r.retentionMs()) + " ms");
        }
        Retention retention = r.retentionMs() == Protocol.INFO_RETENTION_FOREVER
            ? Retention.forever() : Retention.of(Duration.ofMillis(r.retentionMs()));
        return Values.topicInfo().create(r.name(), r.topicId(), partitions(node, r.partitions()), r.maxMessageBytes(),
            r.segmentBytes(), retention, r.messages(), r.encrypted(), r.settingsVersion(), r.extensionVersion(),
            r.extensions());
    }

    private static int partitions(NodeAddress node, long partitions) {
        if (partitions > Integer.MAX_VALUE) {
            throw protocolError(node, "sent " + partitions + " partitions");
        }
        return (int) partitions;
    }

    static long retentionMs(Retention retention) {
        if (retention.isServerDefault()) {
            return Protocol.CREATE_RETENTION_DEFAULT;
        }
        if (retention.isForever()) {
            return Protocol.CREATE_RETENTION_FOREVER;
        }
        return retention.duration().orElseThrow(IllegalStateException::new).toMillis();
    }

    static int encryption(Encryption e) {
        switch (e) {
            case ON:
                return Protocol.ENC_ON;
            case OFF:
                return Protocol.ENC_OFF;
            default:
                return Protocol.ENC_DEFAULT;
        }
    }

    static ConnectionException protocolError(NodeAddress node, String what) {
        return new ConnectionException("protocol error: " + node + " " + what);
    }
}
