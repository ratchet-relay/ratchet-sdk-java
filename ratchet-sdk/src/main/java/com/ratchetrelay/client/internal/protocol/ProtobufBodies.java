package com.ratchetrelay.client.internal.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The request and reply bodies of the {@code rr_protobuf} ops ({@code src/extension/rr_protobuf/
 * rr_protobuf_ops.h} and {@code rr_protobuf_blob.h}), little endian:
 * <ul>
 * <li>register: a bundle; reply u32 version.</li>
 * <li>deprecate, retire, purge: u32 version; reply empty.</li>
 * <li>show: u32 version, 0 for the newest that is not retired; reply u32 version, u8 state, 3 zero
 * bytes, bundle.</li>
 * <li>list: empty; reply u32 count, then per version u32 number, u8 state, 3 zero bytes.</li>
 * </ul>
 * A bundle is u16 root length, root, u16 file count, then per file u16 name length, u32 text
 * length, name, text.
 */
public final class ProtobufBodies {

    /** The extension name. */
    public static final String EXTENSION = "rr_protobuf";

    /** Most files in a bundle. */
    public static final int FILES_MAX = 32;

    /** Most bytes of a root message or file name. */
    public static final int NAME_MAX = 255;

    /** The highest state number: retired. */
    public static final int STATE_MAX = 2;

    private ProtobufBodies() {}

    /** A version and its state number. */
    public static final class Version {
        private final long number;
        private final int state;

        Version(long number, int state) {
            this.number = number;
            this.state = state;
        }

        public long number() {
            return number;
        }

        public int state() {
            return state;
        }
    }

    /** A version of a show reply with its bundle. */
    public static final class Shown {
        private final Version version;
        private final String root;
        private final Map<String, String> files;

        Shown(Version version, String root, Map<String, String> files) {
            this.version = version;
            this.root = root;
            this.files = files;
        }

        public Version version() {
            return version;
        }

        public String root() {
            return root;
        }

        /** Unmodifiable, in bundle order. */
        public Map<String, String> files() {
            return files;
        }
    }

    /**
     * Encodes a bundle. The names and the root must have 1 to 255 UTF-8 bytes; the caller checks.
     *
     * @param root  the root message
     * @param files file name to text, in order
     * @return the body
     */
    public static byte[] bundle(String root, Map<String, String> files) {
        byte[] r = root.getBytes(StandardCharsets.UTF_8);
        List<byte[]> parts = new ArrayList<>(files.size() * 2);
        long size = 2L + r.length + 2;

        for (Map.Entry<String, String> f : files.entrySet()) {
            byte[] n = f.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] t = f.getValue().getBytes(StandardCharsets.UTF_8);
            parts.add(n);
            parts.add(t);
            size += 6L + n.length + t.length;
        }

        if (size > ExtCommand.BODY_MAX) {
            throw new IllegalArgumentException(
                    "the schema files take "
                            + size
                            + " bytes; a request takes at most "
                            + ExtCommand.BODY_MAX);
        }

        byte[] out = new byte[(int) size];
        LittleEndian.putShort(out, 0, r.length);
        System.arraycopy(r, 0, out, 2, r.length);
        int p = 2 + r.length;
        LittleEndian.putShort(out, p, files.size());
        p += 2;

        for (int i = 0; i < parts.size(); i += 2) {
            byte[] n = parts.get(i);
            byte[] t = parts.get(i + 1);
            LittleEndian.putShort(out, p, n.length);
            LittleEndian.putInt(out, p + 2, t.length);
            p += 6;
            System.arraycopy(n, 0, out, p, n.length);
            p += n.length;
            System.arraycopy(t, 0, out, p, t.length);
            p += t.length;
        }

        return out;
    }

    /**
     * Encodes a version number.
     *
     * @param version 0 to 4,294,967,295
     * @return the body
     */
    public static byte[] version(long version) {
        byte[] out = new byte[4];
        LittleEndian.putInt(out, 0, (int) version);
        return out;
    }

    /**
     * Decodes the reply of register.
     *
     * @param body the reply
     * @return the version
     * @throws IllegalArgumentException when it is not 4 bytes
     */
    public static long decodeVersion(byte[] body) {
        if (body.length != 4) {
            throw new IllegalArgumentException("a version reply of " + body.length + " bytes");
        }

        return LittleEndian.getUnsignedInt(body, 0);
    }

    /**
     * Decodes the reply of list.
     *
     * @param body the reply
     * @return the versions, in order
     * @throws IllegalArgumentException for a malformed reply
     */
    public static List<Version> decodeList(byte[] body) {
        if (body.length < 4) {
            throw new IllegalArgumentException("a list reply of " + body.length + " bytes");
        }

        long count = LittleEndian.getUnsignedInt(body, 0);

        if (body.length != 4 + count * 8) {
            throw new IllegalArgumentException(
                    "a list reply of " + body.length + " bytes with " + count + " versions");
        }

        List<Version> out = new ArrayList<>((int) count);

        for (int i = 0; i < count; i++) {
            out.add(versionAt(body, 4 + i * 8));
        }

        return Collections.unmodifiableList(out);
    }

    /**
     * Decodes the reply of show.
     *
     * @param body the reply
     * @return the version with its bundle
     * @throws IllegalArgumentException for a malformed reply
     */
    public static Shown decodeShow(byte[] body) {
        if (body.length < 8 + 4) {
            throw new IllegalArgumentException("a show reply of " + body.length + " bytes");
        }

        Version v = versionAt(body, 0);
        int p = 8;
        int rootLength = LittleEndian.getShort(body, p);
        p += 2;

        if (body.length - p < rootLength + 2) {
            throw new IllegalArgumentException("a show reply that ends inside its root name");
        }

        String root = new String(body, p, rootLength, StandardCharsets.UTF_8);
        p += rootLength;
        int count = LittleEndian.getShort(body, p);
        p += 2;
        Map<String, String> files = new LinkedHashMap<>();

        for (int i = 0; i < count; i++) {
            if (body.length - p < 6) {
                throw new IllegalArgumentException("a show reply that ends inside its files");
            }

            int nameLength = LittleEndian.getShort(body, p);
            long textLength = LittleEndian.getUnsignedInt(body, p + 2);
            p += 6;

            if (body.length - p < nameLength + textLength) {
                throw new IllegalArgumentException("a show reply that ends inside file " + (i + 1));
            }

            String name = new String(body, p, nameLength, StandardCharsets.UTF_8);
            p += nameLength;
            String text = new String(body, p, (int) textLength, StandardCharsets.UTF_8);
            p += (int) textLength;

            if (files.put(name, text) != null) {
                throw new IllegalArgumentException(
                        "a show reply that names file '" + name + "' twice");
            }
        }

        if (p != body.length) {
            throw new IllegalArgumentException(
                    "a show reply with " + (body.length - p) + " bytes after its files");
        }

        return new Shown(v, root, Collections.unmodifiableMap(files));
    }

    private static Version versionAt(byte[] body, int at) {
        int state = body[at + 4] & 0xFF;

        if (state > STATE_MAX || body[at + 5] != 0 || body[at + 6] != 0 || body[at + 7] != 0) {
            throw new IllegalArgumentException(
                    "a version with state " + state + " or reserved bytes set");
        }

        return new Version(LittleEndian.getUnsignedInt(body, at), state);
    }
}
