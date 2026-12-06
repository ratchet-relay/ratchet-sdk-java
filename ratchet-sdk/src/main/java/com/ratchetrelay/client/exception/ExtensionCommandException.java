package com.ratchetrelay.client.exception;

import java.util.Objects;

/**
 * An op of a server extension failed: the extension answered with a code of its own and a text. Only
 * the typed extension calls throw it, such as
 * {@link com.ratchetrelay.client.extension.protobuf.ProtobufSchemas}; the generic
 * {@link com.ratchetrelay.client.admin.Extensions#call} returns the code in its reply instead.
 */
public final class ExtensionCommandException extends RatchetException {

    private static final long serialVersionUID = 1L;

    private final String extension;
    private final String op;
    private final long code;
    private final String text;
    private final boolean retryable;

    /**
     * Makes an exception for a failure the extension sent.
     *
     * @param extension the extension
     * @param op        the op
     * @param code      its code, 1 or more
     * @param text      its reason, possibly empty
     * @param retryable whether the same call may succeed, for the extension's code
     * @param message   what failed
     */
    public ExtensionCommandException(
            String extension,
            String op,
            long code,
            String text,
            boolean retryable,
            String message) {
        super(
                message
                        + ": "
                        + extension
                        + " "
                        + op
                        + " failed with code "
                        + code
                        + (text.isEmpty() ? "" : ": " + text));
        this.extension = Objects.requireNonNull(extension, "extension");
        this.op = Objects.requireNonNull(op, "op");
        this.code = code;
        this.text = Objects.requireNonNull(text, "text");
        this.retryable = retryable;
    }

    /**
     * The extension.
     *
     * @return its name, such as {@code rr_protobuf}
     */
    public String extension() {
        return extension;
    }

    /**
     * The op that failed.
     *
     * @return the op name, such as {@code register}
     */
    public String op() {
        return op;
    }

    /**
     * The code of the extension: what it means depends on the extension.
     *
     * @return the code, 1 or more (an unsigned 32-bit number)
     */
    public long code() {
        return code;
    }

    /**
     * The reason the extension gave. It never holds payload values.
     *
     * @return the text, possibly empty
     */
    public String text() {
        return text;
    }

    /**
     * Whether the same call may succeed, as the extension defines for the code; for
     * {@code rr_protobuf}, a conflict with another change or a lost leadership.
     *
     * @return {@code true} when a retry may succeed
     */
    @Override
    public boolean isRetryable() {
        return retryable;
    }
}
