package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.admin.ExtensionReply;
import com.ratchetrelay.client.admin.Extensions;
import com.ratchetrelay.client.extension.protobuf.ProtobufSchemas;
import com.ratchetrelay.client.internal.protocol.ExtCommand;
import com.ratchetrelay.client.internal.protocol.FrameType;
import com.ratchetrelay.client.internal.protocol.Names;
import com.ratchetrelay.client.internal.routing.Router;
import java.util.Objects;

/**
 * {@link Extensions} over {@code EXT_COMMAND}, which goes to the leader of the cluster group.
 */
final class ExtensionsImpl implements Extensions {

    private final Router router;
    private final ProtobufSchemas protobuf;

    ExtensionsImpl(Router router) {
        this.router = router;
        this.protobuf = new ProtobufSchemasImpl(this);
    }

    @Override
    public ExtensionReply call(String extension, String op, String topic, byte[] body) {
        Names.topicName("topic name", topic);
        return command(extension, op, topic, body);
    }

    @Override
    public ExtensionReply callGlobal(String extension, String op, byte[] body) {
        return command(extension, op, "", body);
    }

    @Override
    public ProtobufSchemas protobuf() {
        return protobuf;
    }

    /** One op; {@code topic} empty for a global op. */
    ExtensionReply command(String extension, String op, String topic, byte[] body) {
        Names.extensionName(extension);
        ExtCommand.opName(op);
        Objects.requireNonNull(body, "body");

        if (body.length > ExtCommand.BODY_MAX) {
            throw new IllegalArgumentException(
                    "an extension request takes at most "
                            + ExtCommand.BODY_MAX
                            + " bytes, not "
                            + body.length);
        }

        String what = extension + " " + op + (topic.isEmpty() ? "" : " on topic '" + topic + "'");
        Router.Reply reply =
                router.call(
                        Router.Route.CLUSTER_LEADER,
                        what,
                        FrameType.EXT_COMMAND,
                        id -> ExtCommand.encodeRequest(id, extension, op, topic, body),
                        FrameType.EXT_COMMAND_OK);
        ExtCommand c = ExtCommand.decode(reply.body());
        return Values.extensionReply().create(c.code(), c.text(), c.reply());
    }
}
