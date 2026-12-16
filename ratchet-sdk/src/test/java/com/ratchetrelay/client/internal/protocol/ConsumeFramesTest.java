package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The slice 5 codecs (subscribe, batch, ack, seek) against frames made by the server's C codecs:
 * requests must match byte for byte, server frames must decode to the values the generator set, and
 * the Java decoders refuse exactly what the C decoders refuse ({@code check} vectors).
 */
@ClientProtocol1
class ConsumeFramesTest {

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

    private static byte[] id(int first) {
        byte[] id = new byte[16];

        for (int i = 0; i < 16; i++) {
            id[i] = (byte) (first + i);
        }

        return id;
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void subscribe() {
        sameFrame(
                "subscribe",
                FrameType.SUBSCRIBE,
                SubscribeFrame.encodeRequest(
                        40, SubscribeFrame.START_RESUME, "billing", "orders.v1", 500, 65536));
        sameFrame(
                "subscribe_default",
                FrameType.SUBSCRIBE,
                SubscribeFrame.encodeRequest(41, SubscribeFrame.START_RESUME, "s", "t", 0, 0));

        SubscribeFrame.Request r = SubscribeFrame.decodeRequest(body("subscribe"));
        assertEquals(40, r.requestId());
        assertEquals(SubscribeFrame.FORM_BATCH, r.form());
        assertEquals(SubscribeFrame.START_RESUME, r.start());
        assertEquals("billing", r.name());
        assertEquals("orders.v1", r.topic());
        assertEquals(500, r.batchMaxMessages());
        assertEquals(65536, r.batchMaxBytes());
    }

    @Test
    void subscribeStarts() {
        sameFrame(
                "subscribe_earliest",
                FrameType.SUBSCRIBE,
                SubscribeFrame.encodeRequest(49, SubscribeFrame.START_EARLIEST, "s", "t", 0, 0));
        sameFrame(
                "subscribe_latest",
                FrameType.SUBSCRIBE,
                SubscribeFrame.encodeRequest(50, SubscribeFrame.START_LATEST, "s", "t", 0, 0));
        assertEquals(
                SubscribeFrame.START_EARLIEST,
                SubscribeFrame.decodeRequest(body("subscribe_earliest")).start());
        assertEquals(
                SubscribeFrame.START_LATEST,
                SubscribeFrame.decodeRequest(body("subscribe_latest")).start());
    }

    @Test
    void subscribeRefusesALongName() {
        char[] n = new char[SubscribeFrame.NAME_MAX + 1];
        Arrays.fill(n, 'a');
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        SubscribeFrame.encodeRequest(
                                1, SubscribeFrame.START_RESUME, new String(n), "t", 0, 0));
        String max = new String(n, 0, SubscribeFrame.NAME_MAX);
        assertEquals(
                max,
                SubscribeFrame.decodeRequest(
                                SubscribeFrame.encodeRequest(
                                        1, SubscribeFrame.START_RESUME, max, "t", 0, 0))
                        .name());
    }

    @Test
    void subscribeOk() {
        SubscribeFrame ok = SubscribeFrame.decode(body("subscribe_ok"));
        assertEquals(40, ok.requestId());
        assertEquals(0x80000001L, ok.subscriptionId());
        assertEquals(0x80000002L, ok.generation());
        assertEquals(0x8000000000000003L, ok.cursor());
        assertEquals(500, ok.batchMaxMessages());
        assertEquals(0x80000004L, ok.batchMaxBytes());
        sameFrame("subscribe_ok", FrameType.SUBSCRIBE_OK, ok.encode());
        sameDecision("subscribe_ok", SubscribeFrame::decode);
    }

    @Test
    void ack() {
        sameFrame(
                "ack",
                FrameType.ACK,
                ConsumeFrames.ack(42, 0x80000001L, 0xFFFFFFFFL, 0x8000000000000004L));
        byte[] b = body("ack");
        assertEquals(0x80000001L, ConsumeFrames.subscriptionIdOf(b));
        assertEquals(0xFFFFFFFFL, ConsumeFrames.ackGeneration(b));
        assertEquals(0x8000000000000004L, ConsumeFrames.ackSequence(b));
    }

