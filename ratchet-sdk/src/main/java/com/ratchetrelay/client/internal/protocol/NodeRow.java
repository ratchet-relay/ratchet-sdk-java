package com.ratchetrelay.client.internal.protocol;

/**
 * One member row, in the layout of {@code NODE_LIST_OK} and {@code GROUP_INFO}: node id (4), flags
 * (1: bit 0 voting, bit 1 leader, bit 2 the node that answered, bit 3 read-only, bit 4 the
 * answering node applied the founding member list, bit 5 in {@code GROUP_INFO} only: the member
 * reported this group as not open on it), state (1: a health state, or 255 for no recent
 * report), port (2), reasons (4), report age in ms (4, 0xFFFFFFFF for no report), host length (1),
 * host (at most {@link Protocol#HOST_MAX} bytes). What the leader bit marks depends on the frame.
 * Unsigned 32-bit fields are kept as {@code long}.
 */
public final class NodeRow {

    /** Bytes of a row before its host. */
    public static final int FIXED = 17;

    public static final int VOTING = 1;
    public static final int LEADER = 2;
    public static final int SELF = 4;
    public static final int READ_ONLY = 8;

    /** Set by a node on its own {@code NODE_LIST_OK} row once it applied the founding list. */
    public static final int FOUNDED = 16;

    /**
     * Set in a {@code GROUP_INFO} row of a member that reported this group as not open on it. Never
     * set in {@code NODE_LIST_OK}, where it is refused.
     */
    public static final int GROUP_NOT_OPEN = 32;

    /** The flag bits of a {@code NODE_LIST_OK} row. */
    static final int NODE_LIST_FLAGS = VOTING | LEADER | SELF | READ_ONLY | FOUNDED;

    /** The flag bits of a {@code GROUP_INFO} row. */
    static final int GROUP_INFO_FLAGS = NODE_LIST_FLAGS | GROUP_NOT_OPEN;

    public static final int STATE_OK = 0;
    public static final int STATE_DEGRADED = 1;
    public static final int STATE_UNHEALTHY = 2;

    /** The state of a node with no recent report. */
    public static final int STATE_UNKNOWN = 255;

    /** Reason bits of a health report. */
    public static final long REASON_EXTENSION_MISSING = 1;

    public static final long REASON_APPLY_STOPPED = 2;

    public static final long REASON_GROUP_NOT_OPEN = 4;

    public static final long REASON_CLUSTER_HELD_OUT = 8;

    public static final long REASON_LOG_FULL = 16;

    /** The age of a node with no report. */
    public static final long AGE_NONE = 0xFFFFFFFFL;

    private final int id;
    private final int flags;
    private final int state;
    private final int port;
    private final long reasons;
    private final long ageMs;
    private final String host;

    /**
     * Makes a row. Tests use it to play a server.
     */
    public NodeRow(int id, int flags, int state, int port, long reasons, long ageMs, String host) {
        this.id = id;
        this.flags = flags;
        this.state = state;
        this.port = port;
        this.reasons = reasons;
        this.ageMs = ageMs;
        this.host = host;
    }

    /**
     * Decodes the row at {@code at}. The C rules: a known state, flag bits that the frame defines
     * and a host of at most {@link Protocol#HOST_MAX} bytes that fits.
     *
     * @param body  the frame body
     * @param at    where the row starts
     * @param known the flag bits of the frame: {@link #NODE_LIST_FLAGS} or
     *              {@link #GROUP_INFO_FLAGS}
     * @param frame the frame name, for the message
     * @return the row; {@link #size()} says how many bytes it took
     * @throws com.ratchetrelay.client.exception.ConnectionException for a row the C decoder refuses
     */
    static NodeRow decode(byte[] body, int at, int known, String frame) {
        if (body.length - at < FIXED) {
            throw FrameCodec.corrupt(frame + " with a short member row");
        }

        int flags = body[at + 4] & 0xFF;
        int state = body[at + 5] & 0xFF;
        int hostLength = body[at + 16] & 0xFF;

        if ((flags & ~known) != 0
                || (state > STATE_UNHEALTHY && state != STATE_UNKNOWN)
                || hostLength > Protocol.HOST_MAX
                || body.length - at - FIXED < hostLength) {
            throw FrameCodec.corrupt(
                    frame
                            + " with a member row of flags "
                            + flags
                            + ", state "
                            + state
                            + " and a host of "
                            + hostLength
                            + " bytes");
        }

        return new NodeRow(
                LittleEndian.getInt(body, at),
                flags,
                state,
                LittleEndian.getShort(body, at + 6),
                LittleEndian.getUnsignedInt(body, at + 8),
                LittleEndian.getUnsignedInt(body, at + 12),
                Names.text(body, at + FIXED, hostLength));
    }

    /**
     * Writes the row at {@code at}. Tests use it to play a server.
     *
     * @return the bytes written
     */
    int encode(byte[] out, int at) {
        byte[] h = Names.bytes(host);
        LittleEndian.putInt(out, at, id);
        out[at + 4] = (byte) flags;
        out[at + 5] = (byte) state;
        LittleEndian.putShort(out, at + 6, port);
        LittleEndian.putInt(out, at + 8, (int) reasons);
        LittleEndian.putInt(out, at + 12, (int) ageMs);
        out[at + 16] = (byte) h.length;
        System.arraycopy(h, 0, out, at + FIXED, h.length);
        return FIXED + h.length;
    }

    /** The bytes of the row on the wire. */
    int size() {
        return FIXED + Names.bytes(host).length;
    }

    public int id() {
        return id;
    }

    public int flags() {
        return flags;
    }

    public boolean voting() {
        return (flags & VOTING) != 0;
    }

    public boolean leader() {
        return (flags & LEADER) != 0;
    }

    public boolean self() {
        return (flags & SELF) != 0;
    }

    public boolean readOnly() {
        return (flags & READ_ONLY) != 0;
    }

    public boolean founded() {
        return (flags & FOUNDED) != 0;
    }

    public boolean groupNotOpen() {
        return (flags & GROUP_NOT_OPEN) != 0;
    }

    /** A health state, or {@link #STATE_UNKNOWN}. */
    public int state() {
        return state;
    }

    public int port() {
        return port;
    }

    public long reasons() {
        return reasons;
    }

    /** The report age in milliseconds, or {@link #AGE_NONE}. */
    public long ageMs() {
        return ageMs;
    }

    public String host() {
        return host;
    }
}
