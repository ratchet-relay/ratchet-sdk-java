package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A list of extension names in a frame: each as length (1) and bytes. At most
 * {@link Protocol#EXTS_MAX}, each a valid name, none twice. The reference is
 * {@code rr_net_ext_names_decode} in {@code src/net/client_ext_frame.c}.
 */
final class ExtensionNames {

    private ExtensionNames() {}

    static List<String> decode(byte[] body, int at, int count, String frame) {
        if (count > Protocol.EXTS_MAX) {
            throw FrameCodec.corrupt(frame + " with " + count + " extensions");
        }

        List<String> out = new ArrayList<>(count);
        Set<String> seen = new HashSet<>();
        int p = at;

        for (int i = 0; i < count; i++) {
            if (p >= body.length) {
                throw FrameCodec.corrupt(frame + " ends inside its extension names");
            }

            int length = body[p++] & 0xFF;

            if (length == 0 || length > Protocol.EXT_NAME_MAX || length > body.length - p) {
                throw FrameCodec.corrupt(frame + " with an extension name of " + length + " bytes");
            }

            String name = Names.text(body, p, length);
            p += length;

            try {
                Names.extensionName(name);
            } catch (IllegalArgumentException e) {
                throw FrameCodec.corrupt(frame + ": " + e.getMessage());
            }

            if (!seen.add(name)) {
                throw FrameCodec.corrupt(frame + " names extension '" + name + "' twice");
            }

            out.add(name);
        }

        return out;
    }

    static int size(List<String> names) {
        int n = 0;

        for (String s : names) {
            n += 1 + s.length();
        }

        return n;
    }

    static void encode(List<String> names, byte[] out, int at) {
        int p = at;

        for (String s : names) {
            byte[] b = Names.bytes(s);
            out[p++] = (byte) b.length;
            System.arraycopy(b, 0, out, p, b.length);
            p += b.length;
        }
    }
}
