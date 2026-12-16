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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
