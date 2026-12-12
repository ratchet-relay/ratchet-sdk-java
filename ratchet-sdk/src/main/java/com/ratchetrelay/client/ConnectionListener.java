package com.ratchetrelay.client;

import com.ratchetrelay.client.exception.RatchetException;

/**
 * Hears of every connection a client tries to open: set it with
 * {@link RatchetClient.Builder#connectionListener(ConnectionListener)}. A client opens connections
 * as it needs them: to the nodes of the builder, to a node a server redirects it to, to the node of
 * a call that asks one node, one for each session and each subscription, and again after a
 * connection was lost. So one address can be reported many times.
 *
 * <p>Both addresses are given: the one the server or the caller named for the node
 * ({@code advertised}) and the one the client dialed after the {@link AddressResolver}
 * ({@code dialed}). They are equal when no resolver changed the address.
 *
 * <p>The methods run on the thread that dialed, which can be the thread of a caller or one of the
 * client's own, and from several threads at once. They must return quickly: while one runs, other
 * calls of the client that need a new connection can wait. An exception a method throws is logged
 * and ignored. Both methods do nothing by default.
 */
public interface ConnectionListener {

    /**
     * A connection is open: TCP, TLS, the check of the server identity and the hello are done.
     *
     * @param advertised the address of the node before the {@link AddressResolver}
     * @param dialed     the address the client dialed
     */
    default void connected(NodeAddress advertised, NodeAddress dialed) {}

    /**
     * A connection could not be opened. A connection that is lost after it was open is not
     * reported.
     *
     * @param advertised the address of the node before the {@link AddressResolver}
     * @param dialed     the address the client dialed
     * @param cause      why: a {@link com.ratchetrelay.client.exception.ConnectionException} (its
     *                   {@code failure()} says what failed), a
     *                   {@link com.ratchetrelay.client.exception.TlsException}, or a
     *                   {@link com.ratchetrelay.client.exception.ServerException} when the node
     *                   refused the client at the hello
     */
    default void failed(NodeAddress advertised, NodeAddress dialed, RatchetException cause) {}
}
