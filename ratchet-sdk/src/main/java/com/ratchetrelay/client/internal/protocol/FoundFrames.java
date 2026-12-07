package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32C;

/**
 * The founding frames, from {@code src/net/client_found_frame.c}. {@code FOUND_PREPARE}: request id
 * (4), voter count (1), node count (1, {@link #NODES_MIN} to {@link #NODES_MAX}), the cluster
 * settings block ({@link SettingsBlock}), then per node port (2), host length (1), host (letters,
 * digits, {@code . - : _}; an IPv6 address without brackets). The first voter count nodes are
 * voters. {@code FOUND_COMMIT}: request id (4), digest (4: CRC32C of the {@code FOUND_PREPARE} body
 * after its request id). {@code FOUND_ABORT}: request id (4). {@code FOUND_OK}: request id (4).
 */
public final class FoundFrames {

    /** The fewest and the most nodes of a founding list. */
    public static final int NODES_MIN = 3;

    public static final int NODES_MAX = 16;

    private static final int PREPARE_FIXED = 6;
    private static final int NODE_FIXED = 3;
    private static final int COMMIT_BYTES = 8;
    private static final int ID_BYTES = 4;

    private FoundFrames() {}

    /** One node of a founding list: its address as in its certificate. */
    public static final class Node {
        private final String host;
        private final int port;

        public Node(String host, int port) {
            this.host = host;
            this.port = port;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }
    }

    /**
     * Encodes a {@code FOUND_PREPARE}. The caller checked the list (counts, hosts, no address twice).
     *
     * @param requestId the request id
     * @param voters    how many of the first nodes vote
     * @param settings  the cluster settings
     * @param nodes     the nodes, voters first
     * @return the body
     */
    public static byte[] encodePrepare(
            int requestId, int voters, SettingsBlock settings, List<Node> nodes) {
        int size = PREPARE_FIXED + SettingsBlock.BYTES;

        for (Node n : nodes) {
            size += NODE_FIXED + Names.bytes(n.host).length;
        }

        byte[] out = new byte[size];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = (byte) voters;
        out[5] = (byte) nodes.size();
        settings.encode(out, PREPARE_FIXED);
        int at = PREPARE_FIXED + SettingsBlock.BYTES;

        for (Node n : nodes) {
            byte[] h = Names.bytes(n.host);
            LittleEndian.putShort(out, at, n.port);
            out[at + 2] = (byte) h.length;
            System.arraycopy(h, 0, out, at + NODE_FIXED, h.length);
            at += NODE_FIXED + h.length;
        }

        return out;
    }

    /**
     * The digest a {@code FOUND_COMMIT} carries: CRC32C of a {@code FOUND_PREPARE} body after its
     * request id, so every node gets the same digest whatever its request id.
     *
     * @param prepareBody a {@code FOUND_PREPARE} body
     * @return the digest
     */
    public static int digest(byte[] prepareBody) {
        CRC32C crc = new CRC32C();
        crc.update(prepareBody, ID_BYTES, prepareBody.length - ID_BYTES);
        return (int) crc.getValue();
    }

    /** Encodes a {@code FOUND_COMMIT}. */
    public static byte[] encodeCommit(int requestId, int digest) {
        byte[] out = new byte[COMMIT_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, digest);
        return out;
    }

    /**
     * Reads the digest of a {@code FOUND_COMMIT} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the digest
     */
    public static int decodeCommitDigest(byte[] body) {
        return LittleEndian.getInt(body, 4);
    }

    /** Encodes a {@code FOUND_ABORT}. */
    public static byte[] encodeAbort(int requestId) {
        byte[] out = new byte[ID_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        return out;
    }

    /**
     * Decodes a {@code FOUND_OK}: exactly a request id.
     *
     * @param body the body
     * @return the request id
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body of another size
     */
    public static int decodeOk(byte[] body) {
        if (body.length != ID_BYTES) {
            throw FrameCodec.corrupt("FOUND_OK of " + body.length + " bytes");
        }

        return LittleEndian.getInt(body, 0);
    }

    /** Encodes a {@code FOUND_OK}. Tests use it to play a server. */
    public static byte[] encodeOk(int requestId) {
        return encodeAbort(requestId);
    }

    /**
     * Reads the list of a {@code FOUND_PREPARE} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the voters, then the nodes
     */
    public static Prepared decodePrepare(byte[] body) {
        int count = body[5] & 0xFF;
        SettingsBlock s = SettingsBlock.decode(body, PREPARE_FIXED, "FOUND_PREPARE");
        int at = PREPARE_FIXED + SettingsBlock.BYTES;
        List<Node> nodes = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            int port = LittleEndian.getShort(body, at);
            int n = body[at + 2] & 0xFF;
            nodes.add(new Node(Names.text(body, at + NODE_FIXED, n), port));
            at += NODE_FIXED + n;
        }

        return new Prepared(body[4] & 0xFF, s, nodes);
    }

    /** A {@code FOUND_PREPARE} read back by a test. */
    public static final class Prepared {
        private final int voters;
        private final SettingsBlock settings;
        private final List<Node> nodes;

        Prepared(int voters, SettingsBlock settings, List<Node> nodes) {
            this.voters = voters;
            this.settings = settings;
            this.nodes = Collections.unmodifiableList(nodes);
        }

        public int voters() {
            return voters;
        }

        public SettingsBlock settings() {
            return settings;
        }

        public List<Node> nodes() {
            return nodes;
        }
    }
}
