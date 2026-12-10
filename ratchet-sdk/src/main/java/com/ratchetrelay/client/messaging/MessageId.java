package com.ratchetrelay.client.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * The 16-byte id of a message, which the server uses as its idempotency key: a message whose id is
 * already stored is not stored again. The caller chooses it, so a message sent again after a failure
 * keeps its id. Never all zeros.
 *
 * <p>{@link #random()} makes a new id. {@link #fromParts(String...)} makes a stable id from the parts
 * that identify the message in the application (an order number and an event name, for example), so
 * that a process that starts again sends the same id for the same event.
 */
public final class MessageId {

    /** The tag hashed before the parts of {@link #fromParts(String...)}: version 1 of the algorithm. */
    private static final byte[] FROM_TAG = "ratchet.message-id.v1".getBytes(StandardCharsets.UTF_8);

    private static final int BYTES = 16;

    private final byte[] bytes;

    private MessageId(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * Makes a random id: a UUID version 4.
     *
     * @return a new id
     */
    public static MessageId random() {
        return of(UUID.randomUUID());
    }

    /**
     * Makes an id from a UUID: its 16 bytes, most significant first.
     *
     * @param uuid the UUID, not the nil UUID
     * @return the id
     * @throws IllegalArgumentException for the nil UUID (all zeros)
     */
    public static MessageId of(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        byte[] b =
                ByteBuffer.allocate(BYTES)
                        .putLong(uuid.getMostSignificantBits())
                        .putLong(uuid.getLeastSignificantBits())
                        .array();
        return checked(b);
    }

    /**
     * Makes an id from 16 bytes. The array is copied.
     *
     * @param bytes 16 bytes, not all zero
     * @return the id
     * @throws IllegalArgumentException when there are not 16 bytes, or all are zero
     */
    public static MessageId fromBytes(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");

        if (bytes.length != BYTES) {
            throw new IllegalArgumentException("a message id has 16 bytes, not " + bytes.length);
        }

        return checked(bytes.clone());
    }

    /**
     * Makes a stable id from the parts that identify a message. Equal parts give equal ids, in every
     * Ratchet SDK; the algorithm and test vectors are in the SDK documentation:
     * <ol>
     * <li>The input is the UTF-8 bytes of {@code ratchet.message-id.v1}, then for each part its UTF-8
     * length as a 4-byte little-endian unsigned integer and its UTF-8 bytes. The length keeps
     * {@code ("ab", "c")} and {@code ("a", "bc")} apart.</li>
     * <li>The hash is the SHA-256 of the input.</li>
     * <li>The id is the first 16 bytes of the hash, made a UUID version 8 (RFC 9562): the high four
     * bits of byte 6 become {@code 1000}, the high two bits of byte 8 become {@code 10}.</li>
     * </ol>
     * Text is not normalized: the same text in another Unicode normal form gives another id.
     *
     * @param parts at least one part; an empty part is allowed
     * @return the id
     * @throws IllegalArgumentException when there is no part
     * @throws NullPointerException     when a part is null
     */
    public static MessageId fromParts(String... parts) {
        Objects.requireNonNull(parts, "parts");

        if (parts.length == 0) {
            throw new IllegalArgumentException("MessageId.fromParts needs at least one part");
        }

        MessageDigest sha;

        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime has SHA-256", e);
        }

        sha.update(FROM_TAG);
        byte[] length = new byte[4];

        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null) {
                throw new NullPointerException("part " + i + " is null");
            }

            byte[] p = parts[i].getBytes(StandardCharsets.UTF_8);
            length[0] = (byte) p.length;
            length[1] = (byte) (p.length >>> 8);
            length[2] = (byte) (p.length >>> 16);
            length[3] = (byte) (p.length >>> 24);
            sha.update(length);
            sha.update(p);
        }

        byte[] id = Arrays.copyOf(sha.digest(), BYTES);
        id[6] = (byte) ((id[6] & 0x0F) | 0x80);
        id[8] = (byte) ((id[8] & 0x3F) | 0x80);
        return new MessageId(id);
    }

    private static MessageId checked(byte[] b) {
        for (byte x : b) {
            if (x != 0) {
                return new MessageId(b);
            }
        }

        throw new IllegalArgumentException("a message id must not be all zeros");
    }

    /**
     * The id as a UUID.
     *
     * @return the UUID of the 16 bytes, most significant first
     */
    public UUID toUuid() {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        return new UUID(b.getLong(), b.getLong());
    }

    /**
     * The 16 bytes of the id.
     *
     * @return a new copy
     */
    public byte[] toBytes() {
        return bytes.clone();
    }

    /**
     * The id in UUID text form, such as {@code 0f8e2a4c-...}.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return toUuid().toString();
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof MessageId && Arrays.equals(bytes, ((MessageId) o).bytes));
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }
}
