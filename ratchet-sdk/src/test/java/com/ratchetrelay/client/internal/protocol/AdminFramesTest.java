package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The redirect, topic and ACL codecs against frames made by the server's C codecs: requests must
 * match byte for byte, replies must decode to the values the generator set.
 */
@ClientProtocol1
class AdminFramesTest {

    private static final FrameVectors VECTORS = FrameVectors.load();

    private static byte[] body(String name) {
        byte[] frame = VECTORS.frame(name);
        byte[] header = Arrays.copyOf(frame, Protocol.HEADER_BYTES);
        FrameHeader h = FrameCodec.decodeHeader(header);
        byte[] b = Arrays.copyOfRange(frame, Protocol.HEADER_BYTES, frame.length);
        FrameCodec.checkCrc(header, h, b);
        return b;
    }

    private static void sameFrame(String name, int type, byte[] body) {
        assertArrayEquals(VECTORS.frame(name), FrameCodec.encode(type, body), name);
    }

    @Test
    void redirect() {
        Redirect r = Redirect.decode(body("redirect"));
        assertEquals(0x01020304, r.requestId());
        assertEquals(0x1122334455667788L, r.term());
        assertEquals(7444, r.port());
        assertEquals("node2.example.org", r.host());
        sameFrame("redirect", FrameType.REDIRECT, r.encode());
        byte[] b = body("redirect");
        assertThrows(
                ConnectionException.class, () -> Redirect.decode(Arrays.copyOf(b, b.length - 1)));
        assertThrows(ConnectionException.class, () -> Redirect.decode(new byte[14]));
    }

    @Test
    void topicCreate() {
        sameFrame(
                "topic_create_full",
                FrameType.TOPIC_CREATE,
                TopicCreate.encode(
                        7,
                        "orders.v1",
                        3,
                        67108864L,
                        1048576L,
                        604800000L,
                        Protocol.ENC_ON,
                        "orders",
                        false,
                        Arrays.asList("rr_protobuf", "audit")));
        sameFrame(
                "topic_create_new_group",
                FrameType.TOPIC_CREATE,
                TopicCreate.encode(
                        8,
                        "t",
                        0,
                        0,
                        0,
                        Protocol.CREATE_RETENTION_FOREVER,
                        Protocol.ENC_OFF,
                        "g1",
                        true,
                        Collections.emptyList()));

        TopicCreate.Request full = TopicCreate.decodeRequest(body("topic_create_full"));
        assertEquals(7, full.requestId());
        assertEquals("orders.v1", full.name());
        assertEquals(3, full.partitions());
        assertEquals(67108864L, full.segmentBytes());
        assertEquals(1048576L, full.maxMessageBytes());
        assertEquals(604800000L, full.retentionMs());
        assertEquals(Protocol.ENC_ON, full.encryption());
        assertEquals("orders", full.group());
        assertFalse(full.newGroup());
        assertEquals(Arrays.asList("rr_protobuf", "audit"), full.extensions());
        TopicCreate.Request newGroup = TopicCreate.decodeRequest(body("topic_create_new_group"));
        assertEquals("t", newGroup.name());
        assertEquals("g1", newGroup.group());
        assertTrue(newGroup.newGroup());
        assertEquals(Protocol.CREATE_RETENTION_FOREVER, newGroup.retentionMs());
        assertTrue(newGroup.extensions().isEmpty());
        sameFrame(
                "topic_create_defaults",
                FrameType.TOPIC_CREATE,
                TopicCreate.encode(
                        9,
                        "t",
                        0,
                        0,
                        0,
                        Protocol.CREATE_RETENTION_DEFAULT,
                        Protocol.ENC_DEFAULT,
                        "",
                        false,
                        Collections.emptyList()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TopicCreate.encode(1, "t", 0, 0, 0, 0, 0, "", true, Collections.emptyList()));
    }

    @Test
    void topicCreateOk() {
        byte[] b = body("topic_create_ok");
        assertEquals(7, Protocol.requestId(b));
        assertEquals(0x80000001L, TopicCreate.decodeOkTopicId(b));
        sameFrame(
                "topic_create_ok",
                FrameType.TOPIC_CREATE_OK,
                TopicCreate.encodeOk(7, 0x80000001L, 42));
        assertThrows(ConnectionException.class, () -> TopicCreate.decodeOkTopicId(new byte[15]));
    }

    @Test
    void topicList() {
        sameFrame(
                "topic_list", FrameType.TOPIC_LIST, TopicListing.encodeRequest(10, 2, "orders.*"));
        sameFrame("topic_list_all", FrameType.TOPIC_LIST, TopicListing.encodeRequest(11, 0, ""));
        assertEquals(2L, TopicListing.decodeRequestIndex(body("topic_list")));
        assertEquals("orders.*", TopicListing.decodeRequestPattern(body("topic_list")));
        assertEquals("", TopicListing.decodeRequestPattern(body("topic_list_all")));
    }

    @Test
    void topicInfo() {
        TopicListing t = TopicListing.decode(body("topic_info"));
        assertEquals(10, t.requestId());
        assertEquals(5L, t.total());
        assertEquals(2L, t.index());
        assertEquals(0xFFFFFFFEL, t.topicId());
        assertEquals(3L, t.partitions());
        assertEquals(0xFFFFFFFFL, t.maxMessageBytes());
        assertEquals(0x8000000000000001L, t.segmentBytes());
        assertEquals(604800000L, t.retentionMs());
        assertEquals(0x123456789L, t.messages());
        assertTrue(t.encrypted());
        assertEquals(0x80000000L, t.settingsVersion());
        assertEquals(2L, t.extensionVersion());
        assertEquals("orders.v1", t.name());
        assertEquals("orders-eu", t.group());
        assertEquals(Arrays.asList("rr_protobuf", "audit"), t.extensions());
        sameFrame("topic_info", FrameType.TOPIC_INFO, t.encode());

        TopicListing end = TopicListing.decode(body("topic_info_end"));
        assertEquals(0L, end.total());
        assertEquals(0L, end.topicId());
        assertEquals("", end.name());
        assertEquals("", end.group());
        assertTrue(end.extensions().isEmpty());
    }

    @Test
    void topicInfoRefusesWhatCRefuses() {
        byte[] good = body("topic_info");
        byte[] encrypted2 = good.clone();
        encrypted2[48] = 2;
        assertThrows(ConnectionException.class, () -> TopicListing.decode(encrypted2));
        assertThrows(
                ConnectionException.class,
                () -> TopicListing.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(
                ConnectionException.class,
                () -> TopicListing.decode(Arrays.copyOf(good, good.length - 1)));
        byte[] badName = good.clone();
        badName[good.length - 1] =
                (byte) 'X'; // "audit" becomes "audiX": an uppercase byte in an extension name
        assertThrows(ConnectionException.class, () -> TopicListing.decode(badName));
        byte[] nineExts = good.clone();
        nineExts[49] = 9;
        assertThrows(ConnectionException.class, () -> TopicListing.decode(nineExts));

        List<FrameVectors.CheckVector> cs = VECTORS.checks("topic_info");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                TopicListing.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> TopicListing.decode(c.body), c.toString());
            }
        }