    @Test
    void seek() {
        sameFrame(
                "seek_sequence",
                FrameType.SEEK,
                ConsumeFrames.seek(43, 7, ConsumeFrames.SEEK_SEQUENCE, 0x8000000000000005L));
        sameFrame(
                "seek_earliest",
                FrameType.SEEK,
                ConsumeFrames.seek(44, 7, ConsumeFrames.SEEK_EARLIEST, 0));
        sameFrame(
                "seek_latest",
                FrameType.SEEK,
                ConsumeFrames.seek(45, 7, ConsumeFrames.SEEK_LATEST, 0));
        sameFrame(
                "seek_time",
                FrameType.SEEK,
                ConsumeFrames.seek(46, 7, ConsumeFrames.SEEK_TIME, 1733400000123456L));
        byte[] b = body("seek_time");
        assertEquals(7, ConsumeFrames.subscriptionIdOf(b));
        assertEquals(ConsumeFrames.SEEK_TIME, ConsumeFrames.seekKind(b));
        assertEquals(1733400000123456L, ConsumeFrames.seekValue(b));
    }

    @Test
    void seekOk() {
        assertEquals(0x80000006L, ConsumeFrames.seekOkGeneration(body("seek_ok")));
        sameFrame(
                "seek_ok",
                FrameType.SEEK_OK,
                ConsumeFrames.seekOk(43, 0x80000006L, 0x8000000000000004L));
        sameDecision("seek_ok", ConsumeFrames::seekOkGeneration);
    }

    @Test
    void batchOfOne() {
        BatchFrame b = BatchFrame.decode(body("batch_one"));
        assertEquals(7, b.subscriptionId());
        assertEquals(3, b.generation());
        assertEquals(0, b.flags());
        assertEquals(1, b.deliveryCount());
        assertEquals(1, b.entries().size());
        assertEquals(10, b.lastSequence());
        BatchFrame.Entry e = b.entries().get(0);
        assertEquals(10, e.sequence());
        assertEquals(1733400000123456L, e.commitTimeMicros());
        assertEquals(BatchFrame.TXN_FIRST | BatchFrame.TXN_LAST, e.flags());
        assertEquals(0, e.schemaVersion());
        assertArrayEquals(id(1), e.id());
        assertArrayEquals(text("hello"), e.value());
        sameFrame("batch_one", FrameType.BATCH, b.encode());
    }

    @Test
    void batchOfSeveralWithKeyAndHeaders() {
        BatchFrame b = BatchFrame.decode(body("batch_many"));
        assertEquals(0x80000001L, b.subscriptionId());
        assertEquals(0x80000002L, b.generation());
        assertEquals(BatchFrame.REDELIVERED, b.flags());
        assertEquals(2, b.deliveryCount());
        assertEquals(0x8000000000000003L, b.lastSequence());
        List<BatchFrame.Entry> es = b.entries();
        assertEquals(3, es.size());

        assertEquals(0x8000000000000001L, es.get(0).sequence());
        assertEquals(1000001L, es.get(0).commitTimeMicros());
        assertEquals(BatchFrame.REDELIVERED | BatchFrame.TXN_FIRST, es.get(0).flags());
        assertEquals(2, es.get(0).schemaVersion());
        assertArrayEquals(id(0x01), es.get(0).id());
        assertArrayEquals(text("a"), es.get(0).value(), "the key is skipped");
        assertEquals(1, es.get(0).headers().size());
        assertArrayEquals(text("abc"), es.get(0).headers().get("trace"));

        assertEquals(0x8000000000000002L, es.get(1).sequence());
        assertEquals(BatchFrame.REDELIVERED, es.get(1).flags());
        assertEquals(0, es.get(1).schemaVersion());
        assertArrayEquals(id(0x11), es.get(1).id());
        assertEquals(0, es.get(1).value().length);
        assertTrue(es.get(1).headers().isEmpty());

        assertEquals(0x8000000000000003L, es.get(2).sequence());
        assertEquals(1000003L, es.get(2).commitTimeMicros());
        assertEquals(BatchFrame.TXN_LAST, es.get(2).flags(), "a new message after two sent before");
        assertEquals(0xFFFFFFFFL, es.get(2).schemaVersion());
        assertArrayEquals(id(0x21), es.get(2).id());
        assertArrayEquals(text("ccc"), es.get(2).value());
    }

