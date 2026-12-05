package com.ratchetrelay.client.internal.net;

import com.ratchetrelay.client.exception.RatchetException;

/**
 * Receives what the reader thread of a {@link Connection} reads, other than {@code PING} and
 * {@code PONG}, which the connection handles itself. Called on the reader thread: do not block.
 */
public interface FrameHandler {

    /**
     * A frame arrived.
     *
     * @param connection the connection
     * @param type       the frame type
     * @param body       the body
     */
    void onFrame(Connection connection, int type, byte[] body);

    /**
     * The connection is closed. Called once.
     *
     * @param connection the connection
     * @param cause      why, or {@code null} for a close by this client
     */
    void onClosed(Connection connection, RatchetException cause);
}