        for (String n : new String[] {"group_256", "group_past_end", "old_layout"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        for (String n : new String[] {"valid", "group_255", "group_empty"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }

        assertEquals(
                255,
                TopicListing.decode(
                                cs.stream()
                                        .filter(c -> c.name.equals("group_255"))
                                        .findFirst()
                                        .orElseThrow(AssertionError::new)
                                        .body)
                        .group()
                        .length());
    }

    @Test
    void topicDrop() {
        sameFrame(
                "topic_drop",
                FrameType.TOPIC_DROP,
                TopicDrop.encodeRequest(12, "orders.v1", false));
        sameFrame(
                "topic_drop_dry",
                FrameType.TOPIC_DROP,
                TopicDrop.encodeRequest(13, "orders.v1", true));
    }

    @Test
    void topicDropOk() {
        TopicDrop d = TopicDrop.decode(body("topic_drop_ok"));
        assertEquals(12, d.requestId());
        assertFalse(d.dryRun());
        assertFalse(d.notHosted());
        assertEquals(99L, d.logIndex());
        assertEquals(0x80000001L, d.topicId());
        assertEquals(3L, d.partitions());
        assertEquals(1000L, d.messages());
        assertEquals(0x100000000L, d.bytes());
        assertEquals(4L, d.aclRules());
        assertEquals(5L, d.activeConsumers());
        assertEquals(6L, d.cursors());
        assertEquals(7L, d.stagedTransactions());
        assertEquals(0xFFFFFFFFL, d.preparedTransactions());
        assertEquals(123456789L, d.groupBytes());
        assertEquals("orders", d.group());
        sameFrame("topic_drop_ok", FrameType.TOPIC_DROP_OK, d.encode());

        TopicDrop dry = TopicDrop.decode(body("topic_drop_ok_dry"));
        assertTrue(dry.dryRun());
        assertEquals("", dry.group());
        assertEquals(0L, dry.groupBytes());
        sameFrame("topic_drop_ok_dry", FrameType.TOPIC_DROP_OK, dry.encode());

        byte[] bytesNoGroup = body("topic_drop_ok_dry");
        bytesNoGroup[60] = 1;
        assertThrows(ConnectionException.class, () -> TopicDrop.decode(bytesNoGroup));
        byte[] flag = body("topic_drop_ok_dry");
        flag[4] = 4;
        assertThrows(ConnectionException.class, () -> TopicDrop.decode(flag));

        TopicDrop notHosted = TopicDrop.decode(body("topic_drop_ok_not_hosted"));
        assertTrue(notHosted.notHosted());
        assertFalse(notHosted.dryRun());
        assertEquals(0x80000001L, notHosted.topicId());
        assertEquals(3L, notHosted.partitions());
        assertEquals(4L, notHosted.aclRules());
        assertEquals(0L, notHosted.messages());
        assertEquals("orders", notHosted.group());
        sameFrame("topic_drop_ok_not_hosted", FrameType.TOPIC_DROP_OK, notHosted.encode());

        List<FrameVectors.CheckVector> cs = VECTORS.checks("topic_drop_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                TopicDrop.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> TopicDrop.decode(c.body), c.toString());
            }
        }

        for (String n : new String[] {"not_hosted", "dry_not_hosted", "dry"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }

        for (String n : new String[] {"flag_4", "flag_top"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }
    }

    @Test
    void aclChange() {
        List<AclFrames.Row> rows =
                Arrays.asList(
                        new AclFrames.Row(
                                Protocol.ACL_OP_ADD,
                                Protocol.ACL_PUBLISH | Protocol.ACL_CONSUME,
                                "spiffe://example.org/app/*",
                                "orders.*"),
                        new AclFrames.Row(
                                Protocol.ACL_OP_REMOVE,
                                Protocol.ACL_ADMIN | Protocol.ACL_MONITOR,
                                "spiffe://example.org/ops",
                                "*"),
                        new AclFrames.Row(
                                Protocol.ACL_OP_REMOVE_PRINCIPAL,
                                0,
                                "spiffe://example.org/old",
                                ""));
        sameFrame(
                "acl_change",
                FrameType.ACL_CHANGE,
                AclFrames.encodeChange(14, 0x0102030405060708L, rows));
        AclFrames.Change change = AclFrames.decodeChange(body("acl_change"));
        assertEquals(14, change.requestId());
        assertEquals(0x0102030405060708L, change.expectedVersion());
        assertEquals(rows.size(), change.rows().size());

        for (int i = 0; i < rows.size(); i++) {
            assertEquals(rows.get(i).toString(), change.rows().get(i).toString());
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> AclFrames.encodeChange(1, 0, Collections.<AclFrames.Row>emptyList()));
    }

    @Test
    void aclOk() {
        byte[] b = body("acl_ok");
        assertEquals(14, Protocol.requestId(b));
        assertEquals(0x8000000000000002L, AclFrames.decodeOkVersion(b));
        sameFrame("acl_ok", FrameType.ACL_OK, AclFrames.encodeOk(14, 0x8000000000000002L, 77));
    }

    @Test
    void aclList() {
        sameFrame(
                "acl_list",
                FrameType.ACL_LIST,
                AclFrames.encodeList(15, 1, "spiffe://example.org/ops"));
        sameFrame("acl_list_all", FrameType.ACL_LIST, AclFrames.encodeList(16, 0, ""));
    }

    @Test
    void aclRule() {
        AclFrames.Rule r = AclFrames.Rule.decode(body("acl_rule"));
        assertEquals(15, r.requestId());
        assertEquals(9L, r.version());
        assertEquals(3L, r.total());
        assertEquals(1L, r.index());
        assertEquals(15, r.actions());
        assertEquals("spiffe://example.org/ops", r.principal());
        assertEquals("*", r.topic());
        sameFrame("acl_rule", FrameType.ACL_RULE, r.encode());

        AclFrames.Rule end = AclFrames.Rule.decode(body("acl_rule_end"));
        assertEquals(0L, end.total());
        assertEquals(0, end.actions());
        assertEquals("", end.principal());

        byte[] reserved = body("acl_rule");
        reserved[21] = 1;
        assertThrows(ConnectionException.class, () -> AclFrames.Rule.decode(reserved));
    }

    @Test
    void wireCodesRoundTrip() {
        for (ErrorCode c : ErrorCode.values()) {
            if (c != ErrorCode.UNKNOWN) {
                assertEquals(c, WireErrorCodes.fromWire(WireErrorCodes.toWire(c)));
            }
        }

        assertEquals(
                VECTORS.errorCodes.get("BUSY").intValue(), WireErrorCodes.toWire(ErrorCode.BUSY));
    }

    @Test
    void namesFollowTheServerRules() {
        Names.topicName("t", "Orders.v1_x-2");
        Names.topicName("t", "a" + "b".repeat(254));

        for (String bad : new String[] {"", ".x", "__x", "a b", "a*", "é", "a".repeat(256)}) {
            assertThrows(IllegalArgumentException.class, () -> Names.topicName("t", bad), bad);
        }

        Names.topicPattern("orders.*");
        Names.topicPattern("*");
        Names.principalPattern("spiffe://example.org/app/*");

        for (String bad : new String[] {"", "a*b", "a b", "a\tb", "x".repeat(257)}) {
            assertThrows(IllegalArgumentException.class, () -> Names.topicPattern(bad), bad);
        }

        assertThrows(
                IllegalArgumentException.class, () -> Names.principalPattern("x".repeat(2049)));
        Names.extensionName("rr_protobuf2");

        for (String bad : new String[] {"", "Rr", "rr-x", "x".repeat(64)}) {
            assertThrows(IllegalArgumentException.class, () -> Names.extensionName(bad), bad);
        }
    }
}
