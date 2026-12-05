package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The slice 6 codecs ({@code GROUP_LIST}, {@code GROUP_INFO} and its member rows) against frames made
 * by the server's C codecs, and the Java decoder refuses exactly what the C decoder refuses.
 */
class ClusterFramesTest {

    private static final FrameVectors VECTORS = FrameVectors.load();

    private static byte[] body(String name) {
        byte[] frame = VECTORS.frame(name);
        byte[] header = Arrays.copyOf(frame, Protocol.HEADER_BYTES);
        FrameHeader h = FrameCodec.decodeHeader(header);
        byte[] b = Arrays.copyOfRange(frame, Protocol.HEADER_BYTES, frame.length);
        FrameCodec.checkCrc(header, h, b);
        return b;
    }

    @Test
    void groupList() {
        assertArrayEquals(VECTORS.frame("group_list"),
            FrameCodec.encode(FrameType.GROUP_LIST, GroupListing.encodeRequest(47, 0x80000001L)));
    }

    @Test
    void groupInfo() {
        GroupListing g = GroupListing.decode(body("group_info"));
        assertEquals(47, g.requestId());
        assertEquals(3L, g.count());
        assertEquals(2L, g.index());
        assertEquals(0x8000000000000007L, g.clusterApplied());
        assertEquals(0x80000002, g.leader());
        assertEquals(0x80000003L, g.topicCount());
        assertEquals(0x8000000000000004L, g.txlogBytes());
        assertEquals(GroupListing.DEGRADED | GroupListing.HOSTED, g.flags());
        assertEquals("g1", g.name());
        assertEquals("z", g.zone());
        assertEquals(List.of("a", "bb"), g.tags());
        assertEquals(3, g.members().size());

        NodeRow a = g.members().get(0);
        assertEquals(5, a.id());
        assertTrue(a.voting());
        assertTrue(a.self());
        assertFalse(a.leader());
        assertFalse(a.readOnly());
        assertEquals(NodeRow.STATE_OK, a.state());
        assertEquals(7443, a.port());
        assertEquals(0L, a.reasons());
        assertEquals(0L, a.ageMs());
        assertEquals("n1", a.host());

        NodeRow b = g.members().get(1);
        assertEquals(0x80000002, b.id());
        assertTrue(b.voting());
        assertTrue(b.leader());
        assertTrue(b.readOnly());
        assertFalse(b.self());
        assertEquals(NodeRow.STATE_DEGRADED, b.state());
        assertEquals(0x8001, b.port());
        assertEquals(0x80000003L, b.reasons());
        assertEquals(1500L, b.ageMs());
        assertEquals("n2.example", b.host());

        NodeRow c = g.members().get(2);
        assertEquals(9, c.id());
        assertEquals(0, c.flags());
        assertEquals(NodeRow.STATE_UNKNOWN, c.state());
        assertEquals(1, c.port());
        assertEquals(NodeRow.AGE_NONE, c.ageMs());
        assertEquals("::1", c.host());

        // The encoder the fake servers use writes the same bytes.
        assertArrayEquals(VECTORS.frame("group_info"), FrameCodec.encode(FrameType.GROUP_INFO, g.encode()));
    }

    @Test
    void groupInfoPastTheEnd() {
        GroupListing g = GroupListing.decode(body("group_info_end"));
        assertEquals(48, g.requestId());
        assertEquals(3L, g.count());
        assertEquals(3L, g.index());
        assertEquals(9L, g.clusterApplied());
        assertEquals("", g.name());
        assertEquals("", g.zone());
        assertTrue(g.tags().isEmpty());
        assertTrue(g.members().isEmpty());
        assertArrayEquals(VECTORS.frame("group_info_end"), FrameCodec.encode(FrameType.GROUP_INFO, g.encode()));
    }

    @Test
    void groupInfoRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("group_info");
        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                GroupListing.decode(c.body);
            } else {
                assertThrows(ConnectionException.class, () -> GroupListing.decode(c.body), c.toString());
            }
        }
        // The vectors cover these cases at least: a vector set that lost one should fail here.
        for (String n : new String[] {"short", "head_only", "below_head", "trailing_byte", "reserved",
            "unknown_flags", "members_above_max", "members_above_rows", "members_below_rows", "tags_above_max",
            "zone_above_max", "name_above_max", "name_past_end", "tag_empty", "tag_above_max", "row_unknown_flags",
            "row_state", "row_state_254", "row_host_above_max", "row_host_past_end"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }
        assertTrue(cs.stream().anyMatch(c -> c.name.equals("valid") && c.cAccepts));
        assertTrue(cs.stream().anyMatch(c -> c.name.equals("end") && c.cAccepts));
    }
}
