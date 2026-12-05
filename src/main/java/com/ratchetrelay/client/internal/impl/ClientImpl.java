package com.ratchetrelay.client.internal.impl;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.ServerLimits;
import com.ratchetrelay.client.admin.Admin;
import com.ratchetrelay.client.internal.net.ServerIdentity;
import com.ratchetrelay.client.internal.routing.Router;

import java.time.Duration;
import java.util.List;

import javax.net.ssl.SSLContext;

/**
 * The {@link RatchetClient} behind the builder: the server limits, admin calls, and close.
 */
public final class ClientImpl implements RatchetClient {

    private final Router router;
    private final ServerLimits limits;
    private final Admin admin;

    private ClientImpl(Router router) {
        this.router = router;
        this.limits = Values.serverLimits(router.firstHello());
        this.admin = new AdminImpl(router);
    }

    /**
     * Connects to the first node of the list that answers.
     *
     * @return the client
     */
    public static ClientImpl connect(List<NodeAddress> nodes, SSLContext context, ServerIdentity identity,
                                     AddressResolver addressResolver, Duration connectTimeout,
                                     Duration requestTimeout, int maxRedirects) {
        return new ClientImpl(Router.connect(nodes, context, identity, addressResolver, connectTimeout,
            requestTimeout, maxRedirects));
    }

    @Override
    public ServerLimits serverLimits() {
        return limits;
    }

    @Override
    public Admin admin() {
        return admin;
    }

    @Override
    public void close() {
        router.close();
    }
}
