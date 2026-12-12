package com.ratchetrelay.client.exception;

import com.ratchetrelay.client.NodeAddress;
import java.util.Objects;
import java.util.Optional;

/**
 * A connect, read or write failed or timed out, or the server sent bytes that break the protocol.
 * The connection is closed. A retry on a new connection may succeed.
 *
 * <p>When the failure belongs to one connection, {@link #dialed()} names the address the client
 * dialed and {@link #advertised()} the address the server or the caller named for that node, before
 * the {@link com.ratchetrelay.client.AddressResolver}. {@link #failure()} says what failed.
 */
public final class ConnectionException extends RatchetException {

    private static final long serialVersionUID = 1L;

    /**
     * What failed. The client sorts a failure from the exception the platform gave it, which is the
     * {@linkplain Throwable#getCause() cause} when there is one: read the cause for the detail.
     *
     * <p>For a connect that failed, the platform tells {@link #REFUSED}, {@link #UNREACHABLE} and
     * a timeout of the operating system apart mostly by the text of its message. The client gives
     * one of them only when that text names it, and {@link #OTHER} when it does not: a kind is
     * never a guess, but on a platform with other texts a refusal can arrive as {@code OTHER}.
     */
    public enum Failure {
        /** The host name of the dialed address did not resolve to an IP address. */
        UNKNOWN_HOST,
        /** The address refused the connection: nothing listens on the port. */
        REFUSED,
        /** No route leads to the address: the host or its network cannot be reached. */
        UNREACHABLE,
        /**
         * The time ran out: the connect timeout before the connection was open, or the request
         * timeout while waiting for a reply or a {@code PONG}. After a request timed out its outcome
         * is unknown.
         */
        TIMED_OUT,
        /**
         * The connection was lost after it was open: a read or a write failed, the server closed it,
         * or this client closed it while a request waited.
         */
        CLOSED,
        /** The server sent bytes that break the protocol, or an answer the request does not allow. */
        PROTOCOL,
        /**
         * Anything else: a failure that is not about one connection (no node of a list could be
         * reached, the waiting thread was interrupted, a subscription is connecting again), or one
         * the client cannot sort.
         */
        OTHER
    }

    private final Failure failure;

    /** Not serialized: {@link NodeAddress} is not serializable. */
    private final transient NodeAddress advertised;

    /** Not serialized: {@link NodeAddress} is not serializable. */
    private final transient NodeAddress dialed;

    /**
     * Makes an exception with a message, {@link Failure#OTHER} and no address.
     *
     * @param message what failed
     */
    public ConnectionException(String message) {
        this(message, null, Failure.OTHER, null, null);
    }

    /**
     * Makes an exception with a message and a cause, {@link Failure#OTHER} and no address.
     *
     * @param message what failed
     * @param cause   the exception that caused it
     */
    public ConnectionException(String message, Throwable cause) {
        this(message, cause, Failure.OTHER, null, null);
    }

    /**
     * Makes an exception about one connection.
     *
     * @param message    what failed
     * @param cause      the exception that caused it, or {@code null}
     * @param failure    what failed, as a kind
     * @param advertised the address of the node as the server or the caller named it, or
     *                   {@code null} when unknown
     * @param dialed     the address the client dialed, or {@code null} when the failure is not about
     *                   one connection
     */
    public ConnectionException(
            String message,
            Throwable cause,
            Failure failure,
            NodeAddress advertised,
            NodeAddress dialed) {
        super(message, cause);
        this.failure = Objects.requireNonNull(failure, "failure");
        this.advertised = advertised;
        this.dialed = dialed;
    }

    /**
     * What failed, as a kind.
     *
     * @return the kind; {@link Failure#OTHER} when the client cannot sort the failure
     */
    public Failure failure() {
        return failure;
    }

    /**
     * The address the client dialed for the connection that failed: the advertised address after
     * the {@link com.ratchetrelay.client.AddressResolver}.
     *
     * @return the address; empty when the failure is not about one connection, and after
     *     deserialization
     */
    public Optional<NodeAddress> dialed() {
        return Optional.ofNullable(dialed);
    }

    /**
     * The address of the node before the {@link com.ratchetrelay.client.AddressResolver}: as a
     * server named it (in a redirect or the node list) or as the caller gave it (a node of the
     * builder, the node of a call that asks one node). It equals {@link #dialed()} when no resolver
     * changed it. When the resolver maps two advertised addresses to one dialed address, it is the
     * one the client resolved last before it opened the connection.
     *
     * @return the address; empty when the failure is not about one connection or the client does
     *     not know the advertised address, and after deserialization
     */
    public Optional<NodeAddress> advertised() {
        return Optional.ofNullable(advertised);
    }

    /**
     * Always {@code true}: a new connection may succeed.
     *
     * @return {@code true}
     */
    @Override
    public boolean isRetryable() {
        return true;
    }
}
