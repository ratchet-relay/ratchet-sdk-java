package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code GROUP_LIST}: request id (4), group index (4). And its reply {@code GROUP_INFO}: request id
 * (4), group count (4), group index (4), cluster applied index (8), leader node id (4, 0 when
 * unknown), topic count (4), txlog bytes (8), flags (1), member count (1), tag count (1), zone length
 * (1), name length (2), reserved (2, zero), name, zone, then per tag a length (1, 1 to
 * {@link #TAG_MAX}) and its bytes, then the member rows ({@link NodeRow}; the leader bit marks the
 * leader of this group). An index past the end has no name, tags or rows. Unsigned 32-bit fields are
 * kept as {@code long}.
 */
public final class GroupListing {

    private static final int LIST_BYTES = 8;
    private static final int INFO_FIXED = 44;

    /** Flag bits of {@code GROUP_INFO}. */
    public static final int CLUSTER = 1;

    public static final int DEFAULT = 2;
    public static final int DEGRADED = 4;
    public static final int HOSTED = 8;

    /** The answering node leads the group and a leader transfer runs. */
    public static final int TRANSFER = 16;

    private static final int FLAGS = CLUSTER | DEFAULT | DEGRADED | HOSTED | TRANSFER;

    /** Limits of {@code GROUP_INFO}: members, zone bytes, tags, tag bytes. */
    public static final int MEMBERS_MAX = 16;

    public static final int ZONE_MAX = 64;
    public static final int TAGS_MAX = 8;
    public static final int TAG_MAX = 32;

    /** The most groups a cluster has: {@code max_groups} at most 256, and the cluster group. */
    public static final long COUNT_MAX = 257;

    private final int requestId;
    private final long count;
    private final long index;
    private final long clusterApplied;
    private final int leader;
    private final long topicCount;
    private final long txlogBytes;
    private final int flags;
    private final String name;
    private final String zone;
    private final List<String> tags;
    private final List<NodeRow> members;

    /**
     * Makes a {@code GROUP_INFO}. Tests use it to play a server.
     */
    public GroupListing(
            int requestId,
            long count,
            long index,
            long clusterApplied,
            int leader,
            long topicCount,
            long txlogBytes,
            int flags,
            String name,
            String zone,
            List<String> tags,
            List<NodeRow> members) {
        this.requestId = requestId;
        this.count = count;
        this.index = index;
        this.clusterApplied = clusterApplied;
        this.leader = leader;
        this.topicCount = topicCount;
        this.txlogBytes = txlogBytes;
        this.flags = flags;
        this.name = name;
        this.zone = zone;
        this.tags = Collections.unmodifiableList(new ArrayList<>(tags));
        this.members = Collections.unmodifiableList(new ArrayList<>(members));
    }

    /**
     * Encodes a {@code GROUP_LIST}.
     *
     * @param requestId the request id
     * @param index     the group index: 0 the cluster group, 1 the default group, then the others
     * @return the body
     */
    public static byte[] encodeRequest(int requestId, long index) {
        byte[] out = new byte[LIST_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) index);
        return out;
    }

    /**
     * Decodes a {@code GROUP_INFO} with the rules of the C decoder.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static GroupListing decode(byte[] body) {
        if (body.length < INFO_FIXED || LittleEndian.getShort(body, 42) != 0) {
            throw FrameCodec.corrupt(
                    "GROUP_INFO of " + body.length + " bytes or with reserved bytes set");
        }

        int flags = body[36] & 0xFF;
        int memberCount = body[37] & 0xFF;
        int tagCount = body[38] & 0xFF;
        int zoneLength = body[39] & 0xFF;
        int nameLength = LittleEndian.getShort(body, 40);

        if ((flags & ~FLAGS) != 0
                || memberCount > MEMBERS_MAX
                || tagCount > TAGS_MAX
                || zoneLength > ZONE_MAX
                || nameLength > Protocol.TOPIC_NAME_MAX
                || body.length - INFO_FIXED < nameLength + zoneLength) {
            throw FrameCodec.corrupt(
                    "GROUP_INFO with flags "
                            + flags
                            + ", "
                            + memberCount
                            + " members, "
                            + tagCount
                            + " tags, a zone of "
                            + zoneLength
                            + " bytes and a name of "
                            + nameLength
                            + " bytes");
        }

        int at = INFO_FIXED;
        String name = Names.text(body, at, nameLength);
        at += nameLength;
        String zone = Names.text(body, at, zoneLength);
        at += zoneLength;
        List<String> tags = new ArrayList<>(tagCount);

        for (int i = 0; i < tagCount; i++) {
            int n = at < body.length ? body[at] & 0xFF : -1;

            if (n < 1 || n > TAG_MAX || body.length - at - 1 < n) {
                throw FrameCodec.corrupt("GROUP_INFO with a tag of " + n + " bytes");
            }

            tags.add(Names.text(body, at + 1, n));
            at += 1 + n;
        }

        List<NodeRow> members = new ArrayList<>(memberCount);

        for (int i = 0; i < memberCount; i++) {
            NodeRow row = NodeRow.decode(body, at, NodeRow.GROUP_INFO_FLAGS, "GROUP_INFO");
            members.add(row);
            at += row.size();
        }

        if (at != body.length) {
            throw FrameCodec.corrupt(
                    "GROUP_INFO with " + (body.length - at) + " bytes after its members");
        }

        return new GroupListing(
                LittleEndian.getInt(body, 0),
                LittleEndian.getUnsignedInt(body, 4),
                LittleEndian.getUnsignedInt(body, 8),
                LittleEndian.getLong(body, 12),
                LittleEndian.getInt(body, 20),
                LittleEndian.getUnsignedInt(body, 24),
                LittleEndian.getLong(body, 28),
                flags,
                name,
                zone,
                tags,
                members);
    }

    /**
     * Encodes the {@code GROUP_INFO}. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] n = Names.bytes(name);
        byte[] z = Names.bytes(zone);
        int size = INFO_FIXED + n.length + z.length;

        for (String t : tags) {
            size += 1 + Names.bytes(t).length;
        }

        for (NodeRow r : members) {
            size += r.size();
        }

        byte[] out = new byte[size];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) count);
        LittleEndian.putInt(out, 8, (int) index);
        LittleEndian.putLong(out, 12, clusterApplied);
        LittleEndian.putInt(out, 20, leader);
        LittleEndian.putInt(out, 24, (int) topicCount);
        LittleEndian.putLong(out, 28, txlogBytes);
        out[36] = (byte) flags;
        out[37] = (byte) members.size();
        out[38] = (byte) tags.size();
        out[39] = (byte) z.length;
        LittleEndian.putShort(out, 40, n.length);
        int at = INFO_FIXED;
        System.arraycopy(n, 0, out, at, n.length);
        at += n.length;
        System.arraycopy(z, 0, out, at, z.length);
        at += z.length;

        for (String t : tags) {
            byte[] b = Names.bytes(t);
            out[at] = (byte) b.length;
            System.arraycopy(b, 0, out, at + 1, b.length);
            at += 1 + b.length;
        }

        for (NodeRow r : members) {
            at += r.encode(out, at);
        }

        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** The groups the answering node knows, the cluster group included. */
    public long count() {
        return count;
    }

    public long index() {
        return index;
    }

    public long clusterApplied() {
        return clusterApplied;
    }

    /** The leader node id; 0 when unknown. */
    public int leader() {
        return leader;
    }

    public long topicCount() {
        return topicCount;
    }

    public long txlogBytes() {
        return txlogBytes;
    }

    public int flags() {
        return flags;
    }

    /** The group name; empty for an index past the end. */
    public String name() {
        return name;
    }

    /** The zone filter; empty for none. */
    public String zone() {
        return zone;
    }

    /** The tag filters, unmodifiable. */
    public List<String> tags() {
        return tags;
    }

    /** The member rows, unmodifiable. */
    public List<NodeRow> members() {
        return members;
    }

    /**
     * Reads the index of a {@code GROUP_LIST} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the group index, unsigned
     */
    public static long decodeRequestIndex(byte[] body) {
        return LittleEndian.getUnsignedInt(body, 4);
    }
}
