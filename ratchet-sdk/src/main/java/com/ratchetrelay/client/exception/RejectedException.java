package com.ratchetrelay.client.exception;

import java.util.Objects;

/**
 * An extension of the topic refused a published message (the server's {@code EXT_REJECTED}), for
 * example {@code rr_protobuf} for a value that is not valid under the topic's schema. In a
 * transaction it ends the transaction.
 */
public final class RejectedException extends RatchetException {

    private static final long serialVersionUID = 1L;

    private final String extension;
    private final long code;
    private final String text;

    /**
     * Makes an exception for a refusal the server sent.
     *
     * @param extension the extension that refused
     * @param code      its code, at least 1
     * @param text      its reason, possibly empty
     * @param message   what was refused
     */
    public RejectedException(String extension, long code, String text, String message) {
        super(
                message
                        + ": extension "
                        + extension
                        + " refused it with code "
                        + code
                        + (text.isEmpty() ? "" : ": " + text));
        this.extension = Objects.requireNonNull(extension, "extension");
        this.code = code;
        this.text = Objects.requireNonNull(text, "text");
    }

    /**
     * The extension that refused the message.
     *
     * @return its name, such as {@code rr_protobuf}
     */
    public String extension() {
        return extension;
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
     * The reason the extension gave. It never holds values of the message.
     *
     * @return the text, possibly empty
     */
    public String text() {
        return text;
    }

    /**
     * Always {@code false}: the same message is refused again.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
