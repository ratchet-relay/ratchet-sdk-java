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
 * The cluster codecs ({@code GROUP_LIST}, {@code GROUP_INFO} and its member rows; {@code NODE_LIST},
 * {@code NODE_LIST_OK} and its settings block; {@code HEALTH}, {@code HEALTH_OK}) against frames made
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

    @Test
    void health() {
        assertArrayEquals(VECTORS.frame("health"), FrameCodec.encode(FrameType.HEALTH,
            HealthFrames.encodeRequest(0x80000001)));
    }

    @Test
    void healthOk() {
        HealthFrames h = HealthFrames.decode(body("health_ok"));
        assertEquals(47, h.requestId());
        assertEquals(NodeRow.STATE_DEGRADED, h.state());
        assertEquals(0x80000003L, h.reasons());
        assertArrayEquals(VECTORS.frame("health_ok"), FrameCodec.encode(FrameType.HEALTH_OK, h.encode()));
    }

    @Test
    void healthOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("health_ok");
        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                HealthFrames.decode(c.body);
            } else {
                assertThrows(ConnectionException.class, () -> HealthFrames.decode(c.body), c.toString());
            }
        }
        for (String n : new String[] {"short", "long", "state_3", "state_255", "reserved_5", "reserved_6",
            "reserved_7"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }
        for (String n : new String[] {"valid", "unhealthy"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
    }

    @Test
    void nodeList() {
        assertArrayEquals(VECTORS.frame("node_list"), FrameCodec.encode(FrameType.NODE_LIST,
            NodeListing.encodeRequest(0x80000002)));
    }

    @Test
    void nodeListOk() {
        NodeListing l = NodeListing.decode(body("node_list_ok"));
        assertEquals(47, l.requestId());
        assertEquals(1048577L, l.settings().maxFrameBytes());
        assertEquals(1024, l.settings().maxInflightAppends());
        assertEquals(5, l.settings().minVoters());
        assertEquals(256, l.settings().maxGroups());
        assertEquals(3, l.nodes().size());

        NodeRow a = l.nodes().get(0);
        assertEquals(5, a.id());
        assertTrue(a.voting());
        assertTrue(a.self());
        assertFalse(a.leader());
        assertEquals(NodeRow.STATE_OK, a.state());
        assertEquals(7443, a.port());
        assertEquals(0L, a.ageMs());
        assertEquals("n1", a.host());

        NodeRow b = l.nodes().get(1);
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

        NodeRow c = l.nodes().get(2);
        assertEquals(9, c.id());
        assertEquals(0, c.flags());
        assertEquals(NodeRow.STATE_UNKNOWN, c.state());
        assertEquals(NodeRow.AGE_NONE, c.ageMs());
        assertEquals("::1", c.host());

        assertArrayEquals(VECTORS.frame("node_list_ok"), FrameCodec.encode(FrameType.NODE_LIST_OK, l.encode()));
    }

    @Test
    void nodeListOkEmptyWithDefaultSettings() {
        NodeListing l = NodeListing.decode(body("node_list_ok_empty"));
        assertEquals(48, l.requestId());
        assertTrue(l.nodes().isEmpty());
        assertEquals(SettingsBlock.MAX_FRAME_BYTES_DEFAULT, l.settings().maxFrameBytes());
        assertEquals(SettingsBlock.MAX_INFLIGHT_APPENDS_DEFAULT, l.settings().maxInflightAppends());
        assertEquals(SettingsBlock.MIN_VOTERS_DEFAULT, l.settings().minVoters());
        assertEquals(SettingsBlock.MAX_GROUPS_DEFAULT, l.settings().maxGroups());
        assertArrayEquals(VECTORS.frame("node_list_ok_empty"),
            FrameCodec.encode(FrameType.NODE_LIST_OK, l.encode()));
    }

    @Test
    void nodeListOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("node_list_ok");
        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                NodeListing.decode(c.body);
            } else {
                assertThrows(ConnectionException.class, () -> NodeListing.decode(c.body), c.toString());
            }
        }
        for (String n : new String[] {"short", "below_fixed", "fixed_only", "trailing_byte", "count_above_max",
            "count_above_rows", "count_below_rows", "settings_count_3", "settings_count_5", "settings_unknown_key",
            "settings_key_zero", "settings_repeated_key", "settings_below_min", "settings_above_max",
            "settings_min_voters_below_min", "settings_min_voters_above_max", "settings_top_bit",
            "row_unknown_flags", "row_state", "row_state_254", "row_host_above_max", "row_host_past_end"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }
        for (String n : new String[] {"valid", "settings_reordered", "empty"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
        // Keys in another order are read by key, not by place.
        FrameVectors.CheckVector reordered = cs.stream().filter(c -> c.name.equals("settings_reordered"))
            .findFirst().orElseThrow();
        SettingsBlock s = NodeListing.decode(reordered.body).settings();
        assertEquals(1048577L, s.maxFrameBytes());
        assertEquals(1024, s.maxInflightAppends());
    }
}
