package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.internal.net.Connection;
import com.ratchetrelay.client.internal.net.FrameHandler;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.protocol.FrameType;

import java.time.Duration;
import java.util.List;

import javax.net.ssl.SSLContext;

/**
 * The {@link RatchetClient} behind the builder. Slice 1: one connection, its limits, and close.
 */
public final class ClientImpl implements RatchetClient {

    private static final System.Logger LOG = System.getLogger("com.ratchetrelay.client");

    private final Connection connection;
    private final ServerLimits limits;
    @SuppressWarnings("unused") // Used by redirects and requests in later slices.
    private final AddressResolver addressResolver;
    @SuppressWarnings("unused")
    private final Duration requestTimeout;
    @SuppressWarnings("unused")
    private final int maxRedirects;

    private ClientImpl(Connection connection, AddressResolver addressResolver, Duration requestTimeout,
                       int maxRedirects) {
        this.connection = connection;
        this.limits = Values.serverLimits(connection.serverHello());
        this.addressResolver = addressResolver;
        this.requestTimeout = requestTimeout;
        this.maxRedirects = maxRedirects;
    }

    /**
     * Connects to the first node of the list that answers.
     *
     * @return the client
     */
    public static ClientImpl connect(List<NodeAddress> nodes, SSLContext context, ServerIdentity identity,
                                     AddressResolver addressResolver, Duration connectTimeout,
                                     Duration requestTimeout, int maxRedirects) {
        Handler handler = new Handler();
        ConnectionException last = null;
        for (NodeAddress node : nodes) {
            try {
                Connection c = Connection.open(node, context, identity, connectTimeout, handler);
                ClientImpl client = new ClientImpl(c, addressResolver, requestTimeout, maxRedirects);
                handler.client = client;
                LOG.log(System.Logger.Level.INFO, "connected to {0}", node);
                return client;
            } catch (ConnectionException e) {
                if (last != null) {
                    e.addSuppressed(last);
                }
                last = e;
                LOG.log(System.Logger.Level.DEBUG, "cannot connect to {0}: {1}", node, e.getMessage());
            } catch (RatchetException e) {
                if (e.isRetryable() && nodes.size() > 1) {
                    LOG.log(System.Logger.Level.DEBUG, "{0} refused: {1}", node, e.getMessage());
                    continue;
                }
                // TLS failures and final refusals are the same on every node.
                throw e;
            }
        }
        if (last == null) {
            throw new ConnectionException("no node of " + nodes + " took the connection");
        }
        if (nodes.size() == 1) {
            throw last;
        }
        throw new ConnectionException("cannot connect to any node of " + nodes + ": " + last.getMessage(), last);
    }

    @Override
    public ServerLimits serverLimits() {
        return limits;
    }

    @Override
    public void close() {
        connection.close();
    }

    private void onFrame(Connection c, int type, byte[] body) {
        LOG.log(System.Logger.Level.WARNING, "dropped an unexpected {0} frame from {1}", FrameType.name(type), c.address());
    }

    private void onClosed(Connection c, RatchetException cause) {
        // Slice 1 does not reconnect: the connection logs a loss itself.
    }

    /** Passes connection events to the client, once it exists. */
    private static final class Handler implements FrameHandler {
        volatile ClientImpl client;

        @Override
        public void onFrame(Connection c, int type, byte[] body) {
            ClientImpl k = client;
            if (k != null) {
                k.onFrame(c, type, body);
            }
        }

        @Override
        public void onClosed(Connection c, RatchetException cause) {
            ClientImpl k = client;
            if (k != null) {
                k.onClosed(c, cause);
            }
        }
    }
}
