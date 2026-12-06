package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Arrays;
import java.util.Objects;

/**
 * The answer of an extension op to {@link Extensions#call} or {@link Extensions#callGlobal}: a code
 * of 0 with a body, or a code of the extension with a text.
 */
public final class ExtensionReply {

    static {
        Values.registerExtensionReply(ExtensionReply::new);
    }

    private final long code;
    private final String text;
    private final byte[] body;

    private ExtensionReply(long code, String text, byte[] body) {
        this.code = code;
        this.text = text;
        this.body = body;
    }

    /**
     * The code of the op: 0 for success, else a code of the extension, whose meaning the extension
     * defines.
     *
     * @return the code (an unsigned 32-bit number)
     */
    public long code() {
        return code;
    }

    /**
     * Why the op failed. It never holds payload values.
     *
     * @return the text, empty on success
     */
    public String text() {
        return text;
    }

    /**
     * What the op answered, in a form the extension defines. The array is the SDK's own, not a copy.
     *
     * @return the body, empty on a failure
     */
    public byte[] body() {
        return body;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ExtensionReply)) {
            return false;
        }

        ExtensionReply other = (ExtensionReply) o;
        return code == other.code && text.equals(other.text) && Arrays.equals(body, other.body);
    }

    @Override
    public int hashCode() {
        return Objects.hash(code, text) * 31 + Arrays.hashCode(body);
    }

    @Override
    public String toString() {
        return code == 0
                ? "ExtensionReply{ok, " + body.length + " bytes}"
                : "ExtensionReply{code=" + code + ", text=" + text + "}";
    }
}
