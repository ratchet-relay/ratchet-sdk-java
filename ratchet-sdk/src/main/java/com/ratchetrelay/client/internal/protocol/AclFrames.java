package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * The ACL frames.
 * <ul>
 * <li>{@code ACL_CHANGE}: request id (4), expected ACL version (8), row count (2, 1 to 64), reserved
 * (2), then each row: operation (1), actions (1), principal length (2), topic length (2), principal,
 * topic. A remove-principal row has actions 0 and no topic.</li>
 * <li>{@code ACL_OK}: request id (4), ACL version (8), log index (8).</li>
 * <li>{@code ACL_LIST}: request id (4), rule index (4), principal length (2), reserved (2), principal.
 * An empty principal lists every rule.</li>
 * <li>{@code ACL_RULE}: request id (4), ACL version (8), filtered rule count (4), rule index (4),
 * actions (1), reserved (1), principal length (2), topic length (2), reserved (2), principal, topic.
 * An index past the end has actions 0 and no patterns.</li>
 * </ul>
 */
public final class AclFrames {

    private static final int CHANGE_FIXED = 16;
    private static final int ROW_FIXED = 6;
    private static final int OK_BYTES = 20;
    private static final int LIST_FIXED = 12;
    private static final int RULE_FIXED = 28;

    private AclFrames() {}

    /** One row of an {@code ACL_CHANGE}. */
    public static final class Row {
        private final int op;
        private final int actions;
        private final String principal;
        private final String topic;

        /**
         * Makes a row. The patterns must have passed {@link Names}.
         *
         * @param op        an {@code ACL_OP_*} value
         * @param actions   the action bits; 0 for a remove-principal row
         * @param principal the principal pattern
         * @param topic     the topic pattern; empty for a remove-principal row
         */
        public Row(int op, int actions, String principal, String topic) {
            this.op = op;
            this.actions = actions;
            this.principal = principal;
            this.topic = topic;
        }

        public int op() {
            return op;
        }

        public int actions() {
            return actions;
        }

        public String principal() {
            return principal;
        }

        public String topic() {
            return topic;
        }

        @Override
        public String toString() {
            return "Row{op="
                    + op
                    + ", actions="
                    + actions
                    + ", principal="
                    + principal
                    + ", topic="
                    + topic
                    + "}";
        }
    }

    /**
     * Encodes an {@code ACL_CHANGE}.
     *
     * @param requestId       the request id
     * @param expectedVersion the table version the change was built from
     * @param rows            1 to {@link Protocol#ACL_BATCH_MAX} rows
     * @return the body
     */
    public static byte[] encodeChange(int requestId, long expectedVersion, List<Row> rows) {
        if (rows.isEmpty() || rows.size() > Protocol.ACL_BATCH_MAX) {
            throw new IllegalArgumentException(
                    "an ACL change has 1 to "
                            + Protocol.ACL_BATCH_MAX
                            + " rows, not "
                            + rows.size());
        }

        int length = CHANGE_FIXED;

        for (Row r : rows) {
            length += ROW_FIXED + r.principal.length() + r.topic.length();
        }

        byte[] out = new byte[length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putLong(out, 4, expectedVersion);
        LittleEndian.putShort(out, 12, rows.size());
        int at = CHANGE_FIXED;

        for (Row r : rows) {
            byte[] p = Names.bytes(r.principal);
            byte[] t = Names.bytes(r.topic);
            out[at] = (byte) r.op;
            out[at + 1] = (byte) r.actions;
            LittleEndian.putShort(out, at + 2, p.length);
            LittleEndian.putShort(out, at + 4, t.length);
            System.arraycopy(p, 0, out, at + ROW_FIXED, p.length);
            System.arraycopy(t, 0, out, at + ROW_FIXED + p.length, t.length);
            at += ROW_FIXED + p.length + t.length;
        }

        return out;
    }

    /**
     * Reads an {@code ACL_CHANGE} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the change
     */
    public static Change decodeChange(byte[] body) {
        int count = LittleEndian.getShort(body, 12);
        List<Row> rows = new ArrayList<>(count);
        int at = CHANGE_FIXED;

        for (int i = 0; i < count; i++) {
            int p = LittleEndian.getShort(body, at + 2);
            int t = LittleEndian.getShort(body, at + 4);
            rows.add(
                    new Row(
                            body[at] & 0xFF,
                            body[at + 1] & 0xFF,
                            Names.text(body, at + ROW_FIXED, p),
                            Names.text(body, at + ROW_FIXED + p, t)));
            at += ROW_FIXED + p + t;
        }

        return new Change(LittleEndian.getInt(body, 0), LittleEndian.getLong(body, 4), rows);
    }

    /** An {@code ACL_CHANGE} as a server reads it. */
    public static final class Change {
        private final int requestId;
        private final long expectedVersion;
        private final List<Row> rows;

        Change(int requestId, long expectedVersion, List<Row> rows) {
            this.requestId = requestId;
            this.expectedVersion = expectedVersion;
            this.rows = rows;
        }

        public int requestId() {
            return requestId;
        }

        public long expectedVersion() {
            return expectedVersion;
        }

        public List<Row> rows() {
            return rows;
        }
    }

    /**
     * The new table version of an {@code ACL_OK}.
     *
     * @param body the body
     * @return the version
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length
     */
    public static long decodeOkVersion(byte[] body) {
        if (body.length != OK_BYTES) {
            throw FrameCodec.corrupt("ACL_OK of " + body.length + " bytes");
        }

        return LittleEndian.getLong(body, 4);
    }

    /**
     * Encodes an {@code ACL_OK}. Tests use it to play a server.
     *
     * @param requestId the request id
     * @param version   the new table version
     * @param logIndex  the log index
     * @return the body
     */
    public static byte[] encodeOk(int requestId, long version, long logIndex) {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putLong(out, 4, version);
        LittleEndian.putLong(out, 12, logIndex);
        return out;
    }

    /**
     * Encodes an {@code ACL_LIST}.
     *
     * @param requestId the request id
     * @param index     the index in the filtered list
     * @param principal a principal that passed {@link Names#principalPattern(String)}, or empty for
     *                  every rule
     * @return the body
     */
    public static byte[] encodeList(int requestId, long index, String principal) {
        byte[] p = Names.bytes(principal);
        byte[] out = new byte[LIST_FIXED + p.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) index);
        LittleEndian.putShort(out, 8, p.length);
        System.arraycopy(p, 0, out, LIST_FIXED, p.length);
        return out;
    }

