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
 * {@code NODE_LIST_OK} and its settings block; {@code HEALTH}, {@code HEALTH_OK}; the FOUND, MEMBER
 * and SETTING frames) against frames made by the server's C codecs, and the Java decoder refuses
 * exactly what the C decoder refuses.
 */
@ClientProtocol1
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
        assertArrayEquals(
                VECTORS.frame("group_list"),
                FrameCodec.encode(
                        FrameType.GROUP_LIST, GroupListing.encodeRequest(47, 0x80000001L)));
        assertEquals(0x80000001L, GroupListing.decodeRequestIndex(body("group_list")));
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
        assertArrayEquals(
                VECTORS.frame("group_info"), FrameCodec.encode(FrameType.GROUP_INFO, g.encode()));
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
        assertArrayEquals(
                VECTORS.frame("group_info_end"),
                FrameCodec.encode(FrameType.GROUP_INFO, g.encode()));
    }

    @Test
    void groupInfoRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("group_info");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                GroupListing.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> GroupListing.decode(c.body), c.toString());
            }
        }

        // The vectors cover these cases at least: a vector set that lost one should fail here.
        for (String n :
                new String[] {
                    "short",
                    "head_only",
                    "below_head",
                    "trailing_byte",
                    "reserved",
                    "unknown_flags",
                    "members_above_max",
                    "members_above_rows",
                    "members_below_rows",
                    "tags_above_max",
                    "zone_above_max",
                    "name_above_max",
                    "name_past_end",
                    "tag_empty",
                    "tag_above_max",
                    "row_unknown_flags",
                    "row_state",
                    "row_state_254",
                    "row_host_above_max",
                    "row_host_past_end"
                }) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        assertTrue(cs.stream().anyMatch(c -> c.name.equals("valid") && c.cAccepts));
        assertTrue(cs.stream().anyMatch(c -> c.name.equals("end") && c.cAccepts));
        // The row check is shared with NODE_LIST_OK, so a member row may carry FOUNDED here too.
        assertTrue(cs.stream().anyMatch(c -> c.name.equals("row_founded") && c.cAccepts));
        // A row flag of GROUP_INFO alone: the first member reported the group as not open.
        FrameVectors.CheckVector notOpen =
                cs.stream()
                        .filter(c -> c.name.equals("row_group_not_open"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(notOpen.cAccepts);
        List<NodeRow> rows = GroupListing.decode(notOpen.body).members();
        assertTrue(rows.get(0).groupNotOpen());
        assertFalse(rows.get(1).groupNotOpen());
        FrameVectors.CheckVector transfer =
                cs.stream().filter(c -> c.name.equals("transfer_flag")).findFirst().orElseThrow();
        assertTrue(transfer.cAccepts);
        assertEquals(
                GroupListing.HOSTED | GroupListing.TRANSFER,
                GroupListing.decode(transfer.body).flags());
    }

    @Test
    void health() {
        assertArrayEquals(
                VECTORS.frame("health"),
                FrameCodec.encode(FrameType.HEALTH, HealthFrames.encodeRequest(0x80000001)));
    }

    @Test
    void healthOk() {
        HealthFrames h = HealthFrames.decode(body("health_ok"));
        assertEquals(47, h.requestId());
        assertEquals(NodeRow.STATE_DEGRADED, h.state());
        assertEquals(0x80000003L, h.reasons());
        assertArrayEquals(
                VECTORS.frame("health_ok"), FrameCodec.encode(FrameType.HEALTH_OK, h.encode()));
    }

    @Test
    void healthOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("health_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                HealthFrames.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> HealthFrames.decode(c.body), c.toString());
            }
        }

        for (String n :
                new String[] {
                    "short",
                    "long",
                    "state_3",
                    "state_255",
                    "reserved_5",
                    "reserved_6",
                    "reserved_7"
                }) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"valid", "unhealthy"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
    }

    @Test
    void nodeList() {
        assertArrayEquals(
                VECTORS.frame("node_list"),
                FrameCodec.encode(FrameType.NODE_LIST, NodeListing.encodeRequest(0x80000002)));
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

        assertArrayEquals(
                VECTORS.frame("node_list_ok"),
                FrameCodec.encode(FrameType.NODE_LIST_OK, l.encode()));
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
        assertArrayEquals(
                VECTORS.frame("node_list_ok_empty"),
                FrameCodec.encode(FrameType.NODE_LIST_OK, l.encode()));
    }

    @Test
    void nodeListOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("node_list_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                NodeListing.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> NodeListing.decode(c.body), c.toString());
            }
        }

        for (String n :
                new String[] {
                    "short",
                    "below_fixed",
                    "fixed_only",
                    "trailing_byte",
                    "count_above_max",
                    "count_above_rows",
                    "count_below_rows",
                    "settings_count_3",
                    "settings_count_5",
                    "settings_unknown_key",
                    "settings_key_zero",
                    "settings_repeated_key",
                    "settings_below_min",
                    "settings_above_max",
                    "settings_min_voters_below_min",
                    "settings_min_voters_above_max",
                    "settings_top_bit",
                    "row_group_not_open",
                    "row_unknown_flags",
                    "row_state",
                    "row_state_254",
                    "row_host_above_max",
                    "row_host_past_end"
                }) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"valid", "settings_reordered", "empty", "row_founded"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }

        FrameVectors.CheckVector founded =
                cs.stream().filter(c -> c.name.equals("row_founded")).findFirst().orElseThrow();
        NodeRow self = NodeListing.decode(founded.body).nodes().get(0);
        assertTrue(self.self());
        assertTrue(self.founded());

        // Keys in another order are read by key, not by place.
        FrameVectors.CheckVector reordered =
                cs.stream()
                        .filter(c -> c.name.equals("settings_reordered"))
                        .findFirst()
                        .orElseThrow();
        SettingsBlock s = NodeListing.decode(reordered.body).settings();
        assertEquals(1048577L, s.maxFrameBytes());
        assertEquals(1024, s.maxInflightAppends());
    }

    private static List<FoundFrames.Node> foundNodes() {
        return List.of(
                new FoundFrames.Node("n1.example", 7443),
                new FoundFrames.Node("n2.example", 0x8001),
                new FoundFrames.Node("::1", 1),
                new FoundFrames.Node("a_b-c.d", 65535));
    }

    @Test
    void foundPrepare() {
        byte[] body =
                FoundFrames.encodePrepare(
                        47, 3, new SettingsBlock(1048577, 1024, 2, 256), foundNodes());
        assertArrayEquals(
                VECTORS.frame("found_prepare"), FrameCodec.encode(FrameType.FOUND_PREPARE, body));
        FoundFrames.Prepared p = FoundFrames.decodePrepare(body);
        assertEquals(3, p.voters());
        assertEquals(4, p.nodes().size());
        assertEquals("::1", p.nodes().get(2).host());
        assertEquals(0x8001, p.nodes().get(1).port());
        assertEquals(2, p.settings().minVoters());
    }

    @Test
    void foundCommitCarriesTheDigestOfC() {
        // The vector's digest was computed by rr_net_found_digest over the prepare vector's body.
        int digest = FoundFrames.digest(body("found_prepare"));
        assertArrayEquals(
                VECTORS.frame("found_commit"),
                FrameCodec.encode(FrameType.FOUND_COMMIT, FoundFrames.encodeCommit(48, digest)));
        assertEquals(digest, FoundFrames.decodeCommitDigest(body("found_commit")));
        // The request id is not in the digest: every node gets the same one.
        assertEquals(
                digest,
                FoundFrames.digest(
                        FoundFrames.encodePrepare(
                                9, 3, new SettingsBlock(1048577, 1024, 2, 256), foundNodes())));
    }

    @Test
    void foundAbortAndOk() {
        assertArrayEquals(
                VECTORS.frame("found_abort"),
                FrameCodec.encode(FrameType.FOUND_ABORT, FoundFrames.encodeAbort(0x80000001)));
        assertArrayEquals(
                VECTORS.frame("found_ok"),
                FrameCodec.encode(FrameType.FOUND_OK, FoundFrames.encodeOk(0x80000002)));
        assertEquals(0x80000002, FoundFrames.decodeOk(body("found_ok")));
    }

    @Test
    void foundOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("found_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                FoundFrames.decodeOk(c.body);
            } else {
                assertThrows(
                        ConnectionException.class,
                        () -> FoundFrames.decodeOk(c.body),
                        c.toString());
            }
        }

        for (String n : new String[] {"short", "long"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        assertTrue(cs.stream().anyMatch(c -> c.name.equals("valid") && c.cAccepts));
    }

    @Test
    void memberRequests() {
        assertArrayEquals(
                VECTORS.frame("member_add"),
                FrameCodec.encode(
                        FrameType.MEMBER_ADD, MemberFrames.encodeAdd(49, "::1", 65535, true)));
        assertArrayEquals(
                VECTORS.frame("member_add_voter"),
                FrameCodec.encode(
                        FrameType.MEMBER_ADD,
                        MemberFrames.encodeAdd(0x80000003, "aZ09.-:_", 1, false)));
        assertArrayEquals(
                VECTORS.frame("member_promote"),
                FrameCodec.encode(
                        FrameType.MEMBER_PROMOTE,
                        MemberFrames.encodeChange(50, "n1.example", 7443)));
        assertArrayEquals(
                VECTORS.frame("member_remove"),
                FrameCodec.encode(
                        FrameType.MEMBER_REMOVE,
                        MemberFrames.encodeChange(51, "n2.example", 0x8001)));

        MemberFrames.Request add =
                MemberFrames.decodeRequest(FrameType.MEMBER_ADD, body("member_add"));
        assertEquals(49, add.requestId());
        assertEquals("::1", add.host());
        assertEquals(65535, add.port());
        assertTrue(add.readOnly());
        MemberFrames.Request remove =
                MemberFrames.decodeRequest(FrameType.MEMBER_REMOVE, body("member_remove"));
        assertEquals("n2.example", remove.host());
        assertEquals(0x8001, remove.port());
        assertFalse(remove.readOnly());
    }

    @Test
    void memberOk() {
        assertArrayEquals(
                VECTORS.frame("member_ok"),
                FrameCodec.encode(
                        FrameType.MEMBER_OK, MemberFrames.encodeOk(0x80000004, Integer.MAX_VALUE)));
        assertEquals(Integer.MAX_VALUE, MemberFrames.decodeOk(body("member_ok")));
    }

    @Test
    void memberOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("member_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                MemberFrames.decodeOk(c.body);
            } else {
                assertThrows(
                        ConnectionException.class,
                        () -> MemberFrames.decodeOk(c.body),
                        c.toString());
            }
        }

        for (String n : new String[] {"short", "long", "id_zero", "id_top_bit", "id_minus_one"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"valid", "id_one"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
    }

    @Test
    void leaderTransfer() {
        assertArrayEquals(
                VECTORS.frame("leader_transfer"),
                FrameCodec.encode(
                        FrameType.LEADER_TRANSFER,
                        LeaderFrames.encodeTransfer(55, "g1", "::1", 65535)));
        assertArrayEquals(
                VECTORS.frame("leader_transfer_pick"),
                FrameCodec.encode(
                        FrameType.LEADER_TRANSFER,
                        LeaderFrames.encodeTransfer(0x80000007, "cluster", null, 7443)));
        byte[] b = body("leader_transfer");
        assertEquals("g1", LeaderFrames.group(b));
        assertEquals("::1", LeaderFrames.host(b));
        assertEquals(65535, LeaderFrames.port(b));
        byte[] pick = body("leader_transfer_pick");
        assertEquals("cluster", LeaderFrames.group(pick));
        assertEquals("", LeaderFrames.host(pick));
        assertEquals(0, LeaderFrames.port(pick));
    }

    @Test
    void leaderTransferOk() {
        assertArrayEquals(
                VECTORS.frame("leader_transfer_ok"),
                FrameCodec.encode(
                        FrameType.LEADER_TRANSFER_OK,
                        LeaderFrames.encodeOk(0x80000008, Integer.MAX_VALUE, 0x8000000000000009L)));
        LeaderFrames.Started s = LeaderFrames.decodeOk(body("leader_transfer_ok"));
        assertEquals(0x80000008, s.requestId());
        assertEquals(Integer.MAX_VALUE, s.target());
        assertEquals(0x8000000000000009L, s.term());
    }

    @Test
    void leaderTransferOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("leader_transfer_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                LeaderFrames.decodeOk(c.body);
            } else {
                assertThrows(
                        ConnectionException.class,
                        () -> LeaderFrames.decodeOk(c.body),
                        c.toString());
            }
        }

        for (String n : new String[] {"short", "long", "id_zero", "id_top_bit"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"valid", "id_one"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
    }

    @Test
    void settingSetAndOk() {
        assertArrayEquals(
                VECTORS.frame("setting_set"),
                FrameCodec.encode(
                        FrameType.SETTING_SET,
                        SettingFrames.encodeSet(
                                53, SettingsBlock.MAX_FRAME_BYTES, 0x8000000000000001L)));
        assertArrayEquals(
                VECTORS.frame("setting_set_min_voters"),
                FrameCodec.encode(
                        FrameType.SETTING_SET,
                        SettingFrames.encodeSet(0x80000005, SettingsBlock.MIN_VOTERS, 5)));
        assertEquals(SettingsBlock.MIN_VOTERS, SettingFrames.key(body("setting_set_min_voters")));
        assertEquals(5L, SettingFrames.value(body("setting_set_min_voters")));

        assertArrayEquals(
                VECTORS.frame("setting_ok"),
                FrameCodec.encode(FrameType.SETTING_OK, SettingFrames.encodeOk(54, true)));
        assertArrayEquals(
                VECTORS.frame("setting_ok_now"),
                FrameCodec.encode(FrameType.SETTING_OK, SettingFrames.encodeOk(0x80000006, false)));
        assertTrue(SettingFrames.decodeOk(body("setting_ok")));
        assertFalse(SettingFrames.decodeOk(body("setting_ok_now")));
    }

    @Test
    void settingOkRefusesWhatCRefuses() {
        List<FrameVectors.CheckVector> cs = VECTORS.checks("setting_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                SettingFrames.decodeOk(c.body);
            } else {
                assertThrows(
                        ConnectionException.class,
                        () -> SettingFrames.decodeOk(c.body),
                        c.toString());
            }
        }

        for (String n : new String[] {"short", "long", "flag_2", "flag_top"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"no_flag", "restart"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }
    }

    @Test
    void memberHostsFollowTheServerRule() {
        assertEquals("a_b-c.d:9", Names.memberHost("a_b-c.d:9"));
        assertEquals("::1", Names.memberHost("::1"));

        for (String bad :
                new String[] {"", "h*st", "h st", "[::1]", "caf\u00e9", "x".repeat(254)}) {
            assertThrows(IllegalArgumentException.class, () -> Names.memberHost(bad), bad);
        }

        assertEquals(253, Names.memberHost("x".repeat(253)).length());
    }
}
