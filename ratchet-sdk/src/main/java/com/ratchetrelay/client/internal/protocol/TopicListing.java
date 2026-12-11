package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code TOPIC_LIST}: request id (4), topic index (4), pattern length (2), reserved (2), pattern.
 * And its reply {@code TOPIC_INFO}: request id (4), filtered topic count (4), topic index (4), topic
 * id (4), partitions (4), max message bytes (4), segment bytes (8), retention ms (8, 0 keeps for
 * ever), messages (8), encrypted (1), extension count (1), name length (2), settings version (4),
 * extension version (4), group name length (2), name, group name, then the extension names as length
 * (1) and bytes. An index past the end has topic id 0 and no group name. Unsigned 32-bit fields are
 * kept as {@code long}.
 */
public final class TopicListing {

    private static final int LIST_FIXED = 12;
    private static final int INFO_FIXED = 62;

    private final int requestId;
    private final long total;
    private final long index;
    private final long topicId;
    private final long partitions;
    private final long maxMessageBytes;
    private final long segmentBytes;
    private final long retentionMs;
    private final long messages;
    private final boolean encrypted;
    private final long settingsVersion;
    private final long extensionVersion;
    private final String name;
    private final String group;
    private final List<String> extensions;

    /**
     * Makes a {@code TOPIC_INFO}. Tests use it to play a server.
     */
    public TopicListing(
            int requestId,
            long total,
            long index,
            long topicId,
            long partitions,
            long maxMessageBytes,
            long segmentBytes,
            long retentionMs,
            long messages,
            boolean encrypted,
            long settingsVersion,
            long extensionVersion,
            String name,
            String group,
            List<String> extensions) {
        this.requestId = requestId;
        this.total = total;
        this.index = index;
        this.topicId = topicId;
        this.partitions = partitions;
        this.maxMessageBytes = maxMessageBytes;
        this.segmentBytes = segmentBytes;
        this.retentionMs = retentionMs;
        this.messages = messages;
        this.encrypted = encrypted;
        this.settingsVersion = settingsVersion;
        this.extensionVersion = extensionVersion;
        this.name = name;
        this.group = group;
        this.extensions = Collections.unmodifiableList(new ArrayList<>(extensions));
    }

    /**
     * Encodes a {@code TOPIC_LIST}.
     *
     * @param requestId the request id
     * @param index     the index in the filtered list
     * @param pattern   a pattern that passed {@link Names#topicPattern(String)}, or empty for every topic
     * @return the body
     */
    public static byte[] encodeRequest(int requestId, long index, String pattern) {
        byte[] p = Names.bytes(pattern);
        byte[] out = new byte[LIST_FIXED + p.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) index);
        LittleEndian.putShort(out, 8, p.length);
        System.arraycopy(p, 0, out, LIST_FIXED, p.length);
        return out;
    }

    /**
     * Reads the index of a {@code TOPIC_LIST} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the index in the filtered list, unsigned
     */
    public static long decodeRequestIndex(byte[] body) {
        return LittleEndian.getUnsignedInt(body, 4);
    }

    /**
     * Reads the pattern of a {@code TOPIC_LIST} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the pattern, empty for every topic
     */
    public static String decodeRequestPattern(byte[] body) {
        return Names.text(body, LIST_FIXED, LittleEndian.getShort(body, 8));
    }

    /**
     * Decodes a {@code TOPIC_INFO}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static TopicListing decode(byte[] body) {
        if (body.length < INFO_FIXED || (body[48] & 0xFF) > 1) {
            throw FrameCodec.corrupt("TOPIC_INFO of " + body.length + " bytes");
        }

        int nameLength = LittleEndian.getShort(body, 50);
        int groupLength = LittleEndian.getShort(body, 60);

        if (nameLength > Protocol.TOPIC_NAME_MAX
                || groupLength > Protocol.TOPIC_NAME_MAX
                || body.length < INFO_FIXED + nameLength + groupLength) {
            throw FrameCodec.corrupt(
                    "TOPIC_INFO with a name of "
                            + nameLength
                            + " bytes and a group name of "
                            + groupLength
                            + " bytes");
        }

        int at = INFO_FIXED + nameLength + groupLength;
        List<String> extensions = ExtensionNames.decode(body, at, body[49] & 0xFF, "TOPIC_INFO");
        at += ExtensionNames.size(extensions);

        if (at != body.length) {
            throw FrameCodec.corrupt(
                    "TOPIC_INFO with " + (body.length - at) + " bytes after its extensions");
        }

        return new TopicListing(
                LittleEndian.getInt(body, 0),
                LittleEndian.getUnsignedInt(body, 4),
                LittleEndian.getUnsignedInt(body, 8),
                LittleEndian.getUnsignedInt(body, 12),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getLong(body, 24),
                LittleEndian.getLong(body, 32),
                LittleEndian.getLong(body, 40),
                body[48] == 1,
                LittleEndian.getUnsignedInt(body, 52),
                LittleEndian.getUnsignedInt(body, 56),
                Names.text(body, INFO_FIXED, nameLength),
                Names.text(body, INFO_FIXED + nameLength, groupLength),
                extensions);
    }

    /**
     * Encodes the {@code TOPIC_INFO}. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] n = Names.bytes(name);
        byte[] g = Names.bytes(group);
        byte[] out = new byte[INFO_FIXED + n.length + g.length + ExtensionNames.size(extensions)];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) total);
        LittleEndian.putInt(out, 8, (int) index);
        LittleEndian.putInt(out, 12, (int) topicId);
        LittleEndian.putInt(out, 16, (int) partitions);
        LittleEndian.putInt(out, 20, (int) maxMessageBytes);
        LittleEndian.putLong(out, 24, segmentBytes);
        LittleEndian.putLong(out, 32, retentionMs);
        LittleEndian.putLong(out, 40, messages);
        out[48] = (byte) (encrypted ? 1 : 0);
        out[49] = (byte) extensions.size();
        LittleEndian.putShort(out, 50, n.length);
        LittleEndian.putInt(out, 52, (int) settingsVersion);
        LittleEndian.putInt(out, 56, (int) extensionVersion);
        LittleEndian.putShort(out, 60, g.length);
        System.arraycopy(n, 0, out, INFO_FIXED, n.length);
        System.arraycopy(g, 0, out, INFO_FIXED + n.length, g.length);
        ExtensionNames.encode(extensions, out, INFO_FIXED + n.length + g.length);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** The count of the filtered list when this reply was made. */
    public long total() {
        return total;
    }

    public long index() {
        return index;
    }

    /** The topic id; 0 for an index past the end. */
    public long topicId() {
        return topicId;
    }

    public long partitions() {
        return partitions;
    }

    public long maxMessageBytes() {
        return maxMessageBytes;
    }

    public long segmentBytes() {
        return segmentBytes;
    }

    /** The retention in milliseconds; {@link Protocol#INFO_RETENTION_FOREVER} keeps for ever. */
    public long retentionMs() {
        return retentionMs;
    }

    public long messages() {
        return messages;
    }

    public boolean encrypted() {
        return encrypted;
    }

    public long settingsVersion() {
        return settingsVersion;
    }

    public long extensionVersion() {
        return extensionVersion;
    }

    public String name() {
        return name;
    }

    /** The name of the topic's data group; empty past the end, or when the node has no name for it. */
    public String group() {
        return group;
    }

    /** The enabled extensions, unmodifiable. */
    public List<String> extensions() {
        return extensions;
    }
}
