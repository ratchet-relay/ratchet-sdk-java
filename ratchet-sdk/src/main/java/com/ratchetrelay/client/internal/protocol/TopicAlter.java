package com.ratchetrelay.client.internal.protocol;

/**
 * {@code TOPIC_ALTER}: request id (4), flags (2: bit 0 DRY_RUN, bit 1 CONFIRM_REDUCTION), name length
 * (2), field mask (4), expected settings version (4), max message bytes (4), segment bytes (8),
 * retention ms (8, 0 keeps for ever), name. A value without its mask bit is zero. And its reply
 * {@code TOPIC_ALTER_OK} (96 bytes): request id (4), flags (2), reserved (2), log index (8), topic id
 * (4), settings version (4), changed mask (4), reduction mask (4), old and new retention (8 each),
 * old and new max message (4 each), old and new segment bytes (8 each), files a retention pass
 * would remove (4), reserved (4), their bytes (8), their messages (8). Reply flags: bit 0 DRY_RUN,
 * bit 2 NOT_HOSTED (the serving node does not run the topic's group, so the last three are 0, not
 * measured); the C decoder refuses any other bit, CONFIRM_REDUCTION included, and so does this one.
 * From
 * {@code src/net/client_alter_frame.c}. Unsigned 32-bit fields are kept as {@code long}.
 */
public final class TopicAlter {

    /** Mask bit: retention. */
    public static final int RETENTION = 1;

    /** Mask bit: max message bytes. */
    public static final int MAX_MESSAGE = 2;

    /** Mask bit: segment bytes. */
    public static final int SEGMENT = 4;

    /** Every mask bit. */
    public static final int MASK_ALL = RETENTION | MAX_MESSAGE | SEGMENT;

    private static final int FIXED = 36;
    private static final int OK_BYTES = 96;
    private static final int DRY_RUN = 1;
    private static final int CONFIRM_REDUCTION = 2;
    private static final int NOT_HOSTED = 4;

    private final int requestId;
    private final boolean dryRun;
    private final boolean notHosted;
    private final long logIndex;
    private final long topicId;
    private final long settingsVersion;
    private final int changed;
    private final int reductions;
    private final long oldRetentionMs;
    private final long newRetentionMs;
    private final long oldMaxMessageBytes;
    private final long newMaxMessageBytes;
    private final long oldSegmentBytes;
    private final long newSegmentBytes;
    private final long removedFiles;
    private final long removedBytes;
    private final long removedMessages;

    /** Makes a {@code TOPIC_ALTER_OK}. Tests use it to play a server. */
    public TopicAlter(
            int requestId,
            boolean dryRun,
            boolean notHosted,
            long logIndex,
            long topicId,
            long settingsVersion,
            int changed,
            int reductions,
            long oldRetentionMs,
            long newRetentionMs,
            long oldMaxMessageBytes,
            long newMaxMessageBytes,
            long oldSegmentBytes,
            long newSegmentBytes,
            long removedFiles,
            long removedBytes,
            long removedMessages) {
        this.requestId = requestId;
        this.dryRun = dryRun;
        this.notHosted = notHosted;
        this.logIndex = logIndex;
        this.topicId = topicId;
        this.settingsVersion = settingsVersion;
        this.changed = changed;
        this.reductions = reductions;
        this.oldRetentionMs = oldRetentionMs;
        this.newRetentionMs = newRetentionMs;
        this.oldMaxMessageBytes = oldMaxMessageBytes;
        this.newMaxMessageBytes = newMaxMessageBytes;
        this.oldSegmentBytes = oldSegmentBytes;
        this.newSegmentBytes = newSegmentBytes;
        this.removedFiles = removedFiles;
        this.removedBytes = removedBytes;
        this.removedMessages = removedMessages;
    }

