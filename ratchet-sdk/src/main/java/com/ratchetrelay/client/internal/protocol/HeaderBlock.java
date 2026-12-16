package com.ratchetrelay.client.internal.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The header block of a record ({@code include/ratchet/format/hdrblock.h}): count (2), then per
 * header name length (2), name, value length (2), value. Names are 1 to 32 bytes of {@code
 * [A-Za-z0-9._-]}, values up to 512 bytes, and the headers take at most 5408 bytes. A client may
 * send at most 8 headers, none whose name starts with {@code rr.} in any case (the broker keeps
 * them) and no two names that differ only in case ({@code rr_hdrblock_client_check}). A block the
 * server sends may hold more headers and {@code rr.} names.
 */
public final class HeaderBlock {

    /** Most headers a client sends on one message. */
    public static final int CLIENT_COUNT_MAX = 8;

    /** Longest name. */
    public static final int NAME_MAX = 32;

    /** Longest value. */
    public static final int VALUE_MAX = 512;

    /** The names the broker keeps start with this, in any case. */
    public static final String BROKER_PREFIX = "rr.";

    // RR_HDR_ENTRIES_MAX_BYTES: the headers of one block, without its count.
    private static final int ENTRIES_MAX_BYTES = 5408;

    private HeaderBlock() {}

    /**
     * Checks headers against the rules of the server for a message a client sends, and copies them in
     * their iteration order.
     *
     * @param headers the headers; values are kept, not copied
     * @return the headers as a {@link HeaderMap}
     * @throws IllegalArgumentException for headers the server refuses
     */
    public static HeaderMap checkOutgoing(Map<String, byte[]> headers) {
        int n = headers.size();

        if (n == 0) {
            return HeaderMap.EMPTY;
        }

        if (n > CLIENT_COUNT_MAX) {
            throw new IllegalArgumentException(
                    n + " headers: a message may carry at most " + CLIENT_COUNT_MAX);
        }

        String[] names = new String[n];
        byte[][] values = new byte[n][];
        int i = 0;

        for (Map.Entry<String, byte[]> e : headers.entrySet()) {
            if (i == n) {
                throw new IllegalArgumentException("the headers changed while they were read");
            }

            String name = e.getKey();
            byte[] value = e.getValue();
            String which = "header " + (i + 1);

            if (name == null) {
                throw new IllegalArgumentException(which + " has a null name");
            }

            if (!nameOk(name)) {
                throw new IllegalArgumentException(
                        which
                                + ": the name '"
                                + name
                                + "' is not 1 to "
                                + NAME_MAX
                                + " characters of [A-Za-z0-9._-]");
            }

            if (isBrokers(name)) {
                throw new IllegalArgumentException(
                        which
                                + ": the name '"
                                + name
                                + "' starts with '"
                                + BROKER_PREFIX
                                + "', which is kept for the broker");
            }

            for (int j = 0; j < i; j++) {
                if (HeaderMap.sameName(names[j], name)) {
                    throw new IllegalArgumentException(
                            which
                                    + ": the name '"
                                    + name
                                    + "' repeats header "
                                    + (j + 1)
                                    + " ('"
                                    + names[j]
                                    + "'); names compare without case");
                }
            }

            if (value == null) {
                throw new IllegalArgumentException(which + " ('" + name + "') has a null value");
            }

            if (value.length > VALUE_MAX) {
                throw new IllegalArgumentException(
                        which
                                + " ('"
                                + name
                                + "') has a value of "
                                + value.length
                                + " bytes, above "
                                + VALUE_MAX);
            }

            names[i] = name;
            values[i] = value;
            i++;
        }

        if (i != n) {
            throw new IllegalArgumentException("the headers changed while they were read");
        }

        return new HeaderMap(names, values);
    }

    private static boolean nameOk(String name) {
        if (name.isEmpty() || name.length() > NAME_MAX) {
            return false;
        }

        for (int i = 0; i < name.length(); i++) {
            if (!nameCharOk(name.charAt(i))) {
                return false;
            }
        }

        return true;
    }

    private static boolean nameCharOk(int c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '.'
                || c == '_'
                || c == '-';
    }

    private static boolean isBrokers(String name) {
        return name.length() >= BROKER_PREFIX.length()
                && HeaderMap.sameName(name.substring(0, BROKER_PREFIX.length()), BROKER_PREFIX);
    }

