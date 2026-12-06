package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.impl.Values;
import java.util.Arrays;
import java.util.Objects;

/**
 * The id of a prepared transaction, from {@link Session#prepare()}. Store it, then decide the
 * transaction with {@link com.ratchetrelay.client.RatchetClient#commitPrepared(TransactionId)} or
 * {@link com.ratchetrelay.client.RatchetClient#rollbackPrepared(TransactionId)}, from any client with
 * the same certificate. Its text form is 24 lowercase hexadecimal characters.
 */
public final class TransactionId {

    private static final int BYTES = 12;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    static {
        Values.registerTransactionId(
                new Values.TransactionIdCodec() {
                    @Override
                    public TransactionId fromWire(byte[] id) {
                        return checked(id.clone());
                    }

                    @Override
                    public byte[] toWire(TransactionId id) {
                        return id.bytes.clone();
                    }
                });
    }

    /** Group id (4 bytes) and log index (8 bytes), little endian, as on the wire. */
    private final byte[] bytes;

    private TransactionId(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * Reads the text form.
     *
     * @param text 24 hexadecimal characters, as {@link #toString()} gives them (either case)
     * @return the id
     * @throws IllegalArgumentException when the text is not a transaction id
     */
    public static TransactionId parse(String text) {
        Objects.requireNonNull(text, "text");

        if (text.length() != BYTES * 2) {
            throw new IllegalArgumentException(
                    "a transaction id has 24 hexadecimal characters: '" + text + "'");
        }

        byte[] b = new byte[BYTES];

        for (int i = 0; i < BYTES; i++) {
            int hi = Character.digit(text.charAt(2 * i), 16);
            int lo = Character.digit(text.charAt(2 * i + 1), 16);

            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException(
                        "a transaction id has only hexadecimal characters: '" + text + "'");
            }

            b[i] = (byte) (hi << 4 | lo);
        }

        return checked(b);
    }

    /** A real id names a data group (not 0) and a log index (not 0). */
    private static TransactionId checked(byte[] b) {
        if (b.length != BYTES) {
            throw new IllegalArgumentException("a transaction id has 12 bytes, not " + b.length);
        }

        boolean group = b[0] != 0 || b[1] != 0 || b[2] != 0 || b[3] != 0;
        boolean index = false;

        for (int i = 4; i < BYTES; i++) {
            index |= b[i] != 0;
        }

        if (!group || !index) {
            throw new IllegalArgumentException("not a transaction id: its group or log index is 0");
        }

        return new TransactionId(b);
    }

    /**
     * The text form: 24 lowercase hexadecimal characters.
     *
     * @return the text
     */
    @Override
    public String toString() {
        char[] out = new char[BYTES * 2];

        for (int i = 0; i < BYTES; i++) {
            out[2 * i] = HEX[(bytes[i] >> 4) & 0xF];
            out[2 * i + 1] = HEX[bytes[i] & 0xF];
        }

        return new String(out);
    }

    @Override
    public boolean equals(Object o) {
        return this == o
                || (o instanceof TransactionId && Arrays.equals(bytes, ((TransactionId) o).bytes));
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }
}
