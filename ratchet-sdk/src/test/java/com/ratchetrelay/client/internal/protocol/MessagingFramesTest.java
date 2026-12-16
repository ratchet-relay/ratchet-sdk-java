package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The transaction, publish and {@code EXT_REJECTED} codecs against frames made by the server's C
 * codecs: requests must match byte for byte, replies must decode to the values the generator set.
 */
@ClientProtocol1
class MessagingFramesTest {

    private static final FrameVectors VECTORS = FrameVectors.load();
    private static final byte[] TXN_ID = {2, 0, 0, (byte) 0x80, 8, 7, 6, 5, 4, 3, 2, 1};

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

    private static MessageId id(int first) {
        byte[] b = new byte[16];

        for (int i = 0; i < 16; i++) {
            b[i] = (byte) (first + i);
        }

        return MessageId.fromBytes(b);
    }

    @Test
    void begin() {
        sameFrame("begin", FrameType.BEGIN, TxnFrames.encodeBegin(17, "orders.v1"));
        assertEquals("orders.v1", TxnFrames.decodeBeginTopic(body("begin")));
        byte[] ok = body("begin_ok");
        assertEquals(17, Protocol.requestId(ok));
        assertEquals(0x80007530L, TxnFrames.decodeBeginOk(ok));
        sameFrame("begin_ok", FrameType.BEGIN_OK, TxnFrames.encodeBeginOk(17, 0x80007530L));
        assertThrows(ConnectionException.class, () -> TxnFrames.decodeBeginOk(new byte[7]));
    }

    @Test
    void publishInTransaction() {
        List<OutgoingMessage> messages =
                Arrays.asList(
                        OutgoingMessage.of(id(1), "abc".getBytes(StandardCharsets.US_ASCII)),
                        OutgoingMessage.of(id(0xF0), new byte[0]));
        byte[] b =
                PublishFrame.encode(
                        18,
                        PublishFrame.MODE_IN_TXN,
                        PublishFrame.ACK_COMMIT,
                        "orders.v1",
                        messages);
        sameFrame("publish_txn", FrameType.PUBLISH, b);
        assertEquals(
                b.length,
                PublishFrame.FIXED
                        + PublishFrame.messageBytes(9, messages.get(0))
                        + PublishFrame.messageBytes(9, messages.get(1)));

        PublishFrame.Request r = PublishFrame.decode(body("publish_txn"));
        assertEquals(18, r.requestId);
        assertEquals(PublishFrame.MODE_IN_TXN, r.mode);
        assertEquals(PublishFrame.ACK_COMMIT, r.ack);
        assertEquals(Arrays.asList("orders.v1", "orders.v1"), r.topics);
        assertEquals(messages, r.messages);
    }

    @Test
    void publishAloneWithNoReply() {
        sameFrame(
                "publish_alone_none",
                FrameType.PUBLISH,
                PublishFrame.encode(
                        19,
                        PublishFrame.MODE_ALONE,
                        PublishFrame.ACK_NONE,
                        "t",
                        Collections.singletonList(
                                OutgoingMessage.of(id(1), new byte[] {0, (byte) 0xFF}))));
    }

    @Test
    void publishWithHeaders() {
        byte[] big = new byte[512];
        Arrays.fill(big, (byte) 0x5A);
        Map<String, byte[]> headers = new LinkedHashMap<>();
        headers.put("trace-id", "abc".getBytes(StandardCharsets.US_ASCII));
        headers.put("Empty", new byte[0]);
        headers.put("big", big);
        OutgoingMessage m =
                OutgoingMessage.of(id(1), "v".getBytes(StandardCharsets.US_ASCII), headers);
        byte[] b =
                PublishFrame.encode(
                        21,
                        PublishFrame.MODE_ALONE,
                        PublishFrame.ACK_COMMIT,
                        "t",
                        Collections.singletonList(m));
        sameFrame("publish_headers", FrameType.PUBLISH, b);
        assertEquals(b.length, PublishFrame.FIXED + PublishFrame.messageBytes(1, m));
        assertEquals(
                PublishFrame.messageBytes(1, OutgoingMessage.of(id(1), new byte[1]))
                        + (4 + 8 + 3)
                        + (4 + 5)
                        + (4 + 3 + 512),
                PublishFrame.messageBytes(1, m),
                "each header adds its two lengths, its name and its value");

        PublishFrame.Request r = PublishFrame.decode(body("publish_headers"));
        assertEquals(Collections.singletonList(m), r.messages);
        assertEquals(
                Arrays.asList("trace-id", "Empty", "big"),
                Arrays.asList(r.messages.get(0).headers().keySet().toArray()));
        assertArrayEquals(big, r.messages.get(0).headers().get("BIG"));
    }