    @Test
    void batchWithHeadersTheBrokerKeeps() {
        BatchFrame b = BatchFrame.decode(body("batch_broker_headers"));
        BatchFrame.Entry e = b.entries().get(0);
        assertEquals(11, e.sequence());
        assertArrayEquals(id(0x31), e.id());
        assertArrayEquals(text("w"), e.value());
        assertEquals(
                Arrays.asList("rr.hop", "Trace"), Arrays.asList(e.headers().keySet().toArray()));
        assertArrayEquals(new byte[] {1}, e.headers().get("rr.hop"));
        assertArrayEquals(text("xyz"), e.headers().get("trace"));
        sameFrame("batch_broker_headers", FrameType.BATCH, b.encode());
    }

    @Test
    void aRepeatedHeaderNameKeepsItsFirstValue() {
        // A message stored before the server refused repeats: the C decoder accepts it.
        Map<String, byte[]> repeated = new LinkedHashMap<>();
        repeated.put("trace", text("first"));
        repeated.put("x", text("x"));
        repeated.put("TRACE", text("second"));
        repeated.put("Trace", text("third"));
        byte[] body =
                new BatchFrame(
                                1,
                                1,
                                0,
                                1,
                                Collections.singletonList(
                                        new BatchFrame.Entry(
                                                1, 1, 0, 0, id(1), repeated, text("v"))))
                        .encode();
        Map<String, byte[]> h = BatchFrame.decode(body).entries().get(0).headers();
        assertEquals(Arrays.asList("trace", "x"), Arrays.asList(h.keySet().toArray()));
        assertArrayEquals(text("first"), h.get("Trace"));
    }

    @Test
    void batchEncodeRoundTrip() {
        BatchFrame b =
                new BatchFrame(
                        9,
                        0xFFFFFFFFL,
                        BatchFrame.REDELIVERED,
                        2,
                        Collections.singletonList(
                                new BatchFrame.Entry(
                                        Long.MAX_VALUE,
                                        5,
                                        BatchFrame.TXN_LAST,
                                        0x80000000L,
                                        id(0x40),
                                        text("v"))));
        BatchFrame d = BatchFrame.decode(b.encode());
        assertEquals(9, d.subscriptionId());
        assertEquals(0xFFFFFFFFL, d.generation());
        assertEquals(BatchFrame.REDELIVERED, d.flags());
        assertEquals(2, d.deliveryCount());
        assertEquals(Long.MAX_VALUE, d.lastSequence());
        assertEquals(0x80000000L, d.entries().get(0).schemaVersion());
        assertArrayEquals(text("v"), d.entries().get(0).value());
    }

    @Test
    void batchRefusesWhatCRefuses() {
        sameDecision("batch", BatchFrame::decode);
        // The vectors cover these cases at least: a vector set that lost one should fail here.
        List<FrameVectors.CheckVector> cs = VECTORS.checks("batch");

        for (String n :
                new String[] {
                    "count_zero",
                    "count_above_max",
                    "count_above_entries",
                    "reserved",
                    "entry_reserved",
                    "offset_delta",
                    "sequence_delta",
                    "time_delta",
                    "trailing_byte",
                    "short",
                    "header_name_char",
                    "header_name_empty",
                    "header_value_above_max"
                }) {
            assertTrue(cs.stream().anyMatch(c -> c.name.equals(n) && !c.cAccepts), n);
        }
    }

    /** Each check vector of the frame: the Java decoder accepts exactly what the C decoder accepts. */
    private static void sameDecision(String frame, Consumer<byte[]> decoder) {
        for (FrameVectors.CheckVector c : VECTORS.checks(frame)) {
            if (c.cAccepts) {
                decoder.accept(c.body);
            } else {
                assertThrows(ConnectionException.class, () -> decoder.accept(c.body), c.toString());
            }
        }
    }
}
