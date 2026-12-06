package com.ratchetrelay.client.internal.protocol;

import java.util.List;

/**
 * {@code TOPIC_CREATE}: request id (4), partitions (4), segment bytes (8), max message bytes (8),
 * retention ms (8), encryption (1), name length (1), extension count (1), flags (1: FORCE, NEW_GROUP),
 * group length (1), reserved (3), name, group, then each extension name as length (1) and bytes.
 * And {@code TOPIC_CREATE_OK}: request id (4), topic id (4), log index (8).
 */
public final class TopicCreate {

    private static final int FIXED = 40;
    private static final int OK_BYTES = 16;
    private static final int FLAG_NEW_GROUP = 4;

    private TopicCreate() {}

    /**
     * Encodes a request. The names must have passed {@link Names}. A zero partitions, segment or max
     * message takes the server default; so does a retention of
     * {@link Protocol#CREATE_RETENTION_DEFAULT}.
     *
     * @param requestId       the request id
     * @param name            the topic name
     * @param partitions      the partitions, 0 for the default
     * @param segmentBytes    the segment size, 0 for the default
     * @param maxMessageBytes the largest message, 0 for the default
     * @param retentionMs     the retention: a time, or one of the {@code CREATE_RETENTION_*} values
     * @param encryption      an {@code ENC_*} value
     * @param group           the data group to join or make, empty for the default group
     * @param newGroup        whether to make the group
     * @param extensions      the extensions to enable, at most {@link Protocol#EXTS_MAX}
     * @return the body
     */
    public static byte[] encode(
            int requestId,
            String name,
            int partitions,
            long segmentBytes,
            long maxMessageBytes,
            long retentionMs,
            int encryption,
            String group,
            boolean newGroup,
            List<String> extensions) {
        if (newGroup && group.isEmpty()) {
            throw new IllegalArgumentException("a new group needs a name");
        }

        byte[] n = Names.bytes(name);
        byte[] g = Names.bytes(group);
        byte[] out = new byte[FIXED + n.length + g.length + ExtensionNames.size(extensions)];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, partitions);
        LittleEndian.putLong(out, 8, segmentBytes);
        LittleEndian.putLong(out, 16, maxMessageBytes);
        LittleEndian.putLong(out, 24, retentionMs);
        out[32] = (byte) encryption;
        out[33] = (byte) n.length;
        out[34] = (byte) extensions.size();
        out[35] = (byte) (newGroup ? FLAG_NEW_GROUP : 0);
        out[36] = (byte) g.length;
        int at = FIXED;
        System.arraycopy(n, 0, out, at, n.length);
        at += n.length;
        System.arraycopy(g, 0, out, at, g.length);
        ExtensionNames.encode(extensions, out, at + g.length);
        return out;
    }

    /**
     * The topic id of a {@code TOPIC_CREATE_OK}.
     *
     * @param body the body
     * @return the topic id, unsigned
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length
     */
    public static long decodeOkTopicId(byte[] body) {
        if (body.length != OK_BYTES) {
            throw FrameCodec.corrupt("TOPIC_CREATE_OK of " + body.length + " bytes");
        }

        return LittleEndian.getUnsignedInt(body, 4);
    }

    /**
     * Encodes a {@code TOPIC_CREATE_OK}. Tests use it to play a server.
     *
     * @param requestId the request id
     * @param topicId   the topic id
     * @param logIndex  the log index
     * @return the body
     */
    public static byte[] encodeOk(int requestId, long topicId, long logIndex) {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) topicId);
        LittleEndian.putLong(out, 8, logIndex);
        return out;
    }
}
