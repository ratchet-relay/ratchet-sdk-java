package com.ratchetrelay.client.exception;

import com.ratchetrelay.client.NodeAddress;
import java.util.Optional;

/**
 * A TLS failure: the certificate or key files, the handshake, or a server identity that does not
 * match. A retry does not help until the configuration changes.
 *
 * <p>A failure while connecting to a node names its address: {@link #dialed()} and
 * {@link #advertised()}, as on {@link ConnectionException}.
 */
public final class TlsException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /** Not serialized: {@link NodeAddress} is not serializable. */
    private final transient NodeAddress advertised;

    /** Not serialized: {@link NodeAddress} is not serializable. */
    private final transient NodeAddress dialed;

    /**
     * Makes an exception with a message.
     *
     * @param message what failed
     */
    public TlsException(String message) {
        this(message, null, null, null);
    }

    /**
     * Makes an exception with a message and a cause.
     *
     * @param message what failed
     * @param cause   the exception that caused it
     */
    public TlsException(String message, Throwable cause) {
        this(message, cause, null, null);
    }

    /**
     * Makes an exception about the connection to one node.
     *
     * @param message    what failed
     * @param cause      the exception that caused it, or {@code null}
     * @param advertised the address of the node as the server or the caller named it, or
     *                   {@code null} when unknown
     * @param dialed     the address the client dialed, or {@code null} when the failure is not about
     *                   one connection
     */
    public TlsException(
            String message, Throwable cause, NodeAddress advertised, NodeAddress dialed) {
        super(message, cause);
        this.advertised = advertised;
        this.dialed = dialed;
    }

    /**
     * The address the client dialed when TLS failed: the advertised address after the
     * {@link com.ratchetrelay.client.AddressResolver}.
     *
     * @return the address; empty for a failure that is not about one connection (the certificate or
     *     key files), and after deserialization
     */
    public Optional<NodeAddress> dialed() {
        return Optional.ofNullable(dialed);
    }

    /**
     * The address of the node before the {@link com.ratchetrelay.client.AddressResolver}, as
     * {@link ConnectionException#advertised()}.
     *
     * @return the address; empty for a failure that is not about one connection, and after
     *     deserialization
     */
    public Optional<NodeAddress> advertised() {
        return Optional.ofNullable(advertised);
    }

    /**
     * Always {@code false}.
     *
     * @return {@code false}
     */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
