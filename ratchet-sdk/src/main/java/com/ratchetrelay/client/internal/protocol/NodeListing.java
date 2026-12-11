package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code NODE_LIST}: request id (4). And its reply {@code NODE_LIST_OK}: request id (4), node count
 * (4, at most {@link #NODES_MAX}), the cluster settings block ({@link SettingsBlock}), then one
 * {@link NodeRow} per member, whose leader bit marks the leader of the cluster group. From
 * {@code src/net/client_health_frame.c}. Unsigned 32-bit fields are kept as {@code long}.
 */
public final class NodeListing {

    private static final int LIST_BYTES = 4;
    private static final int OK_FIXED = 8;

    /** The most rows: the largest group. */
    public static final int NODES_MAX = 16;

    private final int requestId;
    private final SettingsBlock settings;
    private final List<NodeRow> nodes;

    /**
     * Makes a {@code NODE_LIST_OK}. Tests use it to play a server.
     */
    public NodeListing(int requestId, SettingsBlock settings, List<NodeRow> nodes) {
        this.requestId = requestId;
        this.settings = settings;
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
    }

    /**
     * Encodes a {@code NODE_LIST}.
     *
     * @param requestId the request id
     * @return the body
     */
    public static byte[] encodeRequest(int requestId) {
        byte[] out = new byte[LIST_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        return out;
    }

    /**
     * Decodes a {@code NODE_LIST_OK} with the rules of the C decoder.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static NodeListing decode(byte[] body) {
        if (body.length < OK_FIXED + SettingsBlock.BYTES) {
            throw FrameCodec.corrupt("NODE_LIST_OK of " + body.length + " bytes");
        }

        long count = LittleEndian.getUnsignedInt(body, 4);

        if (count > NODES_MAX) {
            throw FrameCodec.corrupt("NODE_LIST_OK with " + count + " nodes");
        }

        SettingsBlock settings = SettingsBlock.decode(body, OK_FIXED, "NODE_LIST_OK");
        int at = OK_FIXED + SettingsBlock.BYTES;
        List<NodeRow> nodes = new ArrayList<>((int) count);

        for (int i = 0; i < count; i++) {
            NodeRow row = NodeRow.decode(body, at, NodeRow.NODE_LIST_FLAGS, "NODE_LIST_OK");
            nodes.add(row);
            at += row.size();
        }

        if (at != body.length) {
            throw FrameCodec.corrupt(
                    "NODE_LIST_OK with " + (body.length - at) + " bytes after its nodes");
        }

        return new NodeListing(LittleEndian.getInt(body, 0), settings, nodes);
    }

    /**
     * Encodes the {@code NODE_LIST_OK}. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        int size = OK_FIXED + SettingsBlock.BYTES;

        for (NodeRow r : nodes) {
            size += r.size();
        }

        byte[] out = new byte[size];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, nodes.size());
        settings.encode(out, OK_FIXED);
        int at = OK_FIXED + SettingsBlock.BYTES;

        for (NodeRow r : nodes) {
            at += r.encode(out, at);
        }

        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** The cluster settings in use on the answering node. */
    public SettingsBlock settings() {
        return settings;
    }

    /** The member rows, in server order, unmodifiable. */
    public List<NodeRow> nodes() {
        return nodes;
    }
}
