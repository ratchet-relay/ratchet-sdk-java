package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.admin.DeleteImpact;
import com.ratchetrelay.client.admin.Encryption;
import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.ExtensionImpact;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.SampledMessage;
import com.ratchetrelay.client.admin.TopicChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.TopicSetting;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.admin.UpdateImpact;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.CreatedButNotReadException;
import com.ratchetrelay.client.exception.ListChangedException;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.protocol.Protocol;
import com.ratchetrelay.client.internal.protocol.Sample;
import com.ratchetrelay.client.internal.protocol.TopicAlter;
import com.ratchetrelay.client.internal.protocol.TopicCreate;
import com.ratchetrelay.client.internal.protocol.TopicDrop;
import com.ratchetrelay.client.internal.protocol.TopicExt;
import com.ratchetrelay.client.internal.protocol.TopicListing;
import com.ratchetrelay.client.internal.routing.Router;
import com.ratchetrelay.client.messaging.MessageId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;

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
        Router.Reply reply =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        what,
                        FrameType.TOPIC_CREATE,
                        id ->
                                TopicCreate.encode(
                                        id,
                                        name,
                                        options.partitions(),
                                        options.segmentBytes(),
                                        options.maxMessageBytes(),
                                        retentionMs(options.retention()),
                                        encryption(options.encryption()),
                                        options.group().orElse(""),
                                        options.isNewGroup(),
                                        options.extensions()),
                        FrameType.TOPIC_CREATE_OK);
        long topicId = TopicCreate.decodeOkTopicId(reply.body());

        // Read it back from the node that made it: it has applied the create.
        for (TopicInfo t : read(reply.node(), false, name, "read topic '" + name + "'")) {
            if (t.name().equals(name)) {
                return t;
            }
        }

        throw new CreatedButNotReadException(
                name,
                topicId,
                "topic '"
                        + name
                        + "' (id "
                        + topicId
                        + ") was created on "
                        + reply.node()
                        + ", but it was gone when read back: something dropped it");
    }

    @Override
    public Optional<TopicInfo> get(String name) {
        Names.topicName("topic name", name);

        for (TopicInfo t : read(null, false, name, "read topic '" + name + "'")) {
            if (t.name().equals(name)) {
                return Optional.of(t);
            }
        }

        return Optional.empty();
    }

    @Override
    public List<TopicInfo> list() {
        return read(null, false, "", "list topics");
    }

    @Override
    public List<TopicInfo> list(String pattern) {
        Names.topicPattern(pattern);
        return read(null, false, pattern, "list topics '" + pattern + "'");
    }

    @Override
    public List<TopicInfo> list(NodeAddress node) {
        Objects.requireNonNull(node, "node");
        return read(node, true, "", "list topics on " + node);
    }

    @Override
    public List<TopicInfo> list(String pattern, NodeAddress node) {
        Names.topicPattern(pattern);
        Objects.requireNonNull(node, "node");
        return read(node, true, pattern, "list topics '" + pattern + "' on " + node);
    }

    @Override
    public DeleteImpact delete(String name) {
        return delete(name, false);
    }

    @Override
    public DeleteImpact previewDelete(String name) {
        return delete(name, true);
    }

    private DeleteImpact delete(String name, boolean dryRun) {
        Names.topicName("topic name", name);
        String what =
                dryRun ? "preview the drop of topic '" + name + "'" : "drop topic '" + name + "'";
        Router.Reply reply =
                router.call(
                        previewRoute(dryRun),
                        what,
                        FrameType.TOPIC_DROP,
                        id -> TopicDrop.encodeRequest(id, name, dryRun),
                        FrameType.TOPIC_DROP_OK);
        TopicDrop d = TopicDrop.decode(reply.body());

        if (d.dryRun() != dryRun) {
            throw protocolError(reply.node(), "answered " + what + " with dry run " + d.dryRun());
        }

        return Values.deleteImpact()
                .create(
                        d.topicId(),
                        partitions(reply.node(), d.partitions()),
                        d.messages(),
                        d.bytes(),
                        d.aclRules(),
                        d.activeConsumers(),
                        d.cursors(),
                        d.stagedTransactions(),
                        d.preparedTransactions(),
                        d.group(),
                        d.groupBytes(),
                        !d.notHosted());
    }

    @Override
    public UpdateImpact update(TopicChange change) {
        return update(change, false);
    }

    @Override
    public UpdateImpact previewUpdate(TopicChange change) {
        return update(change, true);
    }

    private UpdateImpact update(TopicChange change, boolean dryRun) {
        Objects.requireNonNull(change, "change");
        Values.TopicChangeReader c = Values.topicChange();
        String name = c.name(change);
        int mask = c.mask(change);

        if (mask == 0) {
            throw new IllegalArgumentException(
                    "the change sets nothing: set a retention, max message bytes or segment bytes");
        }

        String what =
                dryRun
                        ? "preview the change of topic '" + name + "'"
                        : "change topic '" + name + "'";
        Router.Reply reply =
                router.call(
                        previewRoute(dryRun),
                        what,
                        FrameType.TOPIC_ALTER,
                        id ->
                                TopicAlter.encodeRequest(
                                        id,
                                        name,
                                        dryRun,
                                        mask,
                                        c.expectedVersion(change),
                                        c.maxMessageBytes(change),
                                        c.segmentBytes(change),
                                        c.retentionMs(change)),
                        FrameType.TOPIC_ALTER_OK);
        TopicAlter a = TopicAlter.decode(reply.body());

        if (a.dryRun() != dryRun) {
            throw protocolError(reply.node(), "answered " + what + " with dry run " + a.dryRun());
        }

        if ((a.reductions() & ~a.changed()) != 0) {
            throw protocolError(
                    reply.node(),
                    "answered "
                            + what
                            + " with reductions "
                            + a.reductions()
                            + " that are not changes "
                            + a.changed());
        }

        return Values.updateImpact()
                .create(
                        a.topicId(),
                        a.settingsVersion(),
                        settings(a.changed()),
                        settings(a.reductions()),
                        alterRetention(reply.node(), a.oldRetentionMs()),
                        alterRetention(reply.node(), a.newRetentionMs()),
                        a.oldMaxMessageBytes(),
                        a.newMaxMessageBytes(),
                        a.oldSegmentBytes(),
                        a.newSegmentBytes(),
                        a.removedFiles(),
                        a.removedBytes(),
                        a.removedMessages(),
                        !a.notHosted());
    }

    /**
     * Where a drop or an alter goes. The cluster leader runs a real one. The leader of the topic's
     * group answers a preview, and another node redirects it there, so a preview goes to any node
     * and does not make that group leader the remembered cluster leader.
     */
    private static Router.Route previewRoute(boolean dryRun) {
        return dryRun ? Router.Route.ANY : Router.Route.CLUSTER_LEADER;
    }

    private static Set<TopicSetting> settings(int mask) {
        EnumSet<TopicSetting> out = EnumSet.noneOf(TopicSetting.class);

        if ((mask & TopicAlter.RETENTION) != 0) {
            out.add(TopicSetting.RETENTION);
        }

        if ((mask & TopicAlter.MAX_MESSAGE) != 0) {
            out.add(TopicSetting.MAX_MESSAGE_BYTES);
        }

        if ((mask & TopicAlter.SEGMENT) != 0) {
            out.add(TopicSetting.SEGMENT_BYTES);
        }

        return Collections.unmodifiableSet(out);
    }

    /** A retention of {@code TOPIC_ALTER_OK}: 0 is for ever. */
    private static Retention alterRetention(NodeAddress node, long ms) {
        if (ms < 0) {
            throw protocolError(node, "sent a retention of " + Long.toUnsignedString(ms) + " ms");
        }

        return ms == 0 ? Retention.forever() : Retention.of(Duration.ofMillis(ms));
    }

    @Override
    public ExtensionImpact changeExtensions(ExtensionChange change) {
        return changeExtensions(change, false);
    }

    @Override
    public ExtensionImpact previewExtensions(ExtensionChange change) {
        return changeExtensions(change, true);
    }

    private ExtensionImpact changeExtensions(ExtensionChange change, boolean dryRun) {
        Objects.requireNonNull(change, "change");
        Values.ExtensionChangeReader c = Values.extensionChange();
        String name = c.name(change);
        List<String> enable = c.enable(change);
        List<String> disable = c.disable(change);

        if (enable.isEmpty() && disable.isEmpty()) {
            throw new IllegalArgumentException(
                    "the change names no extension to enable or disable");
        }

        String what =
                (dryRun
                                ? "preview the extension change of topic '"
                                : "change the extensions of topic '")
                        + name
                        + "'";
        Router.Reply reply =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        what,
                        FrameType.TOPIC_EXT,
                        id ->
                                TopicExt.encodeRequest(
                                        id,
                                        name,
                                        dryRun,
                                        c.expectedVersion(change),
                                        enable,
                                        disable),
                        FrameType.TOPIC_EXT_OK);
        TopicExt e = TopicExt.decode(reply.body());

        if (e.dryRun() != dryRun) {
            throw protocolError(reply.node(), "answered " + what + " with dry run " + e.dryRun());
        }

        return Values.extensionImpact()
                .create(e.topicId(), e.extensionVersion(), e.added(), e.removed(), e.enabled());
    }

    @Override
    public Optional<SampledMessage> sample(String name) {
        return sample(name, 0, "sample topic '" + name + "'");
    }

    @Override
    public Optional<SampledMessage> sample(String name, int budgetBytes) {
        if (budgetBytes < 1) {
            throw new IllegalArgumentException("the byte budget must be 1 or more: " + budgetBytes);
        }

        return sample(name, budgetBytes, "sample topic '" + name + "'");
    }

    private Optional<SampledMessage> sample(String name, int budgetBytes, String what) {
        Names.topicName("topic name", name);
        Router.Reply reply =
                router.call(
                        Router.Route.ANY,
                        what,
                        FrameType.SAMPLE,
                        id -> Sample.encodeRequest(id, name, budgetBytes),
                        FrameType.SAMPLE_OK);
        Sample s = Sample.decode(reply.body());

        if (!s.found()) {
            return Optional.empty();
        }

        MessageId id;

        try {
            id = MessageId.fromBytes(s.id());
        } catch (IllegalArgumentException e) {
            throw protocolError(reply.node(), "sent a message with id " + e.getMessage());
        }

        if (s.commitTimeMicros() < 0) {
            throw protocolError(
                    reply.node(),
                    "sent a commit time of " + Long.toUnsignedString(s.commitTimeMicros()) + " us");
        }

        Instant commitTime =
                Instant.ofEpochSecond(
                        s.commitTimeMicros() / 1_000_000L,
                        (s.commitTimeMicros() % 1_000_000L) * 1_000L);
        return Optional.of(
                Values.sampledMessage()
                        .create(
                                s.sequence(),
                                commitTime,
                                id,
                                s.valueOmitted() ? null : s.value(),
                                s.headers(),
                                s.valueSize(),
                                s.schemaVersion()));
    }

    /**
     * Reads a list, again when it moved during a pass.
     *
     * @param pinned  the node to read from, or null for any node
     * @param only    true when {@code pinned} is an address a node advertises and no other node may
     *                answer in its place; false when it is an address that was dialed
     * @param pattern the pattern, empty for every topic
     */
    private List<TopicInfo> read(NodeAddress pinned, boolean only, String pattern, String what) {
        for (int attempt = 0; attempt < LIST_ATTEMPTS; attempt++) {
            List<TopicInfo> topics = pass(pinned, only, pattern, what);

            if (topics != null) {
                return topics;
            }
        }

        throw new ListChangedException(
                "gave up after "
                        + LIST_ATTEMPTS
                        + " attempts to "
                        + what
                        + ": topics came or went during each one");
    }

    /** One pass, all from one node. Null when the list moved under it. */
    private List<TopicInfo> pass(NodeAddress pinned, boolean only, String pattern, String what) {
        Router.Reply first = ask(pinned, only, what, 0, pattern);
        // A node asked by the address it advertises is asked by it again: the router maps it.
        NodeAddress node = only ? pinned : first.node();
        TopicListing r = TopicListing.decode(first.body());
        long total = r.total();
        List<TopicInfo> out = new ArrayList<>((int) Math.min(total, 1024));
        long lastId = 0;

        for (long i = 0; i < total; i++) {
            if (i > 0) {
                long index = i;
                r = TopicListing.decode(ask(node, only, what, index, pattern).body());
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

    /** One {@code TOPIC_LIST}: to any node for no node, else to that node, alone when {@code only}. */
    private Router.Reply ask(
            NodeAddress node, boolean only, String what, long index, String pattern) {
        IntFunction<byte[]> body = id -> TopicListing.encodeRequest(id, index, pattern);

        if (node == null) {
            return router.call(
                    Router.Route.ANY, what, FrameType.TOPIC_LIST, body, FrameType.TOPIC_INFO);
        }

        if (only) {
            return router.callNodeOnly(
                    node, what, FrameType.TOPIC_LIST, body, FrameType.TOPIC_INFO);
        }

        return router.callNode(node, what, FrameType.TOPIC_LIST, body, FrameType.TOPIC_INFO);
    }

    private static TopicInfo info(NodeAddress node, TopicListing r) {
        if (r.retentionMs() < 0) {
            throw protocolError(
                    node,
                    "sent topic '"
                            + r.name()
                            + "' with a retention of "
                            + Long.toUnsignedString(r.retentionMs())
                            + " ms");
        }

        Retention retention =
                r.retentionMs() == Protocol.INFO_RETENTION_FOREVER
                        ? Retention.forever()
                        : Retention.of(Duration.ofMillis(r.retentionMs()));
        return Values.topicInfo()
                .create(
                        r.name(),
                        r.topicId(),
                        partitions(node, r.partitions()),
                        r.maxMessageBytes(),
                        r.segmentBytes(),
                        retention,
                        r.messages(),
                        r.encrypted(),
                        r.settingsVersion(),
                        r.extensionVersion(),
                        r.group(),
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
        return new ConnectionException(
                "protocol error: " + node + " " + what,
                null,
                ConnectionException.Failure.PROTOCOL,
                null,
                node);
    }
}