    /**
     * Encodes a {@code TOPIC_ALTER}. Always with CONFIRM_REDUCTION: the SDK has no confirmation step.
     *
     * @param requestId       the request id
     * @param name            a name that passed {@link Names#topicName(String, String)}
     * @param dryRun          whether to only report what the change would do
     * @param mask            the fields to change, at least one {@link #MASK_ALL} bit
     * @param expectedVersion the settings version the change was built from
     * @param maxMessageBytes the new max message bytes, 0 without {@link #MAX_MESSAGE}
     * @param segmentBytes    the new segment bytes, 0 without {@link #SEGMENT}
     * @param retentionMs     the new retention, 0 for ever (or without {@link #RETENTION})
     * @return the body
     */
    public static byte[] encodeRequest(
            int requestId,
            String name,
            boolean dryRun,
            int mask,
            long expectedVersion,
            long maxMessageBytes,
            long segmentBytes,
            long retentionMs) {
        if (mask == 0
                || (mask & ~MASK_ALL) != 0
                || ((mask & MAX_MESSAGE) == 0 && maxMessageBytes != 0)
                || ((mask & SEGMENT) == 0 && segmentBytes != 0)
                || ((mask & RETENTION) == 0 && retentionMs != 0)) {
            throw new IllegalArgumentException(
                    "TOPIC_ALTER with mask " + mask + " and values that do not match it");
        }

        byte[] n = Names.bytes(name);
        byte[] out = new byte[FIXED + n.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, CONFIRM_REDUCTION | (dryRun ? DRY_RUN : 0));
        LittleEndian.putShort(out, 6, n.length);
        LittleEndian.putInt(out, 8, mask);
        LittleEndian.putInt(out, 12, (int) expectedVersion);
        LittleEndian.putInt(out, 16, (int) maxMessageBytes);
        LittleEndian.putLong(out, 20, segmentBytes);
        LittleEndian.putLong(out, 28, retentionMs);
        System.arraycopy(n, 0, out, FIXED, n.length);
        return out;
    }

    /**
     * Decodes a {@code TOPIC_ALTER_OK}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static TopicAlter decode(byte[] body) {
        if (body.length != OK_BYTES
                || LittleEndian.getShort(body, 6) != 0
                || LittleEndian.getInt(body, 76) != 0
                || (LittleEndian.getShort(body, 4) & ~(DRY_RUN | NOT_HOSTED)) != 0
                || (LittleEndian.getInt(body, 24) & ~MASK_ALL) != 0
                || (LittleEndian.getInt(body, 28) & ~MASK_ALL) != 0) {
            throw FrameCodec.corrupt(
                    "TOPIC_ALTER_OK of "
                            + body.length
                            + " bytes, or with unknown bits or reserved bytes set");
        }

        return new TopicAlter(
                LittleEndian.getInt(body, 0),
                (LittleEndian.getShort(body, 4) & DRY_RUN) != 0,
                (LittleEndian.getShort(body, 4) & NOT_HOSTED) != 0,
                LittleEndian.getLong(body, 8),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getInt(body, 24),
                LittleEndian.getInt(body, 28),
                LittleEndian.getLong(body, 32),
                LittleEndian.getLong(body, 40),
                LittleEndian.getUnsignedInt(body, 48),
                LittleEndian.getUnsignedInt(body, 52),
                LittleEndian.getLong(body, 56),
                LittleEndian.getLong(body, 64),
                LittleEndian.getUnsignedInt(body, 72),
                LittleEndian.getLong(body, 80),
                LittleEndian.getLong(body, 88));
    }

    /** Encodes the {@code TOPIC_ALTER_OK}. Tests use it to play a server. */
    public byte[] encode() {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, (dryRun ? DRY_RUN : 0) | (notHosted ? NOT_HOSTED : 0));
        LittleEndian.putLong(out, 8, logIndex);
        LittleEndian.putInt(out, 16, (int) topicId);
        LittleEndian.putInt(out, 20, (int) settingsVersion);
        LittleEndian.putInt(out, 24, changed);
        LittleEndian.putInt(out, 28, reductions);
        LittleEndian.putLong(out, 32, oldRetentionMs);
        LittleEndian.putLong(out, 40, newRetentionMs);
        LittleEndian.putInt(out, 48, (int) oldMaxMessageBytes);
        LittleEndian.putInt(out, 52, (int) newMaxMessageBytes);
        LittleEndian.putLong(out, 56, oldSegmentBytes);
        LittleEndian.putLong(out, 64, newSegmentBytes);
        LittleEndian.putInt(out, 72, (int) removedFiles);
        LittleEndian.putLong(out, 80, removedBytes);
        LittleEndian.putLong(out, 88, removedMessages);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    public boolean dryRun() {
        return dryRun;
    }

