package com.ratchetrelay.client.internal.protocol;

/**
 * The frames that change one cluster-wide setting, from {@code src/net/client_settings_frame.c}.
 * {@code SETTING_SET}: request id (4), setting key (2, a key id of {@link SettingsBlock}), value (8).
 * {@code SETTING_OK}: request id (4), flags (1: {@link #RESTART}).
 */
public final class SettingFrames {

    /** The flag bit of {@code SETTING_OK}: each node uses the value after its next restart. */
    public static final int RESTART = 1;

    private static final int SET_BYTES = 14;
    private static final int OK_BYTES = 5;

    private SettingFrames() {}

    /**
     * Encodes a {@code SETTING_SET}. The caller checked the value's range.
     *
     * @param requestId the request id
     * @param key       the key id, such as {@link SettingsBlock#MIN_VOTERS}
     * @param value     the value
     * @return the body
     */
    public static byte[] encodeSet(int requestId, int key, long value) {
        byte[] out = new byte[SET_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, key);
        LittleEndian.putLong(out, 6, value);
        return out;
    }

    /**
     * Decodes a {@code SETTING_OK} with the rules of the C decoder.
     *
     * @param body the body
     * @return whether each node uses the value after its next restart
     * @throws com.ratchetrelay.client.exception.ConnectionException for another size or an unknown flag
     */
    public static boolean decodeOk(byte[] body) {
        if (body.length != OK_BYTES || (body[4] & ~RESTART) != 0) {
            throw FrameCodec.corrupt(
                    "SETTING_OK of "
                            + body.length
                            + " bytes"
                            + (body.length == OK_BYTES ? " with flags " + (body[4] & 0xFF) : ""));
        }

        return (body[4] & RESTART) != 0;
    }

    /** Encodes a {@code SETTING_OK}. Tests use it to play a server. */
    public static byte[] encodeOk(int requestId, boolean restart) {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = (byte) (restart ? RESTART : 0);
        return out;
    }

    /** The key id of a {@code SETTING_SET}. Tests use it to play a server. */
    public static int key(byte[] body) {
        return LittleEndian.getShort(body, 4);
    }

    /** The value of a {@code SETTING_SET}. Tests use it to play a server. */
    public static long value(byte[] body) {
        return LittleEndian.getLong(body, 6);
    }
}
