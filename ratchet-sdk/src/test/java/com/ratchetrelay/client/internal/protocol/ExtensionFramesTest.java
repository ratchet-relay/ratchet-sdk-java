package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The slice 4 codecs (topic alter, extension change, extension ops, sample) against frames made by
 * the server's C codecs: requests must match byte for byte, replies must decode to the values the
 * generator set, and the Java decoders refuse what the C decoders refuse.
 */
@ClientProtocol1
class ExtensionFramesTest {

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
    void topicAlter() {
        sameFrame(
                "topic_alter_all",
                FrameType.TOPIC_ALTER,
                TopicAlter.encodeRequest(
                        30,
                        "orders.v1",
                        false,
                        TopicAlter.MASK_ALL,
                        0x80000003L,
                        0xFFFFFFFFL,
                        0x123456789L,
                        604800000L));
        sameFrame(
                "topic_alter_forever_dry",
                FrameType.TOPIC_ALTER,
                TopicAlter.encodeRequest(31, "t", true, TopicAlter.RETENTION, 7, 0, 0, 0));

        TopicAlter.Request all = TopicAlter.decodeRequest(body("topic_alter_all"));
        assertEquals(30, all.requestId());
        assertEquals("orders.v1", all.name());
        assertFalse(all.dryRun());
        assertTrue(all.confirmReduction());
        assertEquals(TopicAlter.MASK_ALL, all.mask());
        assertEquals(0x80000003L, all.expectedVersion());
        assertEquals(0xFFFFFFFFL, all.maxMessageBytes());
        assertEquals(0x123456789L, all.segmentBytes());
        assertEquals(604800000L, all.retentionMs());
        TopicAlter.Request forever = TopicAlter.decodeRequest(body("topic_alter_forever_dry"));
        assertTrue(forever.dryRun());
        assertTrue(forever.confirmReduction());
        assertEquals(TopicAlter.RETENTION, forever.mask());
        assertEquals(0L, forever.retentionMs());
        assertThrows(
                IllegalArgumentException.class,
                () -> TopicAlter.encodeRequest(1, "t", false, 0, 1, 0, 0, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> TopicAlter.encodeRequest(1, "t", false, TopicAlter.RETENTION, 1, 5, 0, 0));
    }

    @Test
    void topicAlterOk() {
        TopicAlter a = TopicAlter.decode(body("topic_alter_ok"));
        assertEquals(30, a.requestId());
        assertFalse(a.dryRun());
        assertFalse(a.notHosted());
        assertEquals(0x0102030405060708L, a.logIndex());
        assertEquals(0x80000001L, a.topicId());
        assertEquals(0x80000004L, a.settingsVersion());
        assertEquals(TopicAlter.RETENTION | TopicAlter.SEGMENT, a.changed());
        assertEquals(TopicAlter.RETENTION, a.reductions());
        assertEquals(0L, a.oldRetentionMs());
        assertEquals(604800000L, a.newRetentionMs());
        assertEquals(1048576L, a.oldMaxMessageBytes());
        assertEquals(0xFFFFFFFFL, a.newMaxMessageBytes());
        assertEquals(67108864L, a.oldSegmentBytes());
        assertEquals(0x123456789L, a.newSegmentBytes());
        assertEquals(0x80000005L, a.removedFiles());
        assertEquals(0x100000000L, a.removedBytes());
        assertEquals(12345L, a.removedMessages());
        sameFrame("topic_alter_ok", FrameType.TOPIC_ALTER_OK, a.encode());

        TopicAlter dry = TopicAlter.decode(body("topic_alter_ok_dry"));
        assertTrue(dry.dryRun());
        assertEquals(0, dry.changed());
        sameFrame("topic_alter_ok_dry", FrameType.TOPIC_ALTER_OK, dry.encode());

        byte[] flag = body("topic_alter_ok");
        flag[4] = 2;
        assertThrows(ConnectionException.class, () -> TopicAlter.decode(flag));
        byte[] mask = body("topic_alter_ok");
        mask[24] = 8;
        assertThrows(ConnectionException.class, () -> TopicAlter.decode(mask));

        TopicAlter notHosted = TopicAlter.decode(body("topic_alter_ok_not_hosted"));
        assertTrue(notHosted.notHosted());
        assertFalse(notHosted.dryRun());
        assertEquals(TopicAlter.RETENTION, notHosted.reductions());
        assertEquals(604800000L, notHosted.newRetentionMs());
        assertEquals(0L, notHosted.removedFiles());
        assertEquals(0L, notHosted.removedBytes());
        assertEquals(0L, notHosted.removedMessages());
        sameFrame("topic_alter_ok_not_hosted", FrameType.TOPIC_ALTER_OK, notHosted.encode());

        List<FrameVectors.CheckVector> cs = VECTORS.checks("topic_alter_ok");

        for (FrameVectors.CheckVector c : cs) {
            if (c.cAccepts) {
                TopicAlter.decode(c.body);
            } else {
                assertThrows(
                        ConnectionException.class, () -> TopicAlter.decode(c.body), c.toString());
            }
        }

        for (String n : new String[] {"not_hosted", "dry_not_hosted", "dry"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && c.cAccepts), n);
        }

        for (String n : new String[] {"flag_2", "flag_8", "flag_top"}) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }

        byte[] reserved = body("topic_alter_ok");
        reserved[76] = 1;
        assertThrows(ConnectionException.class, () -> TopicAlter.decode(reserved));
        assertThrows(
                ConnectionException.class,
                () -> TopicAlter.decode(Arrays.copyOf(body("topic_alter_ok"), 95)));
    }

    @Test
    void topicExt() {
        sameFrame(
                "topic_ext",
                FrameType.TOPIC_EXT,
                TopicExt.encodeRequest(
                        32,
                        "orders.v1",
                        false,
                        0x80000002L,
                        Arrays.asList("rr_protobuf", "audit"),
                        Collections.singletonList("old")));
        sameFrame(
                "topic_ext_disable_dry",
                FrameType.TOPIC_EXT,
                TopicExt.encodeRequest(
                        33,
                        "t",
                        true,
                        1,
                        Collections.emptyList(),
                        Collections.singletonList("audit")));

        TopicExt.Request change = TopicExt.decodeRequest(body("topic_ext"));
        assertEquals(32, change.requestId());
        assertEquals("orders.v1", change.name());
        assertFalse(change.dryRun());
        assertEquals(0x80000002L, change.expectedVersion());
        assertEquals(Arrays.asList("rr_protobuf", "audit"), change.enable());
        assertEquals(Collections.singletonList("old"), change.disable());
        TopicExt.Request dry = TopicExt.decodeRequest(body("topic_ext_disable_dry"));
        assertTrue(dry.dryRun());
        assertTrue(dry.enable().isEmpty());
        assertEquals(Collections.singletonList("audit"), dry.disable());
        List<String> none = Collections.emptyList();
        assertThrows(
                IllegalArgumentException.class,
                () -> TopicExt.encodeRequest(1, "t", false, 1, none, none));
        List<String> a = Collections.singletonList("a");
        assertThrows(
                IllegalArgumentException.class,
                () -> TopicExt.encodeRequest(1, "t", false, 1, a, a));
    }

    @Test
    void topicExtOk() {
        TopicExt e = TopicExt.decode(body("topic_ext_ok"));
        assertEquals(32, e.requestId());
        assertFalse(e.dryRun());
        assertEquals(0x1122334455667788L, e.logIndex());
        assertEquals(0x80000001L, e.topicId());
        assertEquals(0x80000003L, e.extensionVersion());
        assertEquals(2L, e.added());
        assertEquals(1L, e.removed());
        assertEquals(0x80000004L, e.enabled());
        sameFrame("topic_ext_ok", FrameType.TOPIC_EXT_OK, e.encode());

        TopicExt dry = TopicExt.decode(body("topic_ext_ok_dry"));
        assertTrue(dry.dryRun());
        assertEquals(0L, dry.logIndex());
        sameFrame("topic_ext_ok_dry", FrameType.TOPIC_EXT_OK, dry.encode());

        byte[] flag = body("topic_ext_ok");
        flag[4] = 2;
        assertThrows(ConnectionException.class, () -> TopicExt.decode(flag));
        byte[] reserved = body("topic_ext_ok");
        reserved[36] = 1;
        assertThrows(ConnectionException.class, () -> TopicExt.decode(reserved));
    }

    @Test
    void extCommand() {
        sameFrame(
                "ext_command",
                FrameType.EXT_COMMAND,
                ExtCommand.encodeRequest(
                        34, "rr_protobuf", "show", "orders.v1", new byte[] {1, 0, 0, 0}));
        sameFrame(
                "ext_command_global",
                FrameType.EXT_COMMAND,
                ExtCommand.encodeRequest(35, "audit", "stats_2", "", new byte[0]));
        ExtCommand.Request r = ExtCommand.decodeRequest(body("ext_command"));
        assertEquals("rr_protobuf", r.extension());
        assertEquals("show", r.op());
        assertEquals("orders.v1", r.topic());
        assertArrayEquals(new byte[] {1, 0, 0, 0}, r.body());
        assertThrows(IllegalArgumentException.class, () -> ExtCommand.opName("Show"));
        assertThrows(IllegalArgumentException.class, () -> ExtCommand.opName(""));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExtCommand.opName("a234567890123456789012345678901x"));
        assertEquals(
                "a23456789012345678901234567890x",
                ExtCommand.opName("a23456789012345678901234567890x"));
    }

    @Test
    void extCommandOk() {
        ExtCommand ok = ExtCommand.decode(body("ext_command_ok"));
        assertEquals(34, ok.requestId());
        assertEquals(0L, ok.code());
        assertEquals("", ok.text());
        assertArrayEquals(new byte[] {5, 0, 0, 0}, ok.reply());
        sameFrame("ext_command_ok", FrameType.EXT_COMMAND_OK, ok.encode());

        ExtCommand error = ExtCommand.decode(body("ext_command_ok_error"));
        assertEquals(0x80000003L, error.code());
        assertEquals("the schema is refused", error.text());
        assertEquals(0, error.reply().length);
        sameFrame("ext_command_ok_error", FrameType.EXT_COMMAND_OK, error.encode());

        // A success with a text and a failure with a reply are refused, as the C decoder does.
        byte[] okWithText = new ExtCommand(1, 0, "x", new byte[0]).encode();
        assertThrows(ConnectionException.class, () -> ExtCommand.decode(okWithText));
        byte[] errorWithReply = new ExtCommand(1, 3, "", new byte[] {1}).encode();
        assertThrows(ConnectionException.class, () -> ExtCommand.decode(errorWithReply));
        byte[] reserved = body("ext_command_ok");
        reserved[10] = 1;
        assertThrows(ConnectionException.class, () -> ExtCommand.decode(reserved));
        assertThrows(
                ConnectionException.class,
                () -> ExtCommand.decode(Arrays.copyOf(body("ext_command_ok"), 19)));
    }

    @Test
    void sample() {
        sameFrame("sample", FrameType.SAMPLE, Sample.encodeRequest(36, "orders.v1", 4096));
        sameFrame("sample_default", FrameType.SAMPLE, Sample.encodeRequest(37, "t", 0));
        Sample.Request sample = Sample.decodeRequest(body("sample"));
        assertEquals(36, sample.requestId());
        assertEquals("orders.v1", sample.name());
        assertEquals(4096, sample.budgetBytes());
        assertEquals(0, Sample.decodeRequest(body("sample_default")).budgetBytes());
    }

    @Test
    void sampleOk() {
        Sample s = Sample.decode(body("sample_ok"));
        assertEquals(36, s.requestId());
        assertTrue(s.found());
        assertFalse(s.valueOmitted());
        assertEquals(0x8000000000000001L, s.sequence());
        assertEquals(1733400000123456L, s.commitTimeMicros());
        assertEquals(5L, s.valueSize());
        assertEquals(2L, s.schemaVersion());
        byte[] id = new byte[16];

        for (int i = 0; i < 16; i++) {
            id[i] = (byte) (i + 1);
        }

        assertArrayEquals(id, s.id());
        assertArrayEquals("hello".getBytes(StandardCharsets.US_ASCII), s.value());
        assertEquals(1, s.headers().size());
        assertArrayEquals(
                "abc".getBytes(StandardCharsets.US_ASCII), s.headers().get("TRACE"), "key skipped");

        Sample omitted = Sample.decode(body("sample_ok_omitted"));
        assertTrue(omitted.valueOmitted());
        assertEquals(70000L, omitted.valueSize());
        assertEquals(0, omitted.value().length);
        assertEquals(0L, omitted.schemaVersion());
        assertTrue(omitted.headers().isEmpty());
        sameFrame("sample_ok_omitted", FrameType.SAMPLE_OK, omitted.encode());

        Sample omittedWithHeaders = Sample.decode(body("sample_ok_omitted_headers"));
        assertEquals(39, omittedWithHeaders.requestId());
        assertTrue(omittedWithHeaders.valueOmitted());
        assertEquals(70000L, omittedWithHeaders.valueSize());
        assertEquals(0, omittedWithHeaders.value().length);
        assertEquals(
                Arrays.asList("Trace-Id", "tenant"),
                Arrays.asList(omittedWithHeaders.headers().keySet().toArray()));
        assertArrayEquals(
                "t1".getBytes(StandardCharsets.US_ASCII),
                omittedWithHeaders.headers().get("Tenant"));
        Map<String, byte[]> headers = new LinkedHashMap<>(omittedWithHeaders.headers());
        sameFrame(
                "sample_ok_omitted_headers",
                FrameType.SAMPLE_OK,
                new Sample(
                                39,
                                true,
                                2,
                                1000002,
                                70000,
                                0,
                                omittedWithHeaders.id(),
                                headers,
                                new byte[0])
                        .encode());

        Sample empty = Sample.decode(body("sample_ok_empty"));
        assertFalse(empty.found());
        assertNull(empty.id());
        assertTrue(empty.headers().isEmpty());
        sameFrame("sample_ok_empty", FrameType.SAMPLE_OK, empty.encode());

        byte[] count = body("sample_ok_empty");
        count[4] = 2;
        assertThrows(ConnectionException.class, () -> Sample.decode(count));
        byte[] flagWithoutMessage = body("sample_ok_empty");
        flagWithoutMessage[5] = 1;
        assertThrows(ConnectionException.class, () -> Sample.decode(flagWithoutMessage));
        byte[] delta = body("sample_ok");
        delta[8 + 20] = 1;
        assertThrows(ConnectionException.class, () -> Sample.decode(delta));
        byte[] size = body("sample_ok");
        size[8 + 16] = 6;
        assertThrows(ConnectionException.class, () -> Sample.decode(size));
        byte[] full = body("sample_ok");
        assertThrows(
                ConnectionException.class,
                () -> Sample.decode(Arrays.copyOf(full, full.length - 1)));
        byte[] longer = Arrays.copyOf(full, full.length + 1);
        assertThrows(ConnectionException.class, () -> Sample.decode(longer));
        // An omitted value that is not empty.
        byte[] notEmpty = new Sample(1, true, 1, 1, 5, 0, id, new byte[] {1}).encode();
        assertThrows(ConnectionException.class, () -> Sample.decode(notEmpty));
    }
}
