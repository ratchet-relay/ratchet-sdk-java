package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Tests the codec against frames made by the server's C codecs.
 */
@ClientProtocol1
class FrameCodecTest {

    private static final FrameVectors VECTORS = FrameVectors.load();

    /** Splits a whole frame into header and body, checking the header and the CRC on the way. */
    private static byte[] decodeBody(byte[] frame, int expectedType) {
        byte[] header = Arrays.copyOf(frame, Protocol.HEADER_BYTES);
        FrameHeader h = FrameCodec.decodeHeader(header);
        assertEquals(expectedType, h.type());
        assertEquals(frame.length - Protocol.HEADER_BYTES, h.bodyLength());
        byte[] body = Arrays.copyOfRange(frame, Protocol.HEADER_BYTES, frame.length);
        FrameCodec.checkCrc(header, h, body);
        return body;
    }

    @Test
    void clientHelloMatchesC() {
        assertArrayEquals(
                VECTORS.frame("client_hello"),
                FrameCodec.encode(
                        FrameType.CLIENT_HELLO, ClientHello.encode(Protocol.CLIENT_VERSION, 0)));
        assertArrayEquals(
                VECTORS.frame("client_hello_caps"),
                FrameCodec.encode(FrameType.CLIENT_HELLO, ClientHello.encode(1, 0x01020304)));
    }

    @Test
    void serverHelloDecodesAndEncodesLikeC() {
        byte[] frame = VECTORS.frame("server_hello");
        ServerHello sh = ServerHello.decode(decodeBody(frame, FrameType.SERVER_HELLO));
        assertEquals(1, sh.version());
        assertEquals(0x80000001, sh.capabilities());
        assertEquals(0xF1E2D3C4B5A69788L, sh.sessionId());
        assertEquals(1048576L, sh.maxMessageBytes());
        assertEquals(8454144L, sh.maxFrameBytes());
        assertEquals(0xFFFFFFFFL, sh.transactionMaxBytes());
        assertEquals(10000L, sh.transactionMaxMessages());
        assertEquals(30000L, sh.transactionTimeoutMillis());
        assertEquals(256L, sh.maxInFlight());
        assertArrayEquals(frame, FrameCodec.encode(FrameType.SERVER_HELLO, sh.encode()));
    }

    @Test
    void errorDecodesAndEncodesLikeC() {
        byte[] busy = VECTORS.frame("error_busy");
        ErrorFrame e = ErrorFrame.decode(decodeBody(busy, FrameType.ERROR));
        assertEquals(0xDEADBEEF, e.requestId());
        assertEquals(6, e.code());
        assertEquals(ErrorCode.BUSY, WireErrorCodes.fromWire(e.code()));
        assertArrayEquals(busy, FrameCodec.encode(FrameType.ERROR, e.encode()));

        ErrorFrame unknown =
                ErrorFrame.decode(decodeBody(VECTORS.frame("error_unknown"), FrameType.ERROR));
        assertEquals(7, unknown.requestId());
        assertEquals(999, unknown.code());
        assertEquals(ErrorCode.UNKNOWN, WireErrorCodes.fromWire(unknown.code()));
    }

    @Test
    void pingAndPongMatchC() {
        long token = 0x8877665544332211L;
        byte[] ping = VECTORS.frame("ping");
        assertEquals(token, Ping.decode(decodeBody(ping, FrameType.PING)));
        assertArrayEquals(ping, FrameCodec.encode(FrameType.PING, Ping.encode(token)));
        assertArrayEquals(
                VECTORS.frame("pong"), FrameCodec.encode(FrameType.PONG, Ping.encode(token)));
    }