    /**
     * The bytes the block of these headers takes, its count included.
     *
     * @param headers headers that passed {@link #checkOutgoing}, or that a block held
     * @return the size
     */
    public static int size(Map<String, byte[]> headers) {
        int size = 2;

        for (Map.Entry<String, byte[]> e : headers.entrySet()) {
            size += 4 + e.getKey().length() + e.getValue().length;
        }

        return size;
    }

    /**
     * Writes the block of these headers, in their iteration order.
     *
     * @return where the block ends
     */
    static int write(byte[] out, int at, Map<String, byte[]> headers) {
        LittleEndian.putShort(out, at, headers.size());
        int p = at + 2;

        for (Map.Entry<String, byte[]> e : headers.entrySet()) {
            String name = e.getKey();
            byte[] value = e.getValue();
            LittleEndian.putShort(out, p, name.length());
            p += 2;

            for (int i = 0; i < name.length(); i++) {
                out[p++] = (byte) name.charAt(i);
            }

            LittleEndian.putShort(out, p, value.length);
            System.arraycopy(value, 0, out, p + 2, value.length);
            p += 2 + value.length;
        }

        return p;
    }

    /**
     * Checks the block that starts at {@code at} as {@code rr_hdrblock_parse} does.
     *
     * @param body  the frame body
     * @param at    where the block starts
     * @param frame the frame name, for messages
     * @return where the block ends
     * @throws com.ratchetrelay.client.exception.ConnectionException for a block the C decoder refuses
     */
    static int end(byte[] body, int at, String frame) {
        if (body.length - at < 2) {
            throw FrameCodec.corrupt(frame + " ends inside its headers");
        }

        int count = LittleEndian.getShort(body, at);
        int p = at + 2;

        for (int i = 0; i < count; i++) {
            if (body.length - p < 2) {
                throw FrameCodec.corrupt(frame + " ends inside its headers");
            }

            int nameLength = LittleEndian.getShort(body, p);
            p += 2;

            if (body.length - p < nameLength + 2 || !nameOk(body, p, nameLength)) {
                throw FrameCodec.corrupt(
                        frame
                                + " with a header name of "
                                + nameLength
                                + " bytes that is not valid");
            }

            p += nameLength;
            int valueLength = LittleEndian.getShort(body, p);
            p += 2;

            if (valueLength > VALUE_MAX || body.length - p < valueLength) {
                throw FrameCodec.corrupt(
                        frame + " with a header value of " + valueLength + " bytes");
            }

            p += valueLength;

            if (p - at - 2 > ENTRIES_MAX_BYTES) {
                throw FrameCodec.corrupt(
                        frame + " with more than " + ENTRIES_MAX_BYTES + " bytes of headers");
            }
        }

        return p;
    }

    private static boolean nameOk(byte[] body, int at, int length) {
        if (length == 0 || length > NAME_MAX) {
            return false;
        }

        for (int i = at; i < at + length; i++) {
            if (!nameCharOk(body[i] & 0xFF)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Reads a block that passed {@link #end}. A name that repeats an earlier one in any case (a
     * message stored before the server refused repeats) keeps the first value. Values are copied out
     * of the body.
     *
     * @param body the frame body
     * @param at   where the block starts
     * @return the headers
     */
    static HeaderMap read(byte[] body, int at) {
        int count = LittleEndian.getShort(body, at);

        if (count == 0) {
            return HeaderMap.EMPTY;
        }

        List<String> names = new ArrayList<>(count);
        List<byte[]> values = new ArrayList<>(count);
        int p = at + 2;

        for (int i = 0; i < count; i++) {
            int nameLength = LittleEndian.getShort(body, p);
            String name = new String(body, p + 2, nameLength, StandardCharsets.US_ASCII);
            p += 2 + nameLength;
            int valueLength = LittleEndian.getShort(body, p);
            byte[] value = new byte[valueLength];
            System.arraycopy(body, p + 2, value, 0, valueLength);
            p += 2 + valueLength;
            boolean repeat = false;

            for (String earlier : names) {
                if (HeaderMap.sameName(earlier, name)) {
                    repeat = true;
                    break;
                }
            }

            if (!repeat) {
                names.add(name);
                values.add(value);
            }
        }

        return new HeaderMap(names.toArray(new String[0]), values.toArray(new byte[0][]));
    }
}
