package com.ratchetrelay.client.messaging;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@link MessageId}, {@link OutgoingMessage} and {@link TransactionId}. The {@link MessageId#fromParts(String...)}
 * vectors come from a separate implementation of the algorithm (see {@code spec/message-id.md}).
 */
class MessagingValuesTest {

    /** One line of {@code message-id-vectors.txt}: the id, then the parts as a JSON array. */
    private static final class Vector {
        final String id;
        final String[] parts;

        Vector(String id, String[] parts) {
            this.id = id;
            this.parts = parts;
        }
    }

    private static List<Vector> vectors() throws IOException {
        List<Vector> out = new ArrayList<>();

        try (InputStream in =
                MessagingValuesTest.class.getResourceAsStream("message-id-vectors.txt")) {
            BufferedReader r =
                    new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line;

            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }

                int space = line.indexOf(' ');
                out.add(
                        new Vector(
                                line.substring(0, space), jsonStrings(line.substring(space + 1))));
            }
        }

        return out;
    }

    /** Reads a JSON array of strings with only ASCII and the escapes {@code \\uXXXX}, {@code \\"}, {@code \\\\}. */
    private static String[] jsonStrings(String json) {
        List<String> out = new ArrayList<>();
        int i = 1;

        while (json.charAt(i) != ']') {
            if (json.charAt(i) == ',' || json.charAt(i) == ' ') {
                i++;
                continue;
            }

            StringBuilder b = new StringBuilder();
            i++; // the opening quote

            while (json.charAt(i) != '"') {
                char c = json.charAt(i);

                if (c == '\\') {
                    char e = json.charAt(i + 1);

                    if (e == 'u') {
                        b.append((char) Integer.parseInt(json.substring(i + 2, i + 6), 16));
                        i += 6;
                    } else {
                        b.append(e);
                        i += 2;
                    }
                } else {
                    b.append(c);
                    i++;
                }
            }

            i++; // the closing quote
            out.add(b.toString());
        }

        return out.toArray(new String[0]);
    }

    @Test
    void fromMatchesThePublishedVectors() throws IOException {
        List<Vector> vectors = vectors();
        assertEquals(10, vectors.size());
        Set<String> ids = new HashSet<>();

        for (Vector v : vectors) {
            MessageId id = MessageId.fromParts(v.parts);
            assertEquals(v.id, id.toString(), String.join("|", v.parts));
            UUID u = id.toUuid();
            assertEquals(8, u.version());
            assertEquals(2, u.variant());
            ids.add(id.toString());
        }

        assertEquals(vectors.size(), ids.size(), "every vector has its own id");
    }

    @Test
    void fromKeepsPartsApartAndChecksItsArguments() {
        assertNotEquals(MessageId.fromParts("ab", "c"), MessageId.fromParts("a", "bc"));
        assertNotEquals(MessageId.fromParts(""), MessageId.fromParts("", ""));
        assertEquals(MessageId.fromParts("order", "1"), MessageId.fromParts("order", "1"));
        assertThrows(IllegalArgumentException.class, () -> MessageId.fromParts());
        assertThrows(NullPointerException.class, () -> MessageId.fromParts("a", null));
        assertThrows(NullPointerException.class, () -> MessageId.fromParts((String[]) null));
    }

    @Test
    void randomIsAVersion4Uuid() {
        MessageId a = MessageId.random();
        assertEquals(4, a.toUuid().version());
        assertNotEquals(a, MessageId.random());
    }

    @Test
    void uuidAndBytesRoundTrip() {
        UUID u = UUID.fromString("0f8e2a4c-1b2d-4e3f-8a9b-0c1d2e3f4a5b");
        MessageId id = MessageId.of(u);
        assertEquals(u, id.toUuid());
        assertEquals(u.toString(), id.toString());
        byte[] bytes = id.toBytes();
        assertEquals(0x0f, bytes[0]);
        assertEquals(0x5b, bytes[15]);
        assertEquals(id, MessageId.fromBytes(bytes));
        assertEquals(id.hashCode(), MessageId.fromBytes(bytes).hashCode());

        bytes[0] = 0;
        assertNotEquals(bytes[0], id.toBytes()[0], "toBytes returns a copy");
        byte[] given = id.toBytes();
        MessageId copy = MessageId.fromBytes(given);
        given[1] = 0;
        assertEquals(id, copy, "fromBytes copies");
    }

    @Test
    void anAllZeroIdIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> MessageId.of(new UUID(0, 0)));
        assertThrows(IllegalArgumentException.class, () -> MessageId.fromBytes(new byte[16]));
        assertThrows(IllegalArgumentException.class, () -> MessageId.fromBytes(new byte[15]));
        assertThrows(NullPointerException.class, () -> MessageId.of(null));
    }

    @Test
    void messageKeepsTheValueArray() {
        byte[] value = {1, 2, 3};
        MessageId id = MessageId.fromParts("m");
        OutgoingMessage m = OutgoingMessage.of(id, value);
        assertSame(value, m.value());
        assertSame(id, m.id());
        assertEquals(OutgoingMessage.of(id, new byte[] {1, 2, 3}), m);
        assertEquals(OutgoingMessage.of(id, new byte[] {1, 2, 3}).hashCode(), m.hashCode());
        assertNotEquals(OutgoingMessage.of(id, new byte[] {1, 2}), m);
        assertFalse(m.toString().contains("[1, 2, 3]"), "toString shows no value");
        assertTrue(m.toString().contains("3 bytes"));
        assertTrue(OutgoingMessage.of(id, new byte[0]).value().length == 0);
        assertThrows(NullPointerException.class, () -> OutgoingMessage.of(null, value));
        assertThrows(NullPointerException.class, () -> OutgoingMessage.of(id, null));
        assertTrue(m.headers().isEmpty());
        assertFalse(m.toString().contains("headers"));
    }

    private static Map<String, byte[]> headers(Object... namesAndValues) {
        Map<String, byte[]> out = new LinkedHashMap<>();

        for (int i = 0; i < namesAndValues.length; i += 2) {
            out.put((String) namesAndValues[i], (byte[]) namesAndValues[i + 1]);
        }

        return out;
    }

    @Test
    void messageHeadersKeepTheOrderAndTheValueArrays() {
        MessageId id = MessageId.fromParts("m");
        byte[] trace = {1, 2};
        byte[] empty = new byte[0];
        Map<String, byte[]> given = headers("trace-id", trace, "Empty", empty, "z", new byte[512]);
        OutgoingMessage m = OutgoingMessage.of(id, new byte[] {9}, given);
        assertEquals(
                Arrays.asList("trace-id", "Empty", "z"), new ArrayList<>(m.headers().keySet()));
        assertSame(trace, m.headers().get("trace-id"));
        assertSame(empty, m.headers().get("Empty"));

        // The map is copied: a later change to the given map changes nothing.
        given.put("late", new byte[0]);
        assertEquals(3, m.headers().size());
        assertThrows(UnsupportedOperationException.class, () -> m.headers().put("x", new byte[0]));
        assertThrows(UnsupportedOperationException.class, () -> m.headers().remove("z"));
        assertThrows(UnsupportedOperationException.class, () -> m.headers().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> m.headers().entrySet().iterator().next().setValue(new byte[0]));

        assertTrue(m.toString().contains("headers=3"), m.toString());
        assertFalse(m.headers().toString().contains("[1, 2]"));
        assertTrue(m.headers().toString().contains("trace-id=2 bytes"), m.headers().toString());
        assertTrue(OutgoingMessage.of(id, new byte[0], Collections.emptyMap()).headers().isEmpty());
        assertThrows(NullPointerException.class, () -> OutgoingMessage.of(id, new byte[0], null));
    }

    @Test
    void messageHeaderNamesIgnoreCase() {
        MessageId id = MessageId.fromParts("m");
        OutgoingMessage m =
                OutgoingMessage.of(id, new byte[0], headers("Trace-Id", new byte[] {1}));
        assertArrayEquals(new byte[] {1}, m.headers().get("trace-id"));
        assertArrayEquals(new byte[] {1}, m.headers().get("TRACE-ID"));
        assertTrue(m.headers().containsKey("tRaCe-iD"));
        assertTrue(m.headers().keySet().contains("trace-id"));
        assertFalse(m.headers().containsKey("trace_id"));
        assertFalse(m.headers().containsKey(null));
        assertFalse(m.headers().containsKey(1));
        // Only ASCII letters fold: DEL is not '_', the Kelvin sign is not 'K'.
        OutgoingMessage n = OutgoingMessage.of(id, new byte[0], headers("a_k", new byte[0]));
        assertFalse(n.headers().containsKey("a\u007fk"));
        assertFalse(n.headers().containsKey("a_\u212a"));
        assertEquals("Trace-Id", m.headers().keySet().iterator().next(), "kept as given");
    }

    @Test
    void messageHeadersCompareByContentAndWithoutCase() {
        MessageId id = MessageId.fromParts("m");
        OutgoingMessage a =
                OutgoingMessage.of(
                        id, new byte[] {1}, headers("a", new byte[] {1}, "b", new byte[0]));
        OutgoingMessage sameOtherOrderAndCase =
                OutgoingMessage.of(
                        id, new byte[] {1}, headers("B", new byte[0], "A", new byte[] {1}));
        assertEquals(a, sameOtherOrderAndCase);
        assertEquals(a.hashCode(), sameOtherOrderAndCase.hashCode());
        assertEquals(a.headers(), sameOtherOrderAndCase.headers());
        assertNotEquals(
                a,
                OutgoingMessage.of(
                        id, new byte[] {1}, headers("a", new byte[] {2}, "b", new byte[0])));
        assertNotEquals(a, OutgoingMessage.of(id, new byte[] {1}, headers("a", new byte[] {1})));
        assertNotEquals(a, OutgoingMessage.of(id, new byte[] {1}));
        // Against a plain map: equal when that map holds the names as given.
        Map<String, byte[]> plain = new HashMap<>();
        plain.put("a", new byte[] {1});
        plain.put("b", new byte[0]);
        assertEquals(a.headers(), plain);
        assertEquals(OutgoingMessage.of(id, new byte[0]).headers(), Collections.emptyMap());
        assertNotEquals(a.headers(), Collections.singletonMap("a", new byte[] {1}));
        assertNotEquals(a.headers(), "a");
    }

    @Test
    void messageHeadersFollowTheServerRules() {
        MessageId id = MessageId.fromParts("m");
        byte[] v = new byte[0];
        Map<String, byte[]> eight = new LinkedHashMap<>();

        for (int i = 0; i < 8; i++) {
            eight.put("h" + i, new byte[512]);
        }

        assertEquals(8, OutgoingMessage.of(id, v, eight).headers().size());
        eight.put("h8", v);
        refused(id, eight, "9 headers");

        String longest = "abcdefghijklmnopqrstuvwxyz012345";
        assertEquals(32, longest.length());
        OutgoingMessage.of(id, v, headers(longest, v, "A.Z_0-9", v));
        refused(id, headers(longest + "6", v), "is not 1 to 32 characters");
        refused(id, headers("", v), "is not 1 to 32");
        refused(id, headers("a b", v), "is not 1 to 32");
        refused(id, headers("a/b", v), "is not 1 to 32");
        refused(id, headers("caf\u00e9", v), "is not 1 to 32");
        refused(id, headers("rr.trace", v), "kept for the broker");
        refused(id, headers("RR.trace", v), "kept for the broker");
        refused(id, headers("Rr.", v), "kept for the broker");
        OutgoingMessage.of(id, v, headers("rr", v, "rr-trace", v, "rrr.x", v));
        refused(id, headers("trace-id", v, "x", v, "Trace-ID", v), "header 3");
        refused(id, headers("trace-id", v, "x", v, "Trace-ID", v), "repeats header 1");
        refused(id, headers("a", new byte[513]), "513 bytes");
        refused(id, headers("a", null), "null value");
        refused(id, headers(null, v), "null name");
        // A map whose size and entries disagree.
        refused(
                id,
                new AbstractMap<String, byte[]>() {
                    @Override
                    public int size() {
                        return 2;
                    }

                    @Override
                    public Set<Map.Entry<String, byte[]>> entrySet() {
                        return Collections.singletonMap("a", v).entrySet();
                    }
                },
                "changed while they were read");
    }

    private static void refused(MessageId id, Map<String, byte[]> headers, String message) {
        IllegalArgumentException e =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OutgoingMessage.of(id, new byte[0], headers));
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void transactionIdText() {
        TransactionId t = TransactionId.parse("020000800807060504030201");
        assertEquals("020000800807060504030201", t.toString());
        assertEquals(
                t,
                TransactionId.parse("020000800807060504030201".toUpperCase(java.util.Locale.ROOT)));
        assertEquals(t.hashCode(), TransactionId.parse("020000800807060504030201").hashCode());
        assertNotEquals(t, TransactionId.parse("020000800807060504030202"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TransactionId.parse("02000080080706050403020"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TransactionId.parse("0200008008070605040302g1"));
        // Group 0, or log index 0, names no prepared transaction.
        assertThrows(
                IllegalArgumentException.class,
                () -> TransactionId.parse("000000000807060504030201"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TransactionId.parse("020000800000000000000000"));
        assertThrows(NullPointerException.class, () -> TransactionId.parse(null));
    }

    @Test
    void publishResultValues() {
        assertArrayEquals(
                new PublishResult[] {PublishResult.PUBLISHED, PublishResult.DUPLICATE},
                PublishResult.values());
    }
}
