package com.ratchetrelay.client.internal.protocol;

/**
 * The cluster-wide settings block, as in {@code NODE_LIST_OK} (and later {@code FOUND_PREPARE}):
 * count (1), then per setting a key id (2) and a value (8). From
 * {@code src/net/client_settings_frame.c}: exactly {@link #COUNT} entries, each known key once, in
 * any order, each value in its range.
 */
public final class SettingsBlock {

    /** Settings in a block. */
    public static final int COUNT = 4;

    private static final int ENTRY_BYTES = 10;

    /** Bytes of a block. */
    public static final int BYTES = 1 + COUNT * ENTRY_BYTES;

    /** Key ids. */
    public static final int MAX_FRAME_BYTES = 1;

    public static final int MAX_INFLIGHT_APPENDS = 2;
    public static final int MIN_VOTERS = 3;
    public static final int MAX_GROUPS = 4;

    /** Ranges and defaults, as in {@code protocol.h}. */
    public static final long MAX_FRAME_BYTES_MIN = 65536;

    public static final long MAX_FRAME_BYTES_MAX = 8388608;
    public static final long MAX_FRAME_BYTES_DEFAULT = 262144;
    public static final int MAX_INFLIGHT_APPENDS_MIN = 1;
    public static final int MAX_INFLIGHT_APPENDS_MAX = 1024;
    public static final int MAX_INFLIGHT_APPENDS_DEFAULT = 4;
    public static final int MIN_VOTERS_MIN = 2;
    public static final int MIN_VOTERS_MAX = 5;
    public static final int MIN_VOTERS_DEFAULT = 3;
    public static final int MAX_GROUPS_MIN = 1;
    public static final int MAX_GROUPS_MAX = 256;
    public static final int MAX_GROUPS_DEFAULT = 16;

    /** Key ids in the order the C encoder writes them, with their ranges. */
    private static final int[] KEYS = {
        MAX_FRAME_BYTES, MAX_INFLIGHT_APPENDS, MIN_VOTERS, MAX_GROUPS
    };

    private static final long[] MIN = {
        MAX_FRAME_BYTES_MIN, MAX_INFLIGHT_APPENDS_MIN, MIN_VOTERS_MIN, MAX_GROUPS_MIN
    };
    private static final long[] MAX = {
        MAX_FRAME_BYTES_MAX, MAX_INFLIGHT_APPENDS_MAX, MIN_VOTERS_MAX, MAX_GROUPS_MAX
    };

    private final long maxFrameBytes;
    private final int maxInflightAppends;
    private final int minVoters;
    private final int maxGroups;

    /**
     * Makes a block. Tests use it to play a server.
     */
    public SettingsBlock(long maxFrameBytes, int maxInflightAppends, int minVoters, int maxGroups) {
        this.maxFrameBytes = maxFrameBytes;
        this.maxInflightAppends = maxInflightAppends;
        this.minVoters = minVoters;
        this.maxGroups = maxGroups;
    }

    /**
     * Decodes the block at {@code at} with the rules of the C decoder.
     *
     * @param body  the frame body
     * @param at    where the block starts
     * @param frame the frame name, for the message
     * @return the settings
     * @throws com.ratchetrelay.client.exception.ConnectionException for a block the C decoder refuses
     */
    static SettingsBlock decode(byte[] body, int at, String frame) {
        if (body.length - at < BYTES || (body[at] & 0xFF) != COUNT) {
            throw FrameCodec.corrupt(
                    frame
                            + " with a short settings block or one of "
                            + (at < body.length ? body[at] & 0xFF : 0)
                            + " settings");
        }

        long[] values = new long[COUNT];
        int seen = 0;

        for (int i = 0; i < COUNT; i++) {
            int e = at + 1 + i * ENTRY_BYTES;
            int key = LittleEndian.getShort(body, e);
            long v = LittleEndian.getLong(body, e + 2);
            int k = 0;

            while (k < COUNT && KEYS[k] != key) {
                k++;
            }

            // The values are unsigned 64-bit: compareUnsigned keeps a value with the top bit set
            // out of range.
            if (k == COUNT
                    || (seen & (1 << k)) != 0
                    || Long.compareUnsigned(v, MIN[k]) < 0
                    || Long.compareUnsigned(v, MAX[k]) > 0) {
                throw FrameCodec.corrupt(
                        frame
                                + " with setting key "
                                + key
                                + " = "
                                + Long.toUnsignedString(v)
                                + (k < COUNT && (seen & (1 << k)) != 0
                                        ? " twice"
                                        : ", unknown or out of range"));
            }

            seen |= 1 << k;
            values[k] = v;
        }

        return new SettingsBlock(values[0], (int) values[1], (int) values[2], (int) values[3]);
    }

    /**
     * Writes the block at {@code at} in the order of the C encoder. Tests use it to play a server.
     */
    void encode(byte[] out, int at) {
        long[] values = {maxFrameBytes, maxInflightAppends, minVoters, maxGroups};
        out[at] = (byte) COUNT;

        for (int i = 0; i < COUNT; i++) {
            int e = at + 1 + i * ENTRY_BYTES;
            LittleEndian.putShort(out, e, KEYS[i]);
            LittleEndian.putLong(out, e + 2, values[i]);
        }
    }

    public long maxFrameBytes() {
        return maxFrameBytes;
    }

    public int maxInflightAppends() {
        return maxInflightAppends;
    }

    public int minVoters() {
        return minVoters;
    }

    public int maxGroups() {
        return maxGroups;
    }
}