    @Test
    void emptyAndLongBodiesMatchC() {
        assertArrayEquals(
                VECTORS.frame("empty"), FrameCodec.encode(FrameType.FOUND_OK, new byte[0]));
        byte[] body = new byte[1000];

        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i * 7 + 3);
        }

        byte[] frame = VECTORS.frame("long");
        assertArrayEquals(frame, FrameCodec.encode(FrameType.PUBLISH, body));
        assertArrayEquals(body, decodeBody(frame, FrameType.PUBLISH));
    }

    @Test
    void everyBitFlipBreaksTheCrc() {
        byte[] frame = VECTORS.frame("server_hello");

        for (int at = 0; at < frame.length; at++) {
            if (at >= 12 && at < 16) {
                continue; // the CRC field itself
            }

            byte[] bad = frame.clone();
            bad[at] ^= 0x01;
            byte[] header = Arrays.copyOf(bad, Protocol.HEADER_BYTES);
            byte[] body = Arrays.copyOfRange(bad, Protocol.HEADER_BYTES, bad.length);
            final int flipped = at;
            assertThrows(
                    ConnectionException.class,
                    () -> {
                        FrameHeader h = FrameCodec.decodeHeader(header);
                        FrameCodec.checkCrc(header, h, Arrays.copyOf(body, h.bodyLength()));
                    },
                    () -> "a flip at byte " + flipped + " went through");
        }
    }

    /**
     * The Java decoder refuses every header the C decoder refuses. It takes every header the C
     * decoder takes, except node frames and the retired type 23, which a client never gets.
     */
    @TestFactory
    List<DynamicTest> headersAreJudgedLikeC() {
        List<DynamicTest> tests = new ArrayList<>();

        for (FrameVectors.HeaderVector v : VECTORS.headers) {
            boolean javaAccepts = v.cAccepts && FrameType.isClient(v.type());
            tests.add(
                    DynamicTest.dynamicTest(
                            v.toString(),
                            () -> {
                                if (javaAccepts) {
                                    FrameHeader h = FrameCodec.decodeHeader(v.bytes);
                                    assertEquals(v.type(), h.type());
                                    assertEquals(0xA1B2C3D4, h.crc());
                                } else {
                                    assertThrows(
                                            ConnectionException.class,
                                            () -> FrameCodec.decodeHeader(v.bytes));
                                }
                            }));
        }

        return tests;
    }

    @Test
    void theVectorsCoverTheCaseWhereJavaIsStricter() {
        assertTrue(
                VECTORS.headers.stream()
                        .anyMatch(v -> v.cAccepts && !FrameType.isClient(v.type())));
    }

    @Test
    void frameTypesMatchProtocolH() {
        int clientTypes = 0;

        for (Map.Entry<String, Integer> e : VECTORS.frameTypes.entrySet()) {
            int type = e.getValue();

            if (type < FrameType.FIRST_CLIENT) {
                assertTrue(!FrameType.isClient(type), e.getKey());
                continue;
            }

            clientTypes++;
            assertTrue(FrameType.isClient(type), e.getKey());
            assertEquals(e.getKey(), FrameType.name(type));
        }

        // 16 to 74 without the retired 23: every Java client type is in protocol.h.
        assertEquals(FrameType.LAST_CLIENT - FrameType.FIRST_CLIENT, clientTypes);
        assertTrue(!FrameType.isClient(FrameType.RETIRED_23));
    }

    @Test
    void errorCodesMatchProtocolH() {
        for (Map.Entry<String, Integer> e : VECTORS.errorCodes.entrySet()) {
            assertEquals(e.getKey(), WireErrorCodes.fromWire(e.getValue()).name());
        }

        // Every code but UNKNOWN is on the wire.
        assertEquals(ErrorCode.values().length - 1, VECTORS.errorCodes.size());
        assertEquals(ErrorCode.UNKNOWN, WireErrorCodes.fromWire(0));
        assertEquals(ErrorCode.UNKNOWN, WireErrorCodes.fromWire(VECTORS.errorCodes.size() + 1));
    }

    @Test
    void encodeRefusesBadInput() {
        assertThrows(
                IllegalArgumentException.class,
                () -> FrameCodec.encode(FrameType.RETIRED_23, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> FrameCodec.encode(2, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> FrameCodec.encode(FrameType.PUBLISH, new byte[Protocol.CLIENT_BODY_MAX + 1]));
    }

    @Test
    void bodyDecodersRefuseWrongLengthsAndReservedBytes() {
        assertThrows(ConnectionException.class, () -> ServerHello.decode(new byte[36]));
        assertThrows(ConnectionException.class, () -> ServerHello.decode(new byte[41]));
        byte[] sh = new byte[Protocol.SERVER_HELLO_BYTES];
        sh[3] = 1;
        assertThrows(ConnectionException.class, () -> ServerHello.decode(sh));
        assertThrows(ConnectionException.class, () -> ErrorFrame.decode(new byte[9]));
        byte[] err = new byte[Protocol.ERROR_BYTES];
        err[7] = 1;
        assertThrows(ConnectionException.class, () -> ErrorFrame.decode(err));
        assertThrows(ConnectionException.class, () -> Ping.decode(new byte[7]));
    }
}
