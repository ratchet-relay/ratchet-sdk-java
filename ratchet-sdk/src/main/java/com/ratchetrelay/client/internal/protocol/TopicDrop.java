package com.ratchetrelay.client.internal.protocol;

/**
 * {@code TOPIC_DROP}: request id (4), flags (2, bit 0 DRY_RUN), name length (2), name. And its reply
 * {@code TOPIC_DROP_OK}: request id (4), flags (2), reserved (2), log index (8), topic id (4),
 * partitions (4), messages (8), bytes (8), ACL rules (4), active consumers (4), cursors (4), staged
 * transactions (4), prepared transactions (4), group bytes (8), group name length (2), group name.
 * Reply flags: bit 0 DRY_RUN, bit 1 NOT_HOSTED (the serving node does not run the topic's group, so
 * the counts are 0, not measured); the C decoder refuses any other bit, and so does this one.
 * Unsigned 32-bit fields are kept as {@code long}.
 */
public final class TopicDrop {

    private static final int FIXED = 8;
    private static final int OK_FIXED = 70;
    private static final int DRY_RUN = 1;
    private static final int NOT_HOSTED = 2;

    private final int requestId;
    private final boolean dryRun;
    private final boolean notHosted;
    private final long logIndex;
    private final long topicId;
    private final long partitions;
    private final long messages;
    private final long bytes;
    private final long aclRules;
    private final long activeConsumers;
    private final long cursors;
    private final long stagedTransactions;
    private final long preparedTransactions;
    private final long groupBytes;
    private final String group;

    /**
     * Makes a {@code TOPIC_DROP_OK}. Tests use it to play a server.
     */
    public TopicDrop(
            int requestId,
            boolean dryRun,
            boolean notHosted,
            long logIndex,
            long topicId,
            long partitions,
            long messages,
            long bytes,
            long aclRules,
            long activeConsumers,
            long cursors,
            long stagedTransactions,
            long preparedTransactions,
            long groupBytes,
            String group) {
        this.requestId = requestId;
        this.dryRun = dryRun;
        this.notHosted = notHosted;
        this.logIndex = logIndex;
        this.topicId = topicId;
        this.partitions = partitions;
        this.messages = messages;
        this.bytes = bytes;
        this.aclRules = aclRules;
        this.activeConsumers = activeConsumers;
        this.cursors = cursors;
        this.stagedTransactions = stagedTransactions;
        this.preparedTransactions = preparedTransactions;
        this.groupBytes = groupBytes;
        this.group = group;
    }

    /**
     * Encodes a {@code TOPIC_DROP}.
     *
     * @param requestId the request id
     * @param name      a name that passed {@link Names#topicName(String, String)}
     * @param dryRun    whether to only report what a drop would remove
     * @return the body
     */
    public static byte[] encodeRequest(int requestId, String name, boolean dryRun) {
        byte[] n = Names.bytes(name);
        byte[] out = new byte[FIXED + n.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, dryRun ? DRY_RUN : 0);
        LittleEndian.putShort(out, 6, n.length);
        System.arraycopy(n, 0, out, FIXED, n.length);
        return out;
    }

    /**
     * Decodes a {@code TOPIC_DROP_OK}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static TopicDrop decode(byte[] body) {
        if (body.length < OK_FIXED) {
            throw FrameCodec.corrupt("TOPIC_DROP_OK of " + body.length + " bytes");
        }

        int flags = LittleEndian.getShort(body, 4);
        int groupLength = LittleEndian.getShort(body, 68);
        long groupBytes = LittleEndian.getLong(body, 60);

        if ((flags & ~(DRY_RUN | NOT_HOSTED)) != 0 || LittleEndian.getShort(body, 6) != 0) {
            throw FrameCodec.corrupt(
                    "TOPIC_DROP_OK with flags " + flags + " or reserved bytes set");
        }

        if (groupLength > Protocol.TOPIC_NAME_MAX
                || body.length != OK_FIXED + groupLength
                || (groupLength == 0 && groupBytes != 0)) {
            throw FrameCodec.corrupt(
                    "TOPIC_DROP_OK of " + body.length + " bytes with a group of " + groupLength);
        }

        String group = Names.text(body, OK_FIXED, groupLength);

        if (groupLength > 0) {
            try {
                Names.topicName("group name", group);
            } catch (IllegalArgumentException e) {
                throw FrameCodec.corrupt("TOPIC_DROP_OK: " + e.getMessage());
            }
        }

        return new TopicDrop(
                LittleEndian.getInt(body, 0),
                (flags & DRY_RUN) != 0,
                (flags & NOT_HOSTED) != 0,
                LittleEndian.getLong(body, 8),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getLong(body, 24),
                LittleEndian.getLong(body, 32),
                LittleEndian.getUnsignedInt(body, 40),
                LittleEndian.getUnsignedInt(body, 44),
                LittleEndian.getUnsignedInt(body, 48),
                LittleEndian.getUnsignedInt(body, 52),
                LittleEndian.getUnsignedInt(body, 56),
                groupBytes,
                group);
    }

    /**
     * Encodes the {@code TOPIC_DROP_OK}. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] g = Names.bytes(group);
        byte[] out = new byte[OK_FIXED + g.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, (dryRun ? DRY_RUN : 0) | (notHosted ? NOT_HOSTED : 0));
        LittleEndian.putLong(out, 8, logIndex);
        LittleEndian.putInt(out, 16, (int) topicId);
        LittleEndian.putInt(out, 20, (int) partitions);
        LittleEndian.putLong(out, 24, messages);
        LittleEndian.putLong(out, 32, bytes);
        LittleEndian.putInt(out, 40, (int) aclRules);
        LittleEndian.putInt(out, 44, (int) activeConsumers);
        LittleEndian.putInt(out, 48, (int) cursors);
        LittleEndian.putInt(out, 52, (int) stagedTransactions);
        LittleEndian.putInt(out, 56, (int) preparedTransactions);
        LittleEndian.putLong(out, 60, groupBytes);
        LittleEndian.putShort(out, 68, g.length);
        System.arraycopy(g, 0, out, OK_FIXED, g.length);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    public boolean dryRun() {
        return dryRun;
    }

    /** The serving node does not run the topic's group: the counts are 0, not measured. */
    public boolean notHosted() {
        return notHosted;
    }

    public long logIndex() {
        return logIndex;
    }

    public long topicId() {
        return topicId;
    }

    public long partitions() {
        return partitions;
    }

    public long messages() {
        return messages;
    }

    public long bytes() {
        return bytes;
    }

    public long aclRules() {
        return aclRules;
    }

    public long activeConsumers() {
        return activeConsumers;
    }

    public long cursors() {
        return cursors;
    }

    public long stagedTransactions() {
        return stagedTransactions;
    }

    public long preparedTransactions() {
        return preparedTransactions;
    }

    public long groupBytes() {
        return groupBytes;
    }

    /** The data group the drop deletes, or empty when the group stays. */
    public String group() {
        return group;
    }
}
