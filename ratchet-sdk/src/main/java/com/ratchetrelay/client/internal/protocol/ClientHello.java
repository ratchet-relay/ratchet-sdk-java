package com.ratchetrelay.client.internal.protocol;

/**
 * {@code CLIENT_HELLO}: version (2), reserved (2), capabilities (4). The first frame of a client
 * connection.
 */
public final class ClientHello {

    private ClientHello() {
    }

    /**
     * Encodes the body.
     *
     * @param version      the client protocol version
     * @param capabilities the capability bits, 0 today
     * @return the body
     */
    public static byte[] encode(int version, int capabilities) {
        byte[] out = new byte[Protocol.CLIENT_HELLO_BYTES];
        LittleEndian.putShort(out, 0, version);
        LittleEndian.putInt(out, 4, capabilities);
        return out;
    }
}
