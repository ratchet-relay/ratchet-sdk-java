package com.ratchetrelay.client.internal.protocol;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads {@code frame-vectors.txt}, made from the server's C codecs by
 * {@code src/test/c/gen-frame-vectors.sh}.
 */
final class FrameVectors {

    /** A header and what the C decoder said about it. */
    static final class HeaderVector {
        final boolean cAccepts;
        final byte[] bytes;

        HeaderVector(boolean cAccepts, byte[] bytes) {
            this.cAccepts = cAccepts;
            this.bytes = bytes;
        }

        int type() {
            return bytes[1] & 0xFF;
        }

        @Override
        public String toString() {
            return (cAccepts ? "ok " : "corrupt ") + hex(bytes);
        }
    }

    final Map<String, byte[]> frames = new LinkedHashMap<>();
    final List<HeaderVector> headers = new ArrayList<>();
    final Map<String, Integer> frameTypes = new LinkedHashMap<>();
    final Map<String, Integer> errorCodes = new LinkedHashMap<>();

    static FrameVectors load() {
        FrameVectors v = new FrameVectors();
        try (InputStream in = FrameVectors.class.getResourceAsStream("frame-vectors.txt")) {
            if (in == null) {
                throw new IllegalStateException("frame-vectors.txt is missing: run src/test/c/gen-frame-vectors.sh");
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split(" ");
                switch (f[0]) {
                    case "frame":
                        v.frames.put(f[1], unhex(f[2]));
                        break;
                    case "header":
                        v.headers.add(new HeaderVector(f[1].equals("ok"), unhex(f[2])));
                        break;
                    case "frametype":
                        v.frameTypes.put(f[1], Integer.valueOf(f[2]));
                        break;
                    case "errorcode":
                        v.errorCodes.put(f[1], Integer.valueOf(f[2]));
                        break;
                    default:
                        throw new IllegalStateException("unknown vector line: " + line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return v;
    }

    byte[] frame(String name) {
        byte[] f = frames.get(name);
        if (f == null) {
            throw new IllegalStateException("no frame vector " + name);
        }
        return f;
    }

    static byte[] unhex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xFF));
        }
        return sb.toString();
    }
}
