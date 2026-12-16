package com.ratchetrelay.client.internal.protocol;

import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code PUBLISH}: request id (4), mode (1), ack (1), count (2), then each message: topic length
 * (1), topic, one record. A record ({@code include/ratchet/format/record.h}, zero deltas): offset,
 * sequence and time deltas (4 each, zero), payload tag (4, zero), id (16), header block ({@link
 * HeaderBlock}, the message's headers in their order), key length (4, zero: the SDK sends no key),
 * value length (4), value. And its reply {@code PUBLISH_OK}: request id (4), count (2), reserved
 * (2), one status byte per message.
 */
public final class PublishFrame {

    /** Most messages in one {@code PUBLISH}. */
    public static final int COUNT_MAX = 512;

    /** Mode: one message that is its own transaction. */
    public static final int MODE_ALONE = 0;

    /** Mode: messages of the open transaction of the connection. */
    public static final int MODE_IN_TXN = 1;

    /** Ack: the reply comes once the message is stored. */
    public static final int ACK_COMMIT = 1;

    /** Ack: no reply, except a {@code REDIRECT}. Only for {@link #MODE_ALONE}. */
    public static final int ACK_NONE = 2;

    /** Status of a staged message. */
    public static final int STATUS_OK = 0;

    /** Status of a message whose id the transaction already holds. */
    public static final int STATUS_CONFLICT = 1;

    /** The bytes of the {@code PUBLISH} head. */
    public static final int FIXED = 8;

    private static final int OK_FIXED = 8;
    private static final int RECORD_FIXED = 32;
    private static final int ID_OFFSET = 16;
    private static final int ID_BYTES = 16;

    private PublishFrame() {}

    /**
     * The bytes one message takes in a {@code PUBLISH}: its headers count, as they do in the frame
     * limit of the server (not in the topic's maximum message size).
     *
     * @param topicBytes the length of the topic name
     * @param message    the message
     * @return the size
     */
    public static long messageBytes(int topicBytes, OutgoingMessage message) {
        return 1L
                + topicBytes
                + RECORD_FIXED
                + HeaderBlock.size(message.headers())
                + 8
                + message.value().length;
    }

    /**
     * Encodes a {@code PUBLISH} of messages for one topic.
     *
     * @param requestId the request id
     * @param mode      {@link #MODE_ALONE} or {@link #MODE_IN_TXN}
     * @param ack       {@link #ACK_COMMIT} or {@link #ACK_NONE}
     * @param topic     a name that passed {@link Names#topicName(String, String)}
     * @param messages  1 to {@link #COUNT_MAX} messages
     * @return the body
     */
    public static byte[] encode(
            int requestId, int mode, int ack, String topic, List<OutgoingMessage> messages) {
        if (messages.isEmpty() || messages.size() > COUNT_MAX) {
            throw new IllegalArgumentException(
                    "a PUBLISH holds 1 to " + COUNT_MAX + " messages: " + messages.size());
        }

        byte[] name = Names.bytes(topic);
        long size = FIXED;

        for (OutgoingMessage m : messages) {
            size += messageBytes(name.length, m);
        }

        if (size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("a PUBLISH of " + size + " bytes is too large");
        }

        byte[] out = new byte[(int) size];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = (byte) mode;
        out[5] = (byte) ack;
        LittleEndian.putShort(out, 6, messages.size());
        int at = FIXED;

        for (OutgoingMessage m : messages) {
            out[at] = (byte) name.length;
            System.arraycopy(name, 0, out, at + 1, name.length);
            at += 1 + name.length;
            // Deltas and the payload tag stay zero.
            System.arraycopy(m.id().toBytes(), 0, out, at + ID_OFFSET, ID_BYTES);
            at = HeaderBlock.write(out, at + RECORD_FIXED, m.headers());
            LittleEndian.putInt(out, at + 4, m.value().length); // the key length stays zero
            at += 8;
            System.arraycopy(m.value(), 0, out, at, m.value().length);
            at += m.value().length;
        }

        return out;
    }

    /** A decoded {@code PUBLISH}. Tests use it to play a server. */
    public static final class Request {
        public final int requestId;
        public final int mode;
        public final int ack;
        public final List<String> topics;
        public final List<OutgoingMessage> messages;

        Request(
                int requestId,
                int mode,
                int ack,
                List<String> topics,
                List<OutgoingMessage> messages) {
            this.requestId = requestId;
            this.mode = mode;
            this.ack = ack;
            this.topics = topics;
            this.messages = messages;
        }
    }

    /**
     * Decodes a {@code PUBLISH} made by {@link #encode}: records with no key, headers checked as
     * {@link OutgoingMessage#of(MessageId, byte[], java.util.Map)} does. Tests use it to play a
     * server.
     *
     * @param body the body
     * @return the request
     */
    public static Request decode(byte[] body) {
        if (body.length < FIXED) {
            throw FrameCodec.corrupt("PUBLISH of " + body.length + " bytes");
        }

        int count = LittleEndian.getShort(body, 6);
        List<String> topics = new ArrayList<>(count);
        List<OutgoingMessage> messages = new ArrayList<>(count);
        int at = FIXED;

        for (int i = 0; i < count; i++) {
            int n = body[at] & 0xFF;
            topics.add(Names.text(body, at + 1, n));
            at += 1 + n;
            byte[] id = new byte[ID_BYTES];
            System.arraycopy(body, at + ID_OFFSET, id, 0, ID_BYTES);

            int headersAt = at + RECORD_FIXED;
            at = HeaderBlock.end(body, headersAt, "PUBLISH");
            HeaderMap headers = HeaderBlock.read(body, headersAt);
            int keyLength = LittleEndian.getInt(body, at);
            int valueLength = LittleEndian.getInt(body, at + 4);
            at += 8 + keyLength;
            byte[] value = new byte[valueLength];
            System.arraycopy(body, at, value, 0, valueLength);
            at += valueLength;
            messages.add(OutgoingMessage.of(MessageId.fromBytes(id), value, headers));
        }

        if (at != body.length) {
            throw FrameCodec.corrupt(
                    "PUBLISH with " + (body.length - at) + " bytes after its messages");
        }

        return new Request(LittleEndian.getInt(body, 0), body[4], body[5], topics, messages);
    }

    /**
     * Decodes the statuses of a {@code PUBLISH_OK}.
     *
     * @param body the body
     * @return one status per message
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static byte[] decodeOk(byte[] body) {
        if (body.length < OK_FIXED || LittleEndian.getShort(body, 6) != 0) {
            throw FrameCodec.corrupt(
                    "PUBLISH_OK of " + body.length + " bytes or with reserved bytes set");
        }

        int n = LittleEndian.getShort(body, 4);

        if (n > COUNT_MAX || body.length != OK_FIXED + n) {
            throw FrameCodec.corrupt(
                    "PUBLISH_OK of " + body.length + " bytes with " + n + " statuses");
        }

        byte[] statuses = new byte[n];
        System.arraycopy(body, OK_FIXED, statuses, 0, n);
        return statuses;
    }

    /** Encodes a {@code PUBLISH_OK}. Tests use it to play a server. */
    public static byte[] encodeOk(int requestId, byte[] statuses) {
        byte[] out = new byte[OK_FIXED + statuses.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, statuses.length);
        System.arraycopy(statuses, 0, out, OK_FIXED, statuses.length);
        return out;
    }
}