    /** The serving node does not run the topic's group: the removed counts are 0, not measured. */
    public boolean notHosted() {
        return notHosted;
    }

    public long logIndex() {
        return logIndex;
    }

    public long topicId() {
        return topicId;
    }

    public long settingsVersion() {
        return settingsVersion;
    }

    /** The mask of the fields that change. */
    public int changed() {
        return changed;
    }

    /** The mask of the fields whose change is a reduction. */
    public int reductions() {
        return reductions;
    }

    /** 0 for ever. */
    public long oldRetentionMs() {
        return oldRetentionMs;
    }

    /** 0 for ever. */
    public long newRetentionMs() {
        return newRetentionMs;
    }

    public long oldMaxMessageBytes() {
        return oldMaxMessageBytes;
    }

    public long newMaxMessageBytes() {
        return newMaxMessageBytes;
    }

    public long oldSegmentBytes() {
        return oldSegmentBytes;
    }

    public long newSegmentBytes() {
        return newSegmentBytes;
    }

    public long removedFiles() {
        return removedFiles;
    }

    public long removedBytes() {
        return removedBytes;
    }

    public long removedMessages() {
        return removedMessages;
    }

    /**
     * Reads a {@code TOPIC_ALTER} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the request
     */
    public static Request decodeRequest(byte[] body) {
        int flags = LittleEndian.getShort(body, 4);
        return new Request(
                LittleEndian.getInt(body, 0),
                Names.text(body, FIXED, LittleEndian.getShort(body, 6)),
                (flags & DRY_RUN) != 0,
                (flags & CONFIRM_REDUCTION) != 0,
                LittleEndian.getInt(body, 8),
                LittleEndian.getUnsignedInt(body, 12),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getLong(body, 20),
                LittleEndian.getLong(body, 28));
    }

    /** A {@code TOPIC_ALTER} as a server reads it. */
    public static final class Request {
        private final int requestId;
        private final String name;
        private final boolean dryRun;
        private final boolean confirmReduction;
        private final int mask;
        private final long expectedVersion;
        private final long maxMessageBytes;
        private final long segmentBytes;
        private final long retentionMs;

        Request(
                int requestId,
                String name,
                boolean dryRun,
                boolean confirmReduction,
                int mask,
                long expectedVersion,
                long maxMessageBytes,
                long segmentBytes,
                long retentionMs) {
            this.requestId = requestId;
            this.name = name;
            this.dryRun = dryRun;
            this.confirmReduction = confirmReduction;
            this.mask = mask;
            this.expectedVersion = expectedVersion;
            this.maxMessageBytes = maxMessageBytes;
            this.segmentBytes = segmentBytes;
            this.retentionMs = retentionMs;
        }

        public int requestId() {
            return requestId;
        }

        public String name() {
            return name;
        }

        public boolean dryRun() {
            return dryRun;
        }

        public boolean confirmReduction() {
            return confirmReduction;
        }

        /** The {@link TopicAlter#MASK_ALL} bits of the fields to change. */
        public int mask() {
            return mask;
        }

        public long expectedVersion() {
            return expectedVersion;
        }

        public long maxMessageBytes() {
            return maxMessageBytes;
        }

        public long segmentBytes() {
            return segmentBytes;
        }

        /** 0 for ever. */
        public long retentionMs() {
            return retentionMs;
        }
    }
}
