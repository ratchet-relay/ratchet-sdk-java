package com.ratchetrelay.client.internal.protocol;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code TOPIC_EXT}: request id (4), flags (2: bit 0 DRY_RUN; FORCE is never sent), name length (2),
 * expected extension version (4), enable count (1), disable count (1), reserved (2), topic name, then
 * the names to enable and to disable, each as length (1) and bytes. At most 8 in each list, at least
 * one in all, no name in both. And its reply {@code TOPIC_EXT_OK} (40 bytes): request id (4), flags
 * (2), reserved (2), log index (8), topic id (4), extension version (4), added (4), removed (4),
 * enabled count (4), reserved (4). From {@code src/net/client_ext_frame.c}.
 */
public final class TopicExt {

    private static final int FIXED = 16;
    private static final int OK_BYTES = 40;
    private static final int DRY_RUN = 1;

    private final int requestId;
    private final boolean dryRun;
    private final long logIndex;
    private final long topicId;
    private final long extensionVersion;
    private final long added;
    private final long removed;
    private final long enabled;

    /** Makes a {@code TOPIC_EXT_OK}. Tests use it to play a server. */
    public TopicExt(
            int requestId,
            boolean dryRun,
            long logIndex,
            long topicId,
            long extensionVersion,
            long added,
            long removed,
            long enabled) {
        this.requestId = requestId;
        this.dryRun = dryRun;
        this.logIndex = logIndex;
        this.topicId = topicId;
        this.extensionVersion = extensionVersion;
        this.added = added;
        this.removed = removed;
        this.enabled = enabled;
    }

    /**
     * Encodes a {@code TOPIC_EXT}.
     *
     * @param requestId       the request id
     * @param name            a name that passed {@link Names#topicName(String, String)}
     * @param dryRun          whether to only report what the change would do
     * @param expectedVersion the extension version the change was built from
     * @param enable          valid extension names to enable
     * @param disable         valid extension names to disable
     * @return the body
     */
    public static byte[] encodeRequest(
            int requestId,
            String name,
            boolean dryRun,
            long expectedVersion,
            List<String> enable,
            List<String> disable) {
        Set<String> both = new HashSet<>(enable);
        both.retainAll(disable);

        if (enable.size() > Protocol.EXTS_MAX
                || disable.size() > Protocol.EXTS_MAX
                || enable.size() + disable.size() == 0
                || !both.isEmpty()) {
            throw new IllegalArgumentException(
                    "TOPIC_EXT with "
                            + enable.size()
                            + " to enable and "
                            + disable.size()
                            + " to disable, "
                            + both.size()
                            + " in both");
        }

        byte[] n = Names.bytes(name);
        int a = ExtensionNames.size(enable);
        int b = ExtensionNames.size(disable);
        byte[] out = new byte[FIXED + n.length + a + b];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, dryRun ? DRY_RUN : 0);
        LittleEndian.putShort(out, 6, n.length);
        LittleEndian.putInt(out, 8, (int) expectedVersion);
        out[12] = (byte) enable.size();
        out[13] = (byte) disable.size();
        System.arraycopy(n, 0, out, FIXED, n.length);
        ExtensionNames.encode(enable, out, FIXED + n.length);
        ExtensionNames.encode(disable, out, FIXED + n.length + a);
        return out;
    }

    /**
     * Decodes a {@code TOPIC_EXT_OK}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static TopicExt decode(byte[] body) {
        if (body.length != OK_BYTES
                || LittleEndian.getShort(body, 6) != 0
                || LittleEndian.getInt(body, 36) != 0
                || (LittleEndian.getShort(body, 4) & ~DRY_RUN) != 0) {
            throw FrameCodec.corrupt(
                    "TOPIC_EXT_OK of "
                            + body.length
                            + " bytes, or with unknown flags or reserved bytes set");
        }

        return new TopicExt(
                LittleEndian.getInt(body, 0),
                (LittleEndian.getShort(body, 4) & DRY_RUN) != 0,
                LittleEndian.getLong(body, 8),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getUnsignedInt(body, 24),
                LittleEndian.getUnsignedInt(body, 28),
                LittleEndian.getUnsignedInt(body, 32));
    }

    /** Encodes the {@code TOPIC_EXT_OK}. Tests use it to play a server. */
    public byte[] encode() {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, dryRun ? DRY_RUN : 0);
        LittleEndian.putLong(out, 8, logIndex);
        LittleEndian.putInt(out, 16, (int) topicId);
        LittleEndian.putInt(out, 20, (int) extensionVersion);
        LittleEndian.putInt(out, 24, (int) added);
        LittleEndian.putInt(out, 28, (int) removed);
        LittleEndian.putInt(out, 32, (int) enabled);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    public boolean dryRun() {
        return dryRun;
    }

    public long logIndex() {
        return logIndex;
    }

    public long topicId() {
        return topicId;
    }

    public long extensionVersion() {
        return extensionVersion;
    }

    public long added() {
        return added;
    }

    public long removed() {
        return removed;
    }

    public long enabled() {
        return enabled;
    }

    /**
     * Reads a {@code TOPIC_EXT} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the request
     */
    public static Request decodeRequest(byte[] body) {
        int nameLength = LittleEndian.getShort(body, 6);
        int enableCount = body[12] & 0xFF;
        List<String> enable =
                ExtensionNames.decode(body, FIXED + nameLength, enableCount, "TOPIC_EXT");
        return new Request(
                LittleEndian.getInt(body, 0),
                Names.text(body, FIXED, nameLength),
                (LittleEndian.getShort(body, 4) & DRY_RUN) != 0,
                LittleEndian.getUnsignedInt(body, 8),
                enable,
                ExtensionNames.decode(
                        body,
                        FIXED + nameLength + ExtensionNames.size(enable),
                        body[13] & 0xFF,
                        "TOPIC_EXT"));
    }

    /** A {@code TOPIC_EXT} as a server reads it. */
    public static final class Request {
        private final int requestId;
        private final String name;
        private final boolean dryRun;
        private final long expectedVersion;
        private final List<String> enable;
        private final List<String> disable;

        Request(
                int requestId,
                String name,
                boolean dryRun,
                long expectedVersion,
                List<String> enable,
                List<String> disable) {
            this.requestId = requestId;
            this.name = name;
            this.dryRun = dryRun;
            this.expectedVersion = expectedVersion;
            this.enable = enable;
            this.disable = disable;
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

        public long expectedVersion() {
            return expectedVersion;
        }

        public List<String> enable() {
            return enable;
        }

        public List<String> disable() {
            return disable;
        }
    }
}
