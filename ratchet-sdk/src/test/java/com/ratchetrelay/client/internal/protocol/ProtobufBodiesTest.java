package com.ratchetrelay.client.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The {@code rr_protobuf} op bodies, against bytes written out from {@code rr_protobuf_blob.h} and
 * {@code rr_protobuf_ops.h}.
 */
class ProtobufBodiesTest {

    /** Root "a.B", files "x.proto" = "ab" and "é.proto" = "c", in that order. */
    private static final byte[] BUNDLE = {
        3,
        0,
        'a',
        '.',
        'B',
        2,
        0,
        7,
        0,
        2,
        0,
        0,
        0,
        'x',
        '.',
        'p',
        'r',
        'o',
        't',
        'o',
        'a',
        'b',
        8,
        0,
        1,
        0,
        0,
        0,
        (byte) 0xC3,
        (byte) 0xA9,
        '.',
        'p',
        'r',
        'o',
        't',
        'o',
        'c',
    };

    private static Map<String, String> files() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("x.proto", "ab");
        files.put("é.proto", "c");
        return files;
    }

    @Test
    void bundle() {
        assertArrayEquals(BUNDLE, ProtobufBodies.bundle("a.B", files()));
    }

    @Test
    void version() {
        assertArrayEquals(new byte[] {1, 0, 0, (byte) 0x80}, ProtobufBodies.version(0x80000001L));
        assertEquals(0xFFFFFFFFL, ProtobufBodies.decodeVersion(new byte[] {-1, -1, -1, -1}));
        assertThrows(
                IllegalArgumentException.class, () -> ProtobufBodies.decodeVersion(new byte[3]));
    }

    @Test
    void list() {
        byte[] body = {2, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 2, 0, 0, 0};
        List<ProtobufBodies.Version> versions = ProtobufBodies.decodeList(body);
        assertEquals(2, versions.size());
        assertEquals(1L, versions.get(0).number());
        assertEquals(0, versions.get(0).state());
        assertEquals(3L, versions.get(1).number());
        assertEquals(2, versions.get(1).state());
        assertEquals(0, ProtobufBodies.decodeList(new byte[4]).size());

        byte[] state = body.clone();
        state[8] = 3;
        assertThrows(IllegalArgumentException.class, () -> ProtobufBodies.decodeList(state));
        byte[] reserved = body.clone();
        reserved[9] = 1;
        assertThrows(IllegalArgumentException.class, () -> ProtobufBodies.decodeList(reserved));
        assertThrows(
                IllegalArgumentException.class,
                () -> ProtobufBodies.decodeList(Arrays.copyOf(body, 19)));
    }

    @Test
    void show() {
        byte[] body = new byte[8 + BUNDLE.length];
        body[0] = 4;
        body[4] = 1;
        System.arraycopy(BUNDLE, 0, body, 8, BUNDLE.length);
        ProtobufBodies.Shown s = ProtobufBodies.decodeShow(body);
        assertEquals(4L, s.version().number());
        assertEquals(1, s.version().state());
        assertEquals("a.B", s.root());
        assertEquals(files(), s.files());
        assertEquals(
                Arrays.asList("x.proto", "é.proto"), Arrays.asList(s.files().keySet().toArray()));

        assertThrows(
                IllegalArgumentException.class,
                () -> ProtobufBodies.decodeShow(Arrays.copyOf(body, body.length - 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> ProtobufBodies.decodeShow(Arrays.copyOf(body, body.length + 1)));
        assertThrows(UnsupportedOperationException.class, () -> s.files().put("y", "z"));
    }

    @Test
    void bundleOverTheBodyLimit() {
        Map<String, String> big = new LinkedHashMap<>();
        big.put("big.proto", new String(new char[ExtCommand.BODY_MAX]).replace('\0', 'a'));
        assertThrows(IllegalArgumentException.class, () -> ProtobufBodies.bundle("a.B", big));
    }
}