    @Test
    void publishHoldsOneTo512Messages() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PublishFrame.encode(
                                1,
                                PublishFrame.MODE_IN_TXN,
                                PublishFrame.ACK_COMMIT,
                                "t",
                                Collections.<OutgoingMessage>emptyList()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PublishFrame.encode(
                                1,
                                PublishFrame.MODE_IN_TXN,
                                PublishFrame.ACK_COMMIT,
                                "t",
                                Collections.nCopies(513, OutgoingMessage.of(id(1), new byte[0]))));
    }

    @Test
    void publishOk() {
        byte[] b = body("publish_ok");
        assertEquals(18, Protocol.requestId(b));
        assertArrayEquals(
                new byte[] {PublishFrame.STATUS_OK, PublishFrame.STATUS_CONFLICT},
                PublishFrame.decodeOk(b));
        sameFrame("publish_ok", FrameType.PUBLISH_OK, PublishFrame.encodeOk(18, new byte[] {0, 1}));
        assertThrows(
                ConnectionException.class,
                () -> PublishFrame.decodeOk(Arrays.copyOf(b, b.length - 1)));
        byte[] reserved = b.clone();
        reserved[6] = 1;
        assertThrows(ConnectionException.class, () -> PublishFrame.decodeOk(reserved));
    }

    @Test
    void commitAndRollback() {
        sameFrame("commit_open", FrameType.COMMIT, TxnFrames.encodeRef(20, null));
        sameFrame("commit_id", FrameType.COMMIT, TxnFrames.encodeRef(21, TXN_ID));
        sameFrame("rollback_id", FrameType.ROLLBACK, TxnFrames.encodeRef(22, TXN_ID));
        assertArrayEquals(TXN_ID, TxnFrames.decodeRef(body("commit_id")));
        assertArrayEquals(new byte[12], TxnFrames.decodeRef(body("commit_open")));

        byte[] ok = body("commit_ok");
        assertEquals(20, Protocol.requestId(ok));
        assertEquals(0x8000000000000042L, TxnFrames.decodeCommitOk(ok));
        sameFrame(
                "commit_ok",
                FrameType.COMMIT_OK,
                TxnFrames.encodeCommitOk(20, 0x8000000000000042L));
        assertThrows(ConnectionException.class, () -> TxnFrames.decodeCommitOk(new byte[13]));

        TxnFrames.decodeRollbackOk(body("rollback_ok"));
        sameFrame("rollback_ok", FrameType.ROLLBACK_OK, TxnFrames.encodeRollbackOk(22));
        assertThrows(ConnectionException.class, () -> TxnFrames.decodeRollbackOk(new byte[5]));
        assertThrows(IllegalArgumentException.class, () -> TxnFrames.encodeRef(1, new byte[11]));
    }

    @Test
    void prepare() {
        sameFrame("prepare", FrameType.PREPARE, TxnFrames.encodePrepare(23));
        byte[] ok = body("prepare_ok");
        assertEquals(23, Protocol.requestId(ok));
        assertArrayEquals(TXN_ID, TxnFrames.decodePrepareOk(ok));
        sameFrame("prepare_ok", FrameType.PREPARE_OK, TxnFrames.encodePrepareOk(23, TXN_ID));
        assertThrows(ConnectionException.class, () -> TxnFrames.decodePrepareOk(new byte[15]));
    }

    @Test
    void extRejected() {
        ExtRejected x = ExtRejected.decode(body("ext_rejected"));
        assertEquals(24, x.requestId());
        assertEquals(0x80000007L, x.code());
        assertEquals("rr_protobuf", x.extension());
        assertEquals("field 3: wrong wire type", x.text());
        sameFrame("ext_rejected", FrameType.EXT_REJECTED, x.encode());

        ExtRejected empty = ExtRejected.decode(body("ext_rejected_no_text"));
        assertEquals(1L, empty.code());
        assertEquals("audit", empty.extension());
        assertEquals("", empty.text());
        sameFrame("ext_rejected_no_text", FrameType.EXT_REJECTED, empty.encode());
    }

    @Test
    void extRejectedThatTheCDecoderRefuses() {
        byte[] good = body("ext_rejected");
        byte[] codeZero = good.clone();
        codeZero[4] = 0;
        codeZero[5] = 0;
        codeZero[6] = 0;
        codeZero[7] = 0;
        assertThrows(ConnectionException.class, () -> ExtRejected.decode(codeZero));
        byte[] reserved = good.clone();
        reserved[9] = 1;
        assertThrows(ConnectionException.class, () -> ExtRejected.decode(reserved));
        assertThrows(
                ConnectionException.class,
                () -> ExtRejected.decode(Arrays.copyOf(good, good.length - 1)));
        byte[] badName = good.clone();
        badName[12] = 'R'; // upper case is not an extension name
        assertThrows(ConnectionException.class, () -> ExtRejected.decode(badName));
        byte[] noName = new byte[12];
        noName[0] = 1;
        noName[4] = 1; // code 1, name length 0, no text
        assertThrows(ConnectionException.class, () -> ExtRejected.decode(noName));
    }
}