    /** An {@code ACL_RULE}. Unsigned 32-bit fields are kept as {@code long}. */
    public static final class Rule {
        private final int requestId;
        private final long version;
        private final long total;
        private final long index;
        private final int actions;
        private final String principal;
        private final String topic;

        /** Makes a rule reply. Tests use it to play a server. */
        public Rule(
                int requestId,
                long version,
                long total,
                long index,
                int actions,
                String principal,
                String topic) {
            this.requestId = requestId;
            this.version = version;
            this.total = total;
            this.index = index;
            this.actions = actions;
            this.principal = principal;
            this.topic = topic;
        }

        /**
         * Decodes an {@code ACL_RULE}.
         *
         * @param body the body
         * @return the reply
         * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
         */
        public static Rule decode(byte[] body) {
            if (body.length < RULE_FIXED || body[21] != 0 || LittleEndian.getShort(body, 26) != 0) {
                throw FrameCodec.corrupt("ACL_RULE of " + body.length + " bytes");
            }

            int p = LittleEndian.getShort(body, 22);
            int t = LittleEndian.getShort(body, 24);

            if (p > Protocol.ACL_PRINCIPAL_MAX
                    || t > Protocol.ACL_TOPIC_MAX
                    || body.length != RULE_FIXED + p + t) {
                throw FrameCodec.corrupt(
                        "ACL_RULE of "
                                + body.length
                                + " bytes with patterns of "
                                + p
                                + " and "
                                + t);
            }

            return new Rule(
                    LittleEndian.getInt(body, 0),
                    LittleEndian.getLong(body, 4),
                    LittleEndian.getUnsignedInt(body, 12),
                    LittleEndian.getUnsignedInt(body, 16),
                    body[20] & 0xFF,
                    Names.text(body, RULE_FIXED, p),
                    Names.text(body, RULE_FIXED + p, t));
        }

        /**
         * Encodes the {@code ACL_RULE}. Tests use it to play a server.
         *
         * @return the body
         */
        public byte[] encode() {
            byte[] p = Names.bytes(principal);
            byte[] t = Names.bytes(topic);
            byte[] out = new byte[RULE_FIXED + p.length + t.length];
            LittleEndian.putInt(out, 0, requestId);
            LittleEndian.putLong(out, 4, version);
            LittleEndian.putInt(out, 12, (int) total);
            LittleEndian.putInt(out, 16, (int) index);
            out[20] = (byte) actions;
            LittleEndian.putShort(out, 22, p.length);
            LittleEndian.putShort(out, 24, t.length);
            System.arraycopy(p, 0, out, RULE_FIXED, p.length);
            System.arraycopy(t, 0, out, RULE_FIXED + p.length, t.length);
            return out;
        }

        public int requestId() {
            return requestId;
        }

        /** The table version when this reply was made. */
        public long version() {
            return version;
        }

        /** The count of the filtered list when this reply was made. */
        public long total() {
            return total;
        }

        public long index() {
            return index;
        }

        /** The action bits; 0 for an index past the end. */
        public int actions() {
            return actions;
        }

        public String principal() {
            return principal;
        }

        public String topic() {
            return topic;
        }
    }
}
